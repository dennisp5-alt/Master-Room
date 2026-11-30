package com.dennis.masterroom.engine;

import java.util.Locale;

/**
 * An estimate of what Spotify's loudness normalisation would do to a master, from Spotify's
 * published rules (support.spotify.com, "Loudness normalization"):
 *  - Loud -11, Normal -14 (the standard), Quiet -19 LUFS integrated, ITU 1770.
 *  - Louder masters are turned down to the level.
 *  - Normal and Quiet turn a softer master up only as far as its headroom allows, leaving 1 dB
 *    for lossy encoding: true peak no higher than -1 dBTP after the gain.
 *  - Loud turns it up regardless of peaks, with a limiter at -1 dB (sample values).
 *  - Whole albums played in order get one gain for the album, so these per-track numbers apply
 *    to playlists and shuffle.
 * This is arithmetic on measured numbers, not Spotify's own processing, which is not public. It
 * changes nothing in the audio and is separate from the level-matched A/B comparison.
 */
public final class Spotify {
    private Spotify() {}

    public enum Level {
        LOUD("Loud", -11), NORMAL("Normal", -14), QUIET("Quiet", -19);
        public final String label; public final double lufs;
        Level(String label, double lufs) { this.label = label; this.lufs = lufs; }
    }

    public static final class Estimate {
        public Level level;
        /** The gain Spotify would aim for, and the gain it would likely apply. */
        public double wantedDb, gainDb;
        /** Loudness and true peak after that gain (before any Loud-mode limiting). */
        public double lufsAfter, truePeakAfterDb;
        /** Normal or Quiet stopped short of the level to keep 1 dB of headroom. */
        public boolean headroomLimited;
        /** Loud: how far Spotify's limiter would have to pull peaks down, in dB; 0 when it would not act. */
        public double limitedDb;

        public String words() {
            String what;
            if (Math.abs(gainDb) < 0.2) what = "left about as it is";
            else if (gainDb < 0) what = String.format(Locale.US, "turned down %.1f dB", -gainDb);
            else what = String.format(Locale.US, "turned up %.1f dB", gainDb);
            StringBuilder b = new StringBuilder(String.format(Locale.US, "%s (%.0f LUFS): %s", level.label, level.lufs, what));
            if (headroomLimited) b.append(String.format(Locale.US, ", stopping %.1f dB short of the level to keep its peaks below -1 dBTP", wantedDb - gainDb));
            if (limitedDb > 0.05) b.append(String.format(Locale.US, ", with Spotify's limiter holding back about %.1f dB of peaks", limitedDb));
            return b.toString();
        }
    }

    /**
     * @param lufs integrated loudness of the master
     * @param truePeakDb its true peak (dBTP)
     * @param samplePeakDb its highest sample (dBFS), which Spotify's Loud limiter works on
     */
    public static Estimate estimate(Level level, double lufs, double truePeakDb, double samplePeakDb) {
        Estimate e = new Estimate();
        e.level = level;
        e.wantedDb = level.lufs - lufs;
        e.gainDb = e.wantedDb;
        if (e.wantedDb > 0) {
            if (level == Level.LOUD) {
                e.limitedDb = Math.max(0, samplePeakDb + e.wantedDb + 1);
            } else {
                double room = Math.max(0, -1 - truePeakDb);
                if (room < e.wantedDb) { e.gainDb = room; e.headroomLimited = true; }
            }
        }
        e.lufsAfter = lufs + e.gainDb;
        e.truePeakAfterDb = truePeakDb + e.gainDb;
        return e;
    }

    /** All three levels, one per line, labelled as an estimate. */
    public static String summary(double lufs, double truePeakDb, double samplePeakDb) {
        StringBuilder b = new StringBuilder();
        for (Level l : new Level[]{Level.NORMAL, Level.LOUD, Level.QUIET}) {
            if (b.length() > 0) b.append('\n');
            b.append(estimate(l, lufs, truePeakDb, samplePeakDb).words());
        }
        return b.toString();
    }

    public static final String NOTE = "Estimate from Spotify's published normalisation rules and this file's measured loudness and peaks. "
            + "Spotify's own processing is not public, and albums played in order get one gain for the whole album.";
}
