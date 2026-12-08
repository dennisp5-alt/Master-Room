package com.dennis.masterroom.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v0.9: recognises a source that has already been mastered (dense, loud, limited), as most Suno downloads
 * are, and, when protection is switched on, plans a lighter hand: less compression, clipping, colour and
 * corrective processing, and no pushing a song that is already loud. It only describes what it measures;
 * it says nothing about who or what made the recording.
 */
public final class Mastered {
    /** Thresholds, from published loudness practice: commercial masters sit near -8 to -11 LUFS with a peak-to-loudness ratio of 6-10 dB (sample peak). */
    static final double LOUD_LUFS = -12.0, DENSE_PLR = 10.0, HOT_TP = -1.5, FLAT_RUNS = 20;

    public static final class Finding {
        public double lufs, truePeakDb, samplePeakDb, plrDb, lra;
        public int flatPeaks;
        public boolean mastered;
        public final List<String> reasons = new ArrayList<>();
        public String describe() {
            String m = String.format(Locale.US, "%.1f LUFS, sample peak %.1f dBFS, true peak %.1f dBTP, peak-to-loudness %.1f dB, range %.1f LU, %d flat-topped peaks",
                    lufs, samplePeakDb, truePeakDb, plrDb, lra, flatPeaks);
            return (mastered ? "Already mastered (" + String.join("; ", reasons) + "): " : "Not already mastered: ") + m;
        }
    }

    private Mastered() {}

    public static Finding find(Listen before, int flatPeaks) {
        Finding f = new Finding();
        f.lufs = before.loudness.integrated; f.truePeakDb = before.truePeakDb; f.samplePeakDb = before.peakDb; f.lra = before.loudness.lra;
        // Sample peak, not true peak: a hard-limited master's inter-sample overs would otherwise make it look less dense.
        f.plrDb = f.samplePeakDb - f.lufs; f.flatPeaks = flatPeaks;
        boolean loud = f.lufs >= LOUD_LUFS, dense = f.plrDb <= DENSE_PLR, hot = f.samplePeakDb >= HOT_TP;
        if (loud && dense && hot) f.reasons.add("loud, dense and peaking near full scale");
        if (flatPeaks >= FLAT_RUNS && f.lufs >= LOUD_LUFS - 1) f.reasons.add(flatPeaks + " flat-topped peaks from earlier limiting or clipping");
        f.mastered = !f.reasons.isEmpty();
        return f;
    }

    /** What protection changes, as factors on a take's settings. Applied only when switched on and detected. */
    static final double COMPRESS = 0.3, COMPRESS_MAX = 0.8, COLOUR = 0.5, CLIP = 0.4, CLIP_PORTION = 0.5, EQ_STRENGTH = 0.5, MOST_LIMITING_DB = 1.0;

    /** The lighter recipe a protected take uses. */
    static Engineer.Recipe protect(Engineer.Recipe t) {
        return new Engineer.Recipe(t.label, t.about + "; already-mastered protection", Math.min(COMPRESS_MAX, t.compressDb * COMPRESS),
                t.valve * COLOUR, t.iron * COLOUR, t.tape * COLOUR, t.attackMs, 0, t.maxClipDb * CLIP, t.clipPortion * CLIP_PORTION, t.preserve, true);
    }

    public static String plan() {
        return String.format(Locale.US, "Protection: corrective clean-up, harshness, sibilance and section moves left out; EQ at %.0f%% strength; "
                + "rides off; compression at %.0f%% (at most %.1f dB); colour at %.0f%%; clipper at %.0f%%; no density; a song already louder than the target is only turned down",
                EQ_STRENGTH * 100, COMPRESS * 100, COMPRESS_MAX, COLOUR * 100, CLIP * 100);
    }
}
