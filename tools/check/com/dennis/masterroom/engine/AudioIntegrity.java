package com.dennis.masterroom.engine;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Random;

/**
 * Audio integrity record: masters representative material with Clean, Warm and Punch at every loudness
 * target, and records sample hashes and measurements of the masters and of every delivered file
 * (24-bit WAV, 16-bit 44.1 kHz WAV, 320k MP3, tagged WAV copy). Run it before and after a change and
 * diff the two outputs: any line that differs is changed audio.
 *   java -cp build/host com.dennis.masterroom.engine.AudioIntegrity out.txt [quick]
 * Also times the resampler at the rates the phone meets.
 */
public final class AudioIntegrity {
    private static final double[] LEVELS = {-14, -12, -11, -10};

    public static void main(String[] a) throws Exception {
        boolean quick = a.length > 1 && a[1].equals("quick");
        PrintStream out = new PrintStream(new java.io.FileOutputStream(a[0]), true, "UTF-8");
        Engineer.Progress quiet = (s, p) -> {};
        File dir = Files.createTempDirectory("integrity").toFile();
        Object[][] songs = {
                {"rock48", 48000, Target.Style.ROCK, 1L},
                {"country44", 44100, Target.Style.COUNTRY, 2L},
                {"pop96", 96000, Target.Style.POP, 3L},
        };
        for (Object[] s : songs) {
            String name = (String) s[0];
            int rate = (Integer) s[1];
            Audio song = song(rate, quick ? 12 : 30, (Long) s[3]);
            out.println(String.format(Locale.US, "song %s %d Hz %d frames source %s", name, rate, song.frames(), hash(song)));
            for (double lufs : quick ? new double[]{-14, -10} : LEVELS) {
                Engineer.Session session = Engineer.prepare(new Audio[]{song.copy()}, Target.builtIn((Target.Style) s[2], false), lufs, new Engineer.Options(), quiet);
                for (Engineer.Take t : Engineer.Take.values()) {
                    if (quick && t == Engineer.Take.WARM) continue;
                    long t0 = System.nanoTime();
                    Engineer.Result r = Engineer.master(session, t, lufs, quiet);
                    double ms = (System.nanoTime() - t0) / 1e6;
                    File[] files = Engineer.deliver(r, dir, name + "_" + t.label + "_" + (int) -lufs);
                    Listen l = r.after;
                    out.println(String.format(Locale.US, "  %s %s %.0f: %.3f LUFS %.3f dBTP %.3f LU corr %.5f bal %.4f dB frames %d master %s",
                            name, t.label, lufs, l.loudness.integrated, l.truePeakDb, l.loudness.lra, correlation(r.master), balanceDb(r.master),
                            r.master.frames(), hash(r.master)));
                    out.println(String.format(Locale.US, "    24bit %s  16bit44k %s  verdict %s", fileHash(files[0]), fileHash(files[1]), r.verdict));
                    if (t == Engineer.Take.CLEAN && lufs == -14) {
                        Release.Info info = new Release.Info();
                        info.title = "Integrity"; info.artist = "Master Room"; info.year = "2026";
                        File mp3 = new File(dir, name + ".mp3");
                        Release.mp3(files[1], mp3, info);
                        ByteArrayOutputStream tagged = new ByteArrayOutputStream();
                        Release.copyTagged(files[0], tagged, info);
                        out.println("    mp3 " + fileHash(mp3) + "  tagged24 " + bytesHash(tagged.toByteArray()));
                    }
                    System.err.printf(Locale.US, "%s %s %.0f done in %.0f ms%n", name, t.label, lufs, ms);
                    for (File f : files) f.delete();
                }
                session.release();
            }
        }
        // Resampler: output hashes (unchanged expected) and timing.
        for (int[] pair : new int[][]{{44100, 48000}, {48000, 44100}, {96000, 44100}, {192000, 44100}}) {
            Audio x = song(pair[0], quick ? 10 : 60, 9);
            long t0 = System.nanoTime();
            Audio y = Resample.to(x, pair[1]);
            double ms = (System.nanoTime() - t0) / 1e6;
            out.println(String.format(Locale.US, "resample %d->%d frames %d->%d %s", pair[0], pair[1], x.frames(), y.frames(), hash(y)));
            System.err.printf(Locale.US, "resample %d->%d of %.0f s stereo: %.0f ms%n", pair[0], pair[1], x.seconds(), ms);
        }
        dir.delete();
        out.close();
    }

