package com.dennis.masterroom.engine;

import java.util.Locale;

/**
 * v0.9 playback translation diagnostics. Non-destructive: it measures copies and never changes the master.
 * Mono compatibility, low-frequency cancellation in mono, a small-speaker band, and left/right balance.
 * These are indications for a listening check, not proof that a master translates.
 */
public final class Translation {
    public static final class Report {
        public double correlation, negativePercent, monoLossDb, lowCancelDb, smallSpeakerLossDb, balanceDb;
        public String monoStatus, lowStatus, smallStatus, balanceStatus;
        /** v0.9.1: "silent" (nothing to assess), "left silent", "right silent", "mono" (identical channels) or "stereo". */
        public String content = "stereo";
        public String describe() {
            if (content.equals("silent")) return "Silent: translation not assessed";
            return (content.equals("stereo") ? "" : "Content: " + content + ". ") + String.format(Locale.US, "Mono: %s (loudness change %.1f dB, correlation %.2f, out of phase %.1f%% of the time). "
                            + "Low end in mono: %s (%.1f dB below 120 Hz). Small speaker (180 Hz-10 kHz): %s (%.1f dB quieter). Balance: %s (left %+.1f dB against right)",
                    monoStatus, monoLossDb, correlation, negativePercent, lowStatus, lowCancelDb, smallStatus, smallSpeakerLossDb, balanceStatus, balanceDb);
        }
    }

    private Translation() {}

    public static Report check(Audio a) {
        Report r = new Report();
        int n = a.frames();
        float[] mono = new float[n];
        double sl = 0, sr = 0, slr = 0;
        for (int i = 0; i < n; i++) {
            mono[i] = (a.l[i] + a.r[i]) * 0.5f;
            sl += a.l[i] * (double) a.l[i]; sr += a.r[i] * (double) a.r[i]; slr += a.l[i] * (double) a.r[i];
        }
        // v0.9.1: silence and a silent channel are told apart from good mono compatibility.
        double quiet = 1e-9 * Math.max(1, n); // about -90 dBFS RMS
        boolean lSilent = sl <= quiet, rSilent = sr <= quiet;
        if (lSilent && rSilent) {
            r.content = "silent";
            r.monoStatus = r.lowStatus = r.smallStatus = r.balanceStatus = "NOT TESTED";
            r.correlation = Double.NaN; r.balanceDb = Double.NaN;
            return r;
        }
        boolean identical = true;
        for (int i = 0; i < n && identical; i++) if (a.l[i] != a.r[i]) identical = false;
        r.content = lSilent ? "left channel silent" : rSilent ? "right channel silent" : identical ? "mono (identical channels)" : "stereo";
        r.correlation = lSilent || rSilent ? 0 : slr / Math.sqrt(sl * sr);
        r.balanceDb = lSilent ? Double.NEGATIVE_INFINITY : rSilent ? Double.POSITIVE_INFINITY : 10 * Math.log10(sl / sr);
        // Share of 400 ms blocks (with signal) whose correlation is negative.
        int block = Math.max(1, a.rate * 2 / 5), blocks = 0, neg = 0;
        for (int s = 0; s + block <= n; s += block) {
            double bl = 0, br = 0, blr = 0;
            for (int i = s; i < s + block; i++) { bl += a.l[i] * (double) a.l[i]; br += a.r[i] * (double) a.r[i]; blr += a.l[i] * (double) a.r[i]; }
            if (bl < 1e-7 * block || br < 1e-7 * block) continue;
            blocks++;
            if (blr / Math.sqrt(bl * br) < 0) neg++;
        }
        r.negativePercent = blocks == 0 ? 0 : 100.0 * neg / blocks;
        double stereoLufs = Loudness.measure(a).integrated, monoLufs = Loudness.measure(new Audio(mono, mono, a.rate)).integrated;
        // BS.1770 sums channel powers, so identical channels measure the same in mono and stereo.
        r.monoLossDb = monoLufs - stereoLufs;
        float[] lowL = lowPass(a.l, a.rate, 120), lowR = lowPass(a.r, a.rate, 120), lowM = lowPass(mono, a.rate, 120);
        double eL = energy(lowL), eR = energy(lowR), eM = energy(lowM);
        r.lowCancelDb = eL + eR > 0 ? 10 * Math.log10(Math.max(1e-30, eM) / ((eL + eR) / 2)) : 0;
        float[] small = lowPass(highPass(mono, a.rate, 180), a.rate, 10000);
        double smallLufs = Loudness.measure(new Audio(small, small, a.rate)).integrated;
        r.smallSpeakerLossDb = monoLufs - smallLufs;
        r.monoStatus = r.monoLossDb < -6 || r.negativePercent > 25 ? "FAIL" : r.monoLossDb < -3 || r.correlation < 0.2 || r.negativePercent > 5 ? "WARNING" : "PASS";
        r.lowStatus = r.lowCancelDb < -4 ? "FAIL" : r.lowCancelDb < -1.5 ? "WARNING" : "PASS";
        r.smallStatus = r.smallSpeakerLossDb > 8 ? "WARNING" : "PASS"; // a bass-led song loses more; a listening point, never a failure
        r.balanceStatus = lSilent || rSilent || Math.abs(r.balanceDb) > 3 ? "FAIL" : Math.abs(r.balanceDb) > 1 ? "WARNING" : "PASS";
        if (lSilent || rSilent) r.monoStatus = "FAIL"; // one side missing: not a mono-compatible stereo master
        return r;
    }

    private static double energy(float[] x) { double e = 0; for (float v : x) e += v * (double) v; return e; }

    /** Two cascaded 2nd-order Butterworth sections (24 dB/octave), run forwards. */
    static float[] lowPass(float[] x, int rate, double hz) { return biquad(biquad(x, rate, hz, false), rate, hz, false); }
    static float[] highPass(float[] x, int rate, double hz) { return biquad(biquad(x, rate, hz, true), rate, hz, true); }

    private static float[] biquad(float[] x, int rate, double hz, boolean high) {
        double w = 2 * Math.PI * Math.min(hz, rate * 0.45) / rate, c = Math.cos(w), al = Math.sin(w) / (2 * Math.sqrt(0.5));
        double b0 = high ? (1 + c) / 2 : (1 - c) / 2, b1 = high ? -(1 + c) : 1 - c, b2 = b0, a0 = 1 + al, a1 = -2 * c, a2 = 1 - al;
        b0 /= a0; b1 /= a0; b2 /= a0; a1 /= a0; a2 /= a0;
        float[] y = new float[x.length];
        double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
        for (int i = 0; i < x.length; i++) {
            double v = b0 * x[i] + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = x[i]; y2 = y1; y1 = v;
            y[i] = (float) v;
        }
        return y;
    }
}
