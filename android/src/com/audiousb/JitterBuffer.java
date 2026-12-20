package com.audiousb;

/**
 * Colchao entre a chegada dos pacotes (USB) e a placa de som do celular.
 * Mantem o nivel perto do alvo, corrigindo a diferenca de relogio entre os
 * aparelhos com uma reamostragem minima. Sem dependencias do Android.
 */
final class JitterBuffer {
    private final int srcRate;
    private final double ratio;
    private final int size;
    private final short[] ring;
    private final int minTarget, maxTarget;

    private long w;            // frames escritos
    private double r;          // posicao de leitura, fracionaria
    private double avg;        // nivel medio, filtra o sobe-e-desce dos pacotes
    private int target;
    private final double[] dips = new double[12];  // maior queda do nivel em cada janela de 5 s
    private int dipAt;
    private long windowFrames, silentFrames;
    private boolean playing;
    private int underruns;

    JitterBuffer(int srcRate, int outRate) {
        this.srcRate = srcRate;
        ratio = (double) srcRate / outRate;
        size = srcRate;
        ring = new short[size * 2];
        minTarget = srcRate * 20 / 1000;
        maxTarget = srcRate * 120 / 1000;
        target = minTarget;
    }

    /** PCM 16 bits little-endian intercalado; usa os dois primeiros canais. */
    synchronized void push(byte[] d, int len, int channels) {
        int stride = channels * 2, n = len / stride;
        for (int i = 0; i < n; i++) {
            int p = i * stride, o = (int) ((w + i) % size) * 2;
            short l = (short) ((d[p] & 0xff) | (d[p + 1] << 8));
            ring[o] = l;
            ring[o + 1] = channels > 1 ? (short) ((d[p + 2] & 0xff) | (d[p + 3] << 8)) : l;
        }
        w += n;
        if (w - r > srcRate * 0.3) skipToTarget();   // a reproducao ficou parada
        if (!playing && w - r >= target) {
            playing = true;
            // Falha curta: faltou folga. Interrupcao longa: nenhum buffer cobriria, nao aumenta.
            if (silentFrames > 0 && silentFrames < srcRate * 0.2)
                target = Math.min(maxTarget, target + srcRate * 10 / 1000);
            silentFrames = 0;
            if (w - r > target + srcRate * 0.04) r = w - target;
            avg = w - r;
        }
    }

    private void skipToTarget() {
        r = w - target;
        avg = target;
    }

    /** A cada 5 s, aproxima o alvo da folga que o ultimo minuto realmente exigiu. */
    private void adapt(int frames) {
        dips[dipAt] = Math.max(dips[dipAt], avg - (w - r));
        windowFrames += frames;
        if (windowFrames < srcRate * 5L) return;
        windowFrames = 0;
        double need = 0;
        for (double d : dips) need = Math.max(need, d);
        need += srcRate * 0.008;
        if (target > need)
            target = (int) Math.max(Math.max(minTarget, need), target - srcRate * 0.01);
        dipAt = (dipAt + 1) % dips.length;
        dips[dipAt] = 0;
    }

    /** Preenche out (estereo). Entrega silencio enquanto nao ha dados suficientes. */
    synchronized void pull(short[] out, int frames) {
        if (playing && w - r < frames * ratio * 1.005 + 2) {
            playing = false;
            underruns++;
            dips[dipAt] = Math.max(dips[dipAt], avg);
        }
        if (!playing) {
            if (underruns > 0) silentFrames += frames;
            java.util.Arrays.fill(out, 0, frames * 2, (short) 0);
            return;
        }
        avg += (w - r - avg) * 0.01;
        if (avg > target + srcRate * 0.04) skipToTarget();   // atraso acumulado, e nao passageiro
        double fix = (avg - target) / srcRate * 0.25;
        double step = ratio * (1 + Math.max(-0.005, Math.min(0.005, fix)));
        for (int i = 0; i < frames; i++) {
            long i0 = (long) r;
            double f = r - i0;
            int a = (int) (i0 % size) * 2, b = (int) ((i0 + 1) % size) * 2;
            out[i * 2] = (short) (ring[a] + (ring[b] - ring[a]) * f);
            out[i * 2 + 1] = (short) (ring[a + 1] + (ring[b + 1] - ring[a + 1]) * f);
            r += step;
        }
        adapt(frames);
    }

    synchronized int levelMs() { return (int) (avg * 1000 / srcRate); }
    synchronized int underruns() { return underruns; }
}
