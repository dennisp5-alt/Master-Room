package com.dennis.masterroom.engine;

import java.io.File;
import java.util.Random;

/**
 * Checks of the new reports, none of which touch the audio: the Spotify estimate against Spotify's
 * own published example, the source-format detection, and the analysis measures responding to
 * what they claim to measure.  java -cp build/host com.dennis.masterroom.engine.ReportChecks
 */
public final class ReportChecks {
    private static int failed;

    public static void main(String[] a) throws Exception {
        // Spotify's example: -20 LUFS with -5 dBTP is lifted only to -16 LUFS (1 dB headroom kept).
        Spotify.Estimate e = Spotify.estimate(Spotify.Level.NORMAL, -20, -5, -5.5);
        check("Spotify's own example: -20 LUFS, -5 dBTP comes up to -16 LUFS", near(e.gainDb, 4) && near(e.lufsAfter, -16) && e.headroomLimited);
        e = Spotify.estimate(Spotify.Level.NORMAL, -8, -1, -1.2);
        check("a loud master is turned down to -14", near(e.gainDb, -6) && !e.headroomLimited && e.limitedDb == 0);
        e = Spotify.estimate(Spotify.Level.QUIET, -14, -1, -1.2);
        check("Quiet turns a -14 master down 5 dB", near(e.gainDb, -5));
        e = Spotify.estimate(Spotify.Level.LOUD, -14, -1, -1.2);
        check("Loud turns a -14 master up 3 dB with its limiter working about 2.8 dB", near(e.gainDb, 3) && near(e.limitedDb, 2.8));
        e = Spotify.estimate(Spotify.Level.LOUD, -9, -1, -1.2);
        check("Loud turns a -9 master down; no limiting", near(e.gainDb, -2) && e.limitedDb == 0);
        e = Spotify.estimate(Spotify.Level.NORMAL, -14.05, -1, -1.2);
        check("a -14 master is left about as it is", e.words().contains("left about as it is"));
        System.out.println(Spotify.summary(-14.0, -1.1, -1.3).replace("\n", "\n       ").replaceFirst("^", "       "));

        // Source format: what the samples really use.
        File dir = java.nio.file.Files.createTempDirectory("report").toFile();
        Audio song = AudioIntegrity.song(48000, 24, 3);
        File w16 = new File(dir, "a.wav"), w24 = new File(dir, "b.wav");
        Wav.write(w16, song, 16);
        Wav.write(w24, Wav.read(w16), 24);
        Wav.Header h = new Wav.Header();
        Audio back16;
        try (java.io.InputStream in = new java.io.FileInputStream(w16)) { back16 = Wav.read(in, w16.length(), h); }
        check("16-bit WAV: declared 16, uses 16", h.bits == 16 && SourceInfo.usedBits(back16) == 16);
        Audio padded;
        try (java.io.InputStream in = new java.io.FileInputStream(w24)) { padded = Wav.read(in, w24.length(), h); }
        SourceInfo s = new SourceInfo();
        s.codec = "WAV"; s.bits = h.bits; s.rate = h.rate; s.channels = h.channels; s.measure(padded);
        check("24-bit file holding 16-bit audio is reported as such", h.bits == 24 && s.usedBits == 16 && String.join(" ", s.notes()).contains("holds 16-bit audio"));
        Wav.write(w24, song, 24);
        check("a true 24-bit master uses 24 bits", SourceInfo.usedBits(Wav.read(w24)) == 24);
        check("float audio is finer than 24-bit", SourceInfo.usedBits(song) == 32);
        SourceInfo mp3 = new SourceInfo();
        mp3.codec = "MP3"; mp3.lossy = true; mp3.kbps = 320; mp3.rate = 44100; mp3.channels = 2;
        check("an MP3 source warns but is described plainly", mp3.words().equals("MP3 320 kbps stereo, lossy") && mp3.notes().get(0).contains("master that instead"));
        check("source info survives storing", SourceInfo.parse(s.store()) != null && SourceInfo.parse(s.store()).usedBits == 16);

        // Analysis measures respond to what they say they measure.
        Analysis.Profile base = Analysis.of(song);
        Audio harsh = song.copy();
        Random r = new Random(1);
        for (int burst = 0; burst < 8; burst++) {
            int at = (int) ((6.3 + burst * 0.7) * 48000);
            for (int i = 0; i < 4800; i++) {
                double t = i / 48000.0, v = 0.3 * Math.sin(2 * Math.PI * 3500 * t) * Math.sin(Math.PI * i / 4800);
                harsh.l[at + i] += (float) v; harsh.r[at + i] += (float) v;
            }
        }
        Analysis.Profile hp = Analysis.of(harsh);
        check(String.format("3.5 kHz bursts raise the measured presence balance (%+.1f -> %+.1f dB)", base.presenceDb, hp.presenceDb), hp.presenceDb > base.presenceDb + 1 && Math.abs(hp.sibilanceDb - base.sibilanceDb) < 0.5);
        Audio hissy = song.copy();
        for (int i = 0; i < hissy.frames(); i++) { hissy.l[i] += (float) (0.003 * r.nextGaussian()); hissy.r[i] += (float) (0.003 * r.nextGaussian()); }
        Analysis.Profile np = Analysis.of(hissy);
        check(String.format("added hiss (-50 dBFS) raises the top-end floor (%.1f -> %.1f dB)", base.hissDb, np.hissDb), np.hissDb > base.hissDb + 3);
        Audio louder = song.gained(6);
        Analysis.Profile lp = Analysis.of(louder);
        check("turning the whole song up does not count as more hiss or harshness",
                Math.abs(lp.hissDb - base.hissDb) < 0.2 && Math.abs(lp.presenceDb - base.presenceDb) < 0.05);
        check(String.format("verse/chorus contrast is measured (%.1f LU for sections 4.4 dB apart)", base.contrastDb()), base.contrastDb() > 2.5 && base.contrastDb() < 7);
        check("history has one bar per column", Analysis.history(base, 40).length() == 1 && base.shortTerm.length < 40 || Analysis.history(base, 4).length() == 4);
        System.out.print(Analysis.describe(base).replaceAll("(?m)^", "       "));
        System.out.print(Analysis.compare(base, hp).replaceAll("(?m)^", "       "));

        for (File f : dir.listFiles()) f.delete();
        dir.delete();
        System.out.println(failed == 0 ? "REPORT CHECKS PASSED" : "REPORT CHECKS FAILED: " + failed);
        if (failed > 0) System.exit(1);
    }

    private static boolean near(double a, double b) { return Math.abs(a - b) < 0.01; }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok) failed++;
    }
}
