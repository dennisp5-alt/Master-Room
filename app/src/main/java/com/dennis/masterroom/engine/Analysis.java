package com.dennis.masterroom.engine;

import java.util.Arrays;
import java.util.Locale;

/**
 * Measurements for the session sheet, the same way on the source and on each master, so a
 * before/after line says what changed rather than what a stage tried to do. Nothing here changes
 * the audio.
 *
 *  - Short-term loudness (3 s windows, one a second) across the song, and how far its loud and quiet
 *    passages sit apart (verse against chorus).
 *  - Presence and sibilance balance: 2-5 kHz and 5-10 kHz against 200 Hz-2 kHz over the louder
 *    passages, energy-weighted. These are measurements of balance, not defect detectors: on its own
 *    no simple test tells a harsh vocal or sibilance from the song's own cymbals and snares, so no
 *    "harsh moments" are counted or claimed. The engine's harshness and sibilance stages report what
 *    they did; these numbers show what changed.
 *  - Top-end floor: the 8-16 kHz level the music falls back to between hits (its 10th percentile),
 *    against the song's loudness, so a louder master is not counted as noisier. Hiss raises it.
 * Pumping is not measured: no test here tells pumping from a performance that swells, so it is left
 * to the ears and never reported.
 */
public final class Analysis {
    private Analysis() {}

    private static final int FFT = 2048;

    public static final class Profile {
        /** 3 s loudness, one value a second (LUFS). */
        public double[] shortTerm = new double[0];
        public double integrated, lra;
        /** Short-term loudness of the loud passages (90th percentile) and the quiet ones (10th). */
        public double loudPassages, quietPassages;
        /** 2-5 kHz and 5-10 kHz against 200 Hz-2 kHz over the louder passages (dB). */
        public double presenceDb, sibilanceDb;
        /** Hiss in the quiet passages relative to the song's loudness (dB); NaN when the song has no quiet passages. */
        public double hissDb = Double.NaN;
        public double seconds;

        public double contrastDb() { return loudPassages - quietPassages; }
    }

    public static Profile of(Audio a) {
        Profile p = new Profile();
        p.seconds = a.seconds();
        Loudness.Result loud = Loudness.measure(a);
        p.integrated = loud.integrated;
        p.lra = loud.lra;
        double[] seg = loud.segmentPower;
        int windows = seg.length >= 30 ? (seg.length - 30) / 10 + 1 : 0;
        p.shortTerm = new double[windows];
        for (int w = 0; w < windows; w++) {
            double sum = 0;
            for (int i = w * 10; i < w * 10 + 30; i++) sum += seg[i];
            p.shortTerm[w] = Loudness.lufs(sum / 30);
        }
        double[] voiced = gated(p.shortTerm, p.integrated - 20);
        if (voiced.length > 0) {
            Arrays.sort(voiced);
            p.loudPassages = voiced[(int) Math.round(0.9 * (voiced.length - 1))];
            p.quietPassages = voiced[(int) Math.round(0.1 * (voiced.length - 1))];
        } else {
            p.loudPassages = p.quietPassages = p.integrated;
        }
        bands(a, loud, p);
        return p;
    }

    private static double[] gated(double[] x, double gate) {
        double[] out = new double[x.length];
        int n = 0;
        for (double v : x) if (v > gate && v > -70) out[n++] = v;
        return Arrays.copyOf(out, n);
    }

    private static void bands(Audio a, Loudness.Result loud, Profile p) {
        int seg = loud.segmentFrames, count = loud.segmentPower.length;
        if (count == 0) return;
        Fft fft = new Fft(FFT);
        double[] re = new double[FFT], im = new double[FFT], window = new double[FFT];
        for (int i = 0; i < FFT; i++) window[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (FFT - 1));
        double hz = a.rate / (double) FFT;
        int[] body = range(200, 2000, hz), harsh = range(2000, 5000, hz), sib = range(5000, 10000, hz), hiss = range(8000, 16000, hz);
        double[] hissLevel = new double[count];
        double sumBody = 0, sumHarsh = 0, sumSib = 0;
        for (int s = 0; s < count; s++) {
            int at = s * seg;
            int n = Math.min(FFT, Math.min(seg, a.frames() - at));
            for (int i = 0; i < FFT; i++) {
                re[i] = i < n ? 0.5 * (a.l[at + i] + a.r[at + i]) * window[i] : 0;
                im[i] = 0;
            }
            fft.forward(re, im);
            double b = energy(re, im, body), h = energy(re, im, harsh), z = energy(re, im, sib), q = energy(re, im, hiss);
            hissLevel[s] = db(q);
            if (Loudness.lufs(loud.segmentPower[s]) > loud.integrated - 10) { sumBody += b; sumHarsh += h; sumSib += z; }
        }
        p.presenceDb = db(sumHarsh) - db(sumBody);
        p.sibilanceDb = db(sumSib) - db(sumBody);
        // The floor the top end falls back to between hits, in the music (not the silence around it).
        double[] floor = new double[count];
        int music = 0;
        for (int s = 0; s < count; s++) if (Loudness.lufs(loud.segmentPower[s]) > loud.integrated - 30) floor[music++] = hissLevel[s];
        if (music >= 50) {
            double[] sorted = Arrays.copyOf(floor, music);
            Arrays.sort(sorted);
            // FFT energy is relative, so the figure compares this song's top-end floor with its own loudness.
            p.hissDb = sorted[music / 10] - 10 * Math.log10((double) FFT * FFT) - loud.integrated;
        }
    }

