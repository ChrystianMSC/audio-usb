package com.audiousb;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTimestamp;
import android.media.AudioTrack;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Recebe o audio do PC e toca, inclusive com o app em segundo plano ou a tela apagada. */
public class AudioService extends Service {
    static final String ACTION_STOP = "com.audiousb.STOP";
    static final int PORT = 8766;                 // chega ao PC pelo "adb reverse"
    private static final int MAGIC = 0x42535541;  // "AUSB"

    private static final int TCP_QUICKACK = 12;   // linux/tcp.h; nao existe em OsConstants

    static volatile boolean active;
    static volatile String status = "Parado.";

    private volatile boolean running;
    private volatile Socket socket;
    private volatile long lastPacket;   // para diagnosticar falhas
    private Thread netThread;
    private PowerManager.WakeLock wakeLock;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        if (!running) {
            running = active = true;
            status = "Conectando...";
            wakeLock = getSystemService(PowerManager.class)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "audiousb:play");
            wakeLock.acquire();
            netThread = new Thread(this::connectLoop, "rede");
            netThread.start();
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        running = active = false;
        closeSocket();
        if (netThread != null) netThread.interrupt();
        if (wakeLock != null) wakeLock.release();
        status = "Parado.";
        super.onDestroy();
    }

    private void closeSocket() {
        Socket s = socket;
        if (s != null) try { s.close(); } catch (IOException ignored) { }
    }

    private Notification notification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("play", "Reprodução",
                NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, AudioService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "play")
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("Áudio do PC")
                .setContentText("Tocando pelo cabo USB")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Parar", stop).build())
                .build();
    }

    private void connectLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        while (running) {
            try {
                session();
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("AudioUSB", "sessao encerrada", e);
            }
            if (!running) break;
            status = "Sem conexão com o PC.\nConfira o cabo e se o iniciar.bat está aberto.";
            try { Thread.sleep(1000); } catch (InterruptedException e) { break; }
        }
    }

    /** Uma conexao: esta thread recebe; outra alimenta a placa de som. */
    private void session() throws IOException {
        try (Socket s = new Socket()) {
            socket = s;
            if (!running) return;
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress("127.0.0.1", PORT), 2000);
            s.setSoTimeout(3000);
            DataInputStream in = new DataInputStream(s.getInputStream());

            byte[] head = new byte[12];
            in.readFully(head);
            ByteBuffer h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
            int magic = h.getInt(), rate = h.getInt(), channels = h.getInt();
            if (magic != MAGIC || rate < 8000 || rate > 384000 || channels < 1 || channels > 16)
                throw new IOException("cabecalho invalido");

            AudioManager am = getSystemService(AudioManager.class);
            int outRate = property(am, AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE, 48000);
            int burst = property(am, AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER, 192);
            JitterBuffer jb = new JitterBuffer(rate, outRate);
            lastPacket = 0;
            Thread player = new Thread(() -> play(jb, outRate, burst, s), "som");
            player.start();
            try (ParcelFileDescriptor fd = ParcelFileDescriptor.fromSocket(s)) {
                byte[] pkt = new byte[rate / 200 * channels * 2];   // 5 ms
                while (running) {
                    in.readFully(pkt);
                    ackNow(fd);
                    long now = System.nanoTime();
                    if (lastPacket != 0 && now - lastPacket > 40_000_000L)
                        android.util.Log.i("AudioUSB", "pacotes: pausa de " + (now - lastPacket) / 1_000_000 + " ms");
                    lastPacket = now;
                    jb.push(pkt, pkt.length, channels);
                }
            } finally {
                player.interrupt();
                try { player.join(1000); } catch (InterruptedException ignored) { }
            }
        } finally {
            socket = null;
        }
    }

    /**
     * Confirma os dados ja recebidos. Sem isto o Linux segura o ACK por ~40 ms e o adb, que
     * espera por ele (Nagle), entrega o audio em blocos. A opcao nao persiste: repetir a cada leitura.
     */
    private static void ackNow(ParcelFileDescriptor fd) {
        try {
            Os.setsockoptInt(fd.getFileDescriptor(), OsConstants.IPPROTO_TCP, TCP_QUICKACK, 1);
        } catch (ErrnoException e) {
            android.util.Log.w("AudioUSB", "TCP_QUICKACK", e);
        }
    }

    private static int property(AudioManager am, String key, int fallback) {
        try { return Integer.parseInt(am.getProperty(key)); }
        catch (NumberFormatException e) { return fallback; }
    }

    private void play(JitterBuffer jb, int rate, int burst, Socket s) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        AudioTrack t = null;
        try {
            int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT);
            t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .setBufferSizeInBytes(min)
                    .build();
            int size = t.setBufferSizeInFrames(burst * 2);
            boolean fast = t.getPerformanceMode() == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY;
            // Sem foco de audio de proposito: assim o som do PC se mistura ao dos outros apps.
            t.play();

            int chunk = Math.min(burst, 480);
            short[] out = new short[chunk * 2];
            AudioTimestamp ts = new AudioTimestamp();
            long written = 0, nextStatus = 0;
            int trackUnderruns = 0, bufferUnderruns = 0;
            long lastWrite = System.nanoTime(), worstWrite = 0;
            while (running && !Thread.currentThread().isInterrupted()) {
                jb.pull(out, chunk);
                int n = t.write(out, 0, out.length, AudioTrack.WRITE_BLOCKING);
                if (n < 0) throw new IllegalStateException("AudioTrack.write: " + n);
                written += n / 2;
                long wrote = System.nanoTime();
                worstWrite = Math.max(worstWrite, wrote - lastWrite);
                lastWrite = wrote;
                if (jb.underruns() > bufferUnderruns) {
                    bufferUnderruns = jb.underruns();
                    android.util.Log.i("AudioUSB", "falha " + bufferUnderruns + ": ultimo pacote ha "
                            + (wrote - lastPacket) / 1_000_000 + " ms, buffer " + jb.levelMs()
                            + " ms, maior pausa do som " + worstWrite / 1_000_000 + " ms");
                    worstWrite = 0;
                }

                int u = t.getUnderrunCount();
                if (u > trackUnderruns) {            // placa ficou sem dados: aumenta um passo
                    trackUnderruns = u;
                    size = t.setBufferSizeInFrames(size + burst);
                }
                long now = System.nanoTime();
                if (now > nextStatus) {
                    nextStatus = now + 500_000_000L;
                    int dev = -1;
                    if (t.getTimestamp(ts)) {
                        long played = ts.framePosition + (now - ts.nanoTime) * rate / 1_000_000_000L;
                        dev = (int) Math.max(0, (written - played) * 1000 / rate);
                    }
                    int buf = jb.levelMs();
                    status = "Tocando • atraso ≈ " + (dev < 0 ? "?" : String.valueOf(buf + dev)) + " ms\n"
                            + "buffer " + buf + " ms • celular " + (dev < 0 ? "?" : String.valueOf(dev)) + " ms\n"
                            + "falhas " + jb.underruns() + " + " + trackUnderruns
                            + " • modo rápido: " + (fast ? "sim" : "não");
                }
            }
        } catch (RuntimeException e) {
            android.util.Log.w("AudioUSB", "reproducao encerrada", e);
        } finally {
            if (t != null) t.release();
            try { s.close(); } catch (IOException ignored) { }   // faz a sessao reiniciar
        }
    }
}
