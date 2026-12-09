package com.dennis.masterroom.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * v0.9.1: judges how likely it is that a source has already been mastered, from several independent signs,
 * so that a quieter master with true-peak headroom is recognised and a merely loud recording is not:
 * a limiter ceiling (many loud moments peaking at one level, at any loudness); a small peak-to-loudness
 * ratio (sample peak); a narrow loudness range; flat-topped peaks; and high loudness, which only supports
 * and is never enough on its own. It describes measurements only, never who or what made the recording.
 */
public final class Mastered {
    public static final double LIKELY = 0.6, POSSIBLE = 0.4;

    public static final class Finding {
        public double lufs, truePeakDb, samplePeakDb, plrDb, lra, ceilingShare, confidence;
        public int flatPeaks;
        /** Likely mastered (confidence at least 0.6): what automatic protection acts on. */
        public boolean mastered;
        public final List<String> reasons = new ArrayList<>();
        public String level() { return confidence >= LIKELY ? "likely" : confidence >= POSSIBLE ? "possible" : "unlikely"; }
        public String describe() {
            String m = String.format(Locale.US, "%.1f LUFS, sample peak %.1f dBFS, true peak %.1f dBTP, peak-to-loudness %.1f dB, range %.1f LU, "
                            + "%.0f%% of loud moments at one peak level, %d flat-topped peaks",
                    lufs, samplePeakDb, truePeakDb, plrDb, lra, ceilingShare * 100, flatPeaks);
            return String.format(Locale.US, "Already mastered: %s (confidence %.2f%s). %s", level(), confidence,
                    reasons.isEmpty() ? "" : "; " + String.join("; ", reasons), m);
        }
    }

    private Mastered() {}

    static double ramp(double x, double from, double to) { return Math.max(0, Math.min(1, (x - from) / (to - from))); }

    public static Finding find(Listen before, Audio in) {
        Finding f = new Finding();
        f.lufs = before.loudness.integrated; f.truePeakDb = before.truePeakDb; f.samplePeakDb = before.peakDb; f.lra = before.loudness.lra;
        f.plrDb = f.samplePeakDb - f.lufs;
        f.flatPeaks = Distortion.flatPeaks(in);
        f.ceilingShare = ceilingShare(in);
        double ceiling = ramp(f.ceilingShare, 0.08, 0.30), plr = ramp(-f.plrDb, -13, -9), lra = ramp(-f.lra, -10, -5),
                flat = ramp(f.flatPeaks, 5, 40), loud = ramp(f.lufs, -16, -10);
        f.confidence = 0.35 * ceiling + 0.25 * plr + 0.15 * lra + 0.15 * flat + 0.10 * loud;
        // Loudness and range alone never decide: without a ceiling, a small PLR or flat tops, stay below "possible".
        if (ceiling < 0.5 && plr < 0.5 && flat < 0.5) f.confidence = Math.min(f.confidence, POSSIBLE - 0.01);
        if (ceiling >= 0.5) f.reasons.add(String.format(Locale.US, "a limiter ceiling (%.0f%% of loud moments peak within 0.5 dB of it)", f.ceilingShare * 100));
        if (plr >= 0.5) f.reasons.add(String.format(Locale.US, "dense (peak-to-loudness %.1f dB)", f.plrDb));
        if (lra >= 0.5) f.reasons.add(String.format(Locale.US, "narrow range (%.1f LU)", f.lra));
        if (flat >= 0.5) f.reasons.add(f.flatPeaks + " flat-topped peaks");
        f.mastered = f.confidence >= LIKELY;
        return f;
    }

    /** Share of loud 100 ms blocks (within 12 dB of the top) whose peak sits within 0.5 dB of the 99.5th-percentile block peak. */
    static double ceilingShare(Audio a) {
        int block = Math.max(1, a.rate / 10), n = a.frames() / block;
        if (n < 20) return 0;
        double[] peaks = new double[n];
        for (int b = 0, i = 0; b < n; b++) {
            float q = 0;
            for (int k = 0; k < block; k++, i++) q = Math.max(q, Math.max(Math.abs(a.l[i]), Math.abs(a.r[i])));
            peaks[b] = 20 * Math.log10(Math.max(1e-9, q));
        }
        double[] s = peaks.clone();
        Arrays.sort(s);
        double top = s[(int) Math.floor((n - 1) * 0.995)];
        int loud = 0, at = 0;
        for (double p : peaks) { if (p >= top - 12) { loud++; if (p >= top - 0.5) at++; } }
        return loud == 0 ? 0 : (double) at / loud;
    }

