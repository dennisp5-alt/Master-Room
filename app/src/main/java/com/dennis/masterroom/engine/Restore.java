package com.dennis.masterroom.engine;

import java.util.Locale;

/**
 * v0.9.1 adaptive restoration helpers. Blends a cleaned signal back towards the dry one: by the restoration
 * strength, and (when protecting) fully dry through high-frequency onsets, so cymbal strikes, pick and strum
 * attacks and consonants keep their edge. Both signals are aligned (the clean-up is a zero-latency
 * gain-only STFT), so the blend is a per-sample mix of the two.
 */
final class Restore {
    private Restore() {}

    /** Mixes in place into wet; returns a note describing what was kept. */
    static String blend(Audio dry, Audio wet, double strength, boolean protectOnsets) {
        int n = Math.min(dry.frames(), wet.frames()), rate = dry.rate;
        float[] keep = protectOnsets ? onsets(dry) : null;
        double protectedFrames = 0;
        for (int i = 0; i < n; i++) {
            double w = strength * (keep == null ? 1 : 1 - keep[i]);
            if (keep != null && keep[i] > 0.5) protectedFrames++;
            wet.l[i] = (float) (dry.l[i] + w * (wet.l[i] - dry.l[i]));
            wet.r[i] = (float) (dry.r[i] + w * (wet.r[i] - dry.r[i]));
        }
        return String.format(Locale.US, "Clean-up applied at %.0f%% strength%s", strength * 100,
                keep == null ? "" : String.format(Locale.US, "; high-frequency attacks protected (left untouched) on %.1f%% of the song", 100 * protectedFrames / Math.max(1, n)));
    }

    /** 0..1 per sample: 1 for 40 ms after a jump of at least 6 dB in the band above 5 kHz, eased in and out. */
    static float[] onsets(Audio a) {
        int n = a.frames(), rate = a.rate, block = Math.max(1, rate / 200); // 5 ms
        double c = Math.exp(-2 * Math.PI * 5000.0 / rate), lp = 0;
        int blocks = n / block + 1;
        double[] level = new double[blocks];
        for (int b = 0, i = 0; b < blocks; b++) {
            double e = 0; int k = 0;
            for (; k < block && i < n; k++, i++) {
                double x = (a.l[i] + a.r[i]) * 0.5;
                lp = (1 - c) * x + c * lp;
                double hp = x - lp;
                e += hp * hp;
            }
            level[b] = 10 * Math.log10(Math.max(1e-12, e / Math.max(1, k)));
        }
        float[] keep = new float[n];
        int hold = (int) (0.040 * rate), ramp = (int) (0.010 * rate);
        double avg = level[0];
        for (int b = 1; b < blocks; b++) {
            avg = 0.9 * avg + 0.1 * level[b - 1]; // about 50 ms of history
            if (level[b] - avg >= 6 && level[b] > -70) {
                int start = b * block;
                for (int i = Math.max(0, start - ramp); i < Math.min(n, start + hold + ramp); i++) {
                    double v = i < start ? (double) (i - (start - ramp)) / ramp : i > start + hold ? 1 - (double) (i - start - hold) / ramp : 1;
                    keep[i] = (float) Math.max(keep[i], Math.max(0, Math.min(1, v)));
                }
            }
        }
        return keep;
    }

    /**
     * v0.9.1 cumulative change: long-term octave-band levels of what came in against what the shared stage
     * produced (EQ, restoration and dynamics together). Flags a large combined change for listening; changes nothing.
     */
    static final double[] CENTRES = {63, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
    /** Octave-band levels, measured early (the source buffer is released during preparation). */
    static double[] spectrum(Audio x) { return bands(x, CENTRES); }

    static String combined(double[] b, Audio after) {
        double[] centres = CENTRES;
        double[] a = bands(after, centres);
        Audio before = after;
        double gain = 0; int used = 0;
        for (int k = 0; k < centres.length; k++) if (centres[k] < before.rate / 2.0) { gain += a[k] - b[k]; used++; }
        gain /= Math.max(1, used);
        StringBuilder s = new StringBuilder();
        double worst = 0, sq = 0;
        for (int k = 0; k < used; k++) {
            double d = (a[k] - b[k]) - gain; // level-matched
            worst = Math.max(worst, Math.abs(d)); sq += d * d;
            s.append(String.format(Locale.US, "%s%s %+.1f", k == 0 ? "" : ", ", centres[k] >= 1000 ? (int) (centres[k] / 1000) + "k" : String.valueOf((int) centres[k]), d));
        }
        double rms = Math.sqrt(sq / Math.max(1, used));
        boolean large = worst > 4 || rms > 2.5;
        return String.format(Locale.US, "Combined tonal change of the shared stage (level-matched, dB by octave): %s. %s", s,
                large ? String.format(Locale.US, "LARGE (most %.1f dB, overall %.1f dB): compare with the source by ear before trusting it", worst, rms)
                        : String.format(Locale.US, "Moderate (most %.1f dB, overall %.1f dB)", worst, rms));
    }

    private static double[] bands(Audio x, double[] centres) {
        int size = 8192;
        Fft fft = new Fft(size);
        double[] pow = new double[size / 2 + 1], win = new double[size], re = new double[size], im = new double[size];
        for (int i = 0; i < size; i++) win[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / size);
        int step = Math.max(size, x.frames() / 200);
        for (int s = 0; s + size <= x.frames(); s += step) {
            for (int i = 0; i < size; i++) { re[i] = (x.l[s + i] + x.r[s + i]) * 0.5 * win[i]; im[i] = 0; }
            fft.forward(re, im);
            for (int k = 0; k <= size / 2; k++) pow[k] += re[k] * re[k] + im[k] * im[k];
        }
        double hz = (double) x.rate / size;
        double[] out = new double[centres.length];
        for (int c = 0; c < centres.length; c++) {
            double e = 0;
            for (int k = (int) (centres[c] / Math.sqrt(2) / hz); k <= Math.min(size / 2, (int) (centres[c] * Math.sqrt(2) / hz)); k++) e += pow[k];
            out[c] = 10 * Math.log10(Math.max(1e-30, e));
        }
        return out;
    }
}