    private static int[] range(double from, double to, double hz) {
        int a = Math.max(1, (int) Math.ceil(from / hz)), b = Math.min(FFT / 2 - 1, (int) Math.floor(to / hz));
        return new int[]{a, Math.max(a, b)};
    }

    private static double energy(double[] re, double[] im, int[] r) {
        double e = 0;
        for (int k = r[0]; k <= r[1]; k++) e += re[k] * re[k] + im[k] * im[k];
        return e;
    }

    private static double db(double e) { return 10 * Math.log10(Math.max(1e-30, e)); }

    // Words -------------------------------------------------------------------------------------

    /** Eight steps from quiet to loud, in characters every phone font has (block characters showed as empty boxes). */
    private static final String BARS = "_.:-=+*#";

    /** Short-term loudness across the song as one line of bars (top = the song's loudest moment, bottom 20 LU below). */
    public static String history(Profile p, int columns) {
        if (p.shortTerm.length == 0) return "";
        double top = -200;
        for (double v : p.shortTerm) top = Math.max(top, v);
        StringBuilder b = new StringBuilder();
        int n = Math.min(columns, p.shortTerm.length);
        for (int c = 0; c < n; c++) {
            int from = c * p.shortTerm.length / n, to = Math.max(from + 1, (c + 1) * p.shortTerm.length / n);
            double most = -200;
            for (int i = from; i < to; i++) most = Math.max(most, p.shortTerm[i]);
            int k = (int) Math.round((most - (top - 20)) / 20 * (BARS.length() - 1));
            b.append(BARS.charAt(Math.max(0, Math.min(BARS.length() - 1, k))));
        }
        return b.toString();
    }

    /** What the source is like, measured. */
    public static String describe(Profile p) {
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.US, "Short-term loudness: loud passages %.1f, quiet passages %.1f LUFS (%.1f LU apart)%n",
                p.loudPassages, p.quietPassages, p.contrastDb()));
        b.append(String.format(Locale.US, "Balance in the louder passages: presence (2-5 kHz) %+.1f dB, sibilance band (5-10 kHz) %+.1f dB against 200 Hz-2 kHz%n", p.presenceDb, p.sibilanceDb));
        if (!Double.isNaN(p.hissDb)) b.append(String.format(Locale.US, "Top-end floor between hits: %.1f dB against the song's loudness (hiss raises it)%n", p.hissDb));
        b.append("Harshness, sibilance and pumping as defects: not detected automatically (no reliable test); judge them by ear\n");
        return b.toString();
    }

    /** Before and after, measured the same way; says "measured" because nothing is claimed from a stage having run. */
    public static String compare(Profile before, Profile after) {
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.US, "Measured against the source: loudness range %.1f -> %.1f LU, loud-to-quiet passages %.1f -> %.1f LU",
                before.lra, after.lra, before.contrastDb(), after.contrastDb()));
        double squeeze = before.contrastDb() - after.contrastDb();
        if (squeeze > 3) b.append(String.format(Locale.US, " (verses and choruses %.1f LU closer than in the source: compare by ear)", squeeze));
        b.append('\n');
        b.append(String.format(Locale.US, "Presence %+.1f -> %+.1f dB, sibilance band %+.1f -> %+.1f dB",
                before.presenceDb, after.presenceDb, before.sibilanceDb, after.sibilanceDb));
        if (!Double.isNaN(before.hissDb) && !Double.isNaN(after.hissDb))
            b.append(String.format(Locale.US, ", top-end floor %.1f -> %.1f dB", before.hissDb, after.hissDb));
        b.append('\n');
        return b.toString();
    }
}