    /** Drums, bass, chords and a top line with sections: enough for every stage to have work. */
    static Audio song(int rate, int seconds, long seed) {
        int n = seconds * rate;
        Audio a = new Audio(n, rate);
        Random r = new Random(seed);
        double[] chord = {220, 277.18, 329.63};
        double lowL = 0, lowR = 0;
        for (int i = 0; i < n; i++) {
            double t = i / (double) rate, beat = (t * 2) % 1;
            boolean chorus = ((int) (t / 6)) % 2 == 1;
            double kick = 0.6 * Math.exp(-beat * 14) * Math.sin(2 * Math.PI * (50 + 60 * Math.exp(-beat * 30)) * t);
            double snareBeat = (t * 2 + 0.5) % 2;
            double snare = snareBeat < 1 ? 0.25 * Math.exp(-snareBeat * 20) * r.nextGaussian() : 0;
            double bass = 0.22 * Math.sin(2 * Math.PI * (t % 4 < 2 ? 55 : 73.4) * t);
            double pad = 0;
            for (double f : chord) pad += 0.05 * Math.sin(2 * Math.PI * f * t) + 0.015 * Math.sin(2 * Math.PI * 3 * f * t);
            double lead = 0.08 * Math.sin(2 * Math.PI * 440 * Math.pow(2, ((int) (t * 2) % 5) / 12.0) * t) * (chorus ? 1.4 : 0.8);
            lowL += 0.05 * (r.nextGaussian() - lowL);
            lowR += 0.05 * (r.nextGaussian() - lowR);
            double hat = (t * 8) % 1 < 0.05 ? 0.04 * r.nextGaussian() : 0;
            double g = chorus ? 1.0 : 0.6;
            a.l[i] = (float) (g * (kick + snare + bass + pad * 1.1 + lead + hat + 0.03 * lowL));
            a.r[i] = (float) (g * (kick + snare + bass + pad * 0.9 + lead * 0.8 + hat + 0.03 * lowR));
        }
        return a;
    }

    static double correlation(Audio a) {
        double lr = 0, ll = 0, rr = 0;
        for (int i = 0; i < a.frames(); i++) { lr += a.l[i] * a.r[i]; ll += a.l[i] * a.l[i]; rr += a.r[i] * a.r[i]; }
        return lr / Math.sqrt(Math.max(1e-30, ll * rr));
    }

    static double balanceDb(Audio a) {
        double ll = 0, rr = 0;
        for (int i = 0; i < a.frames(); i++) { ll += a.l[i] * a.l[i]; rr += a.r[i] * a.r[i]; }
        return 10 * Math.log10(Math.max(1e-30, ll) / Math.max(1e-30, rr));
    }

    static String hash(Audio a) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        byte[] b = new byte[8];
        for (int i = 0; i < a.frames(); i++) {
            int x = Float.floatToRawIntBits(a.l[i]), y = Float.floatToRawIntBits(a.r[i]);
            for (int k = 0; k < 4; k++) { b[k] = (byte) (x >> (8 * k)); b[4 + k] = (byte) (y >> (8 * k)); }
            d.update(b);
        }
        return hex(d.digest());
    }

    static String fileHash(File f) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[1 << 16];
            int n;
            while ((n = in.read(b)) > 0) d.update(b, 0, n);
        }
        return hex(d.digest());
    }

    static String bytesHash(byte[] b) throws Exception { return hex(MessageDigest.getInstance("SHA-256").digest(b)); }

    private static String hex(byte[] h) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 8; i++) s.append(String.format("%02x", h[i]));
        return s.toString();
    }
}
