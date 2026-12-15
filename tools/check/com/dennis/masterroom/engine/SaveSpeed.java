package com.dennis.masterroom.engine;

/** v0.9.5: times each step of a save (FLAC, checks, full codec check) on a generated song. Usage: SaveSpeed DIR SECONDS [nocodec] */

import java.io.*;
import java.util.*;

public class SaveSpeed {
    static long t0;
    static void start() { t0 = System.nanoTime(); }
    static void lap(String what) { System.out.printf(Locale.US, "%-34s %7.2f s%n", what, (System.nanoTime() - t0) / 1e9); }

    public static void main(String[] a) throws Exception {
        File dir = new File(a[0]);
        int seconds = Integer.parseInt(a[1]);
        File master = new File(dir, "master.wav");
        if (!master.exists()) {
            int rate = 48000, n = rate * seconds;
            Audio au = new Audio(n, rate);
            Random rnd = new Random(1);
            double lp1 = 0, lp2 = 0;
            for (int i = 0; i < n; i++) {
                double t = (double) i / rate, env = 0.5 + 0.4 * Math.sin(2 * Math.PI * t / 20);
                double w1 = rnd.nextGaussian(), w2 = rnd.nextGaussian();
                lp1 += 0.15 * (w1 - lp1); lp2 += 0.15 * (w2 - lp2);
                double kick = Math.sin(2 * Math.PI * 55 * t) * Math.exp(-((t * 2.5) % 1) * 8);
                double tone = 0.2 * Math.sin(2 * Math.PI * 220 * t) + 0.1 * Math.sin(2 * Math.PI * 659.3 * t);
                au.l[i] = (float) (env * (0.25 * lp1 + 0.03 * w1 + 0.35 * kick + tone) * 0.9);
                au.r[i] = (float) (env * (0.25 * lp2 + 0.03 * w2 + 0.35 * kick + tone * 0.9) * 0.9);
            }
            Wav.write(master, au, 24);
        }
        System.out.printf("master %d s, %.1f MB%n", seconds, master.length() / 1e6);
        Release.Info info = new Release.Info();
        info.title = "Bench"; info.artist = "Dennis";
        File flac = new File(dir, "tmp.flac"), outWav = new File(dir, "out_24bit.wav"), outFlac = new File(dir, "out_24bit.flac");
        File backWav = new File(dir, "back.wav"), backFlac = new File(dir, "back.flac");
        long all = System.nanoTime();
        start(); Flac.encode(master, flac, info); lap("1 FLAC encode");
        start(); Flac.verify(flac, master); lap("2 FLAC verify (decode+compare)");
        start(); try (OutputStream o = new BufferedOutputStream(new FileOutputStream(outWav), 1 << 16)) { Release.copyTagged(master, o, info); } lap("3 write WAV to Downloads");
        start(); copy(flac, outFlac); lap("4 write FLAC to Downloads");
        start(); copy(outWav, backWav); copy(outFlac, backFlac); lap("5 read both back");
        start(); Audio m = Wav.read(master); lap("6 reopen master");
        start(); ExportCheck.Result rw = ExportCheck.verify(backWav, m, 24, m.rate); lap("7 check delivered WAV");
        start(); ExportCheck.Result rf = ExportCheck.verify(backFlac, m, 24, m.rate); lap("8 check delivered FLAC");
        if (!(a.length > 2 && a[2].equals("nocodec"))) {
            start(); Streaming.Report full = Streaming.checkFull(m); lap("9 full codec check (MP3 x2, no AAC)");
            System.out.println("   " + full.lines.size() + " codec lines, failures " + full.failures);
        }
        start(); Translation.check(m); lap("10 translation check");
        System.out.printf(Locale.US, "TOTAL %.2f s   (wav problems %s, flac problems %s)%n", (System.nanoTime() - all) / 1e9, rw.problems, rf.problems);
    }
    static void copy(File f, File t) throws IOException {
        try (InputStream in = new FileInputStream(f); OutputStream o = new FileOutputStream(t)) { in.transferTo(o); }
    }
}