    /** What protection changes, as factors on a take's settings. */
    static final double COMPRESS = 0.3, COMPRESS_MAX = 0.8, COLOUR = 0.5, CLIP = 0.4, CLIP_PORTION = 0.5, EQ_STRENGTH = 0.5, MOST_LIMITING_DB = 1.0;

    static Engineer.Recipe protect(Engineer.Recipe t) {
        return new Engineer.Recipe(t.label, t.about + "; already-mastered protection", Math.min(COMPRESS_MAX, t.compressDb * COMPRESS),
                t.valve * COLOUR, t.iron * COLOUR, t.tape * COLOUR, t.attackMs, 0, t.maxClipDb * CLIP, t.clipPortion * CLIP_PORTION, t.preserve, true);
    }

    public static String plan() {
        return String.format(Locale.US, "Protection: corrective clean-up, harshness, sibilance and section moves left out; EQ at %.0f%% strength; "
                + "rides off; compression at %.0f%% (at most %.1f dB); colour at %.0f%%; clipper at %.0f%%; no density; a song already louder than the target is only turned down",
                EQ_STRENGTH * 100, COMPRESS * 100, COMPRESS_MAX, COLOUR * 100, CLIP * 100);
    }

    /** v0.9.1 limits on MEASURED gain reduction for a protected take (not the recipe's nominal values). */
    static final double MEASURED_COMP_MEAN = 0.8, MEASURED_COMP_MAX = 2.0, MEASURED_CLIP_MAX = 3.0, MEASURED_CLIP_PERCENT = 1.0;

    static List<String> exceeded(Engineer.Result r) {
        List<String> over = new ArrayList<>();
        if (r.compressMeanDb > MEASURED_COMP_MEAN + 0.05) over.add(String.format(Locale.US, "compressor averaged %.2f dB (limit %.1f)", r.compressMeanDb, MEASURED_COMP_MEAN));
        if (r.compressMaxDb > MEASURED_COMP_MAX + 0.05) over.add(String.format(Locale.US, "compressor reached %.2f dB (limit %.1f)", r.compressMaxDb, MEASURED_COMP_MAX));
        if (r.clipMaxDb > MEASURED_CLIP_MAX + 0.05) over.add(String.format(Locale.US, "clipper reached %.2f dB (limit %.1f)", r.clipMaxDb, MEASURED_CLIP_MAX));
        if (r.clippedPercent > MEASURED_CLIP_PERCENT + 0.01) over.add(String.format(Locale.US, "clipper worked on %.2f%% of the song (limit %.1f%%)", r.clippedPercent, MEASURED_CLIP_PERCENT));
        if (r.limiterMeanDb > MOST_LIMITING_DB + 0.05) over.add(String.format(Locale.US, "limiter averaged %.2f dB (limit %.1f)", r.limiterMeanDb, MOST_LIMITING_DB));
        return over;
    }

    /** A further-lightened recipe for a second pass when the first exceeded the measured limits. */
    static Engineer.Recipe lighter(Engineer.Recipe t) {
        return new Engineer.Recipe(t.label, t.about + "; second, lighter pass", t.compressDb * 0.5, t.valve, t.iron, t.tape, t.attackMs, 0,
                t.maxClipDb * 0.5, t.clipPortion * 0.5, t.preserve, true);
    }

    static String verify(Engineer.Result r) {
        List<String> over = exceeded(r);
        String measured = String.format(Locale.US, "measured: compressor %.2f dB average, %.2f dB most; clipper %.2f dB most on %.2f%% of the song; limiter %.2f dB average",
                r.compressMeanDb, r.compressMaxDb, r.clipMaxDb, r.clippedPercent, r.limiterMeanDb);
        return over.isEmpty() ? "Protection verified, " + measured : "Protection limits exceeded (" + String.join("; ", over) + "), " + measured;
    }
}
