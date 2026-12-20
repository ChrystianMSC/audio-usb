package com.audiousb;

/** Simula 5 min: pacotes de 10 ms com jitter, relogios diferentes e uma travada. */
public class JitterTest {
    static void run(String name, int src, int out, double ppm, double jitterMs, boolean stall) {
        java.util.Random rnd = new java.util.Random(1);
        JitterBuffer jb = new JitterBuffer(src, out);
        int n = src / 100, chunk = 192, maxLevel = 0, maxJump = 0, prev = 0;
        byte[] p = new byte[n * 4];
        short[] o = new short[chunk * 2];
        long k = 0, sent = 0;
        double next = 0;
        for (double t = 0; t < 300; t += (double) chunk / out * (1 + ppm / 1e6)) {
            while (next <= t) {
                for (int i = 0; i < n; i++, k++) {
                    short v = (short) (10000 * Math.sin(2 * Math.PI * 440 * k / src));
                    p[i * 4] = p[i * 4 + 2] = (byte) v;
                    p[i * 4 + 1] = p[i * 4 + 3] = (byte) (v >> 8);
                }
                jb.push(p, p.length, 2);
                sent++;
                next = sent * 0.01 + rnd.nextDouble() * jitterMs / 1000;
                if (stall && sent > 10000 && sent < 10010) next = 100.2;
            }
            jb.pull(o, chunk);
            for (int i = 0; i < chunk; i++) {
                if (t > 1) maxJump = Math.max(maxJump, Math.abs(o[i * 2] - prev));
                prev = o[i * 2];
            }
            if (t > 10) maxLevel = Math.max(maxLevel, jb.levelMs());
        }
        System.out.printf("%-22s falhas=%d nivel final=%dms max=%dms maior salto=%d%n",
                name, jb.underruns(), jb.levelMs(), maxLevel, maxJump);
        if (!stall && (jb.underruns() > 2 || jb.levelMs() > 40)) throw new AssertionError(name);
        if (stall && jb.levelMs() > 60) throw new AssertionError(name);
    }
    /** 2 min de pausas de 60 ms (celular em uso) e depois calmaria: o buffer tem de voltar. */
    static void recovery() {
        JitterBuffer jb = new JitterBuffer(48000, 48000);
        java.util.Random rnd = new java.util.Random(2);
        byte[] p = new byte[480 * 4];
        short[] o = new short[256 * 2];
        long sent = 0;
        double blocked = 0;
        int peak = 0, busy = 0;
        for (double t = 0; t < 300; t += 256 / 48000.0) {
            if (t < 120 && t > blocked && rnd.nextInt(190) == 0) blocked = t + 0.03 + rnd.nextDouble() * 0.03;
            while (t >= blocked && sent * 0.01 <= t) { jb.push(p, p.length, 2); sent++; }
            jb.pull(o, 256);
            peak = Math.max(peak, jb.levelMs());
            if (t < 120) busy = jb.underruns();
        }
        System.out.printf("%-22s falhas=%d (depois do uso: %d) pico=%dms nivel final=%dms%n",
                "uso pesado e calmaria", busy, jb.underruns() - busy, peak, jb.levelMs());
        if (busy > 10 || jb.underruns() != busy || jb.levelMs() > 35) throw new AssertionError("recuperacao");
    }
    public static void main(String[] a) {
        run("ideal", 48000, 48000, 0, 0, false);
        run("relogio +200ppm", 48000, 48000, 200, 5, false);
        run("relogio -200ppm", 48000, 48000, -200, 5, false);
        run("44.1k -> 48k", 44100, 48000, 50, 5, false);
        run("travada de 200ms", 48000, 48000, 50, 5, true);
        recovery();
    }
}
