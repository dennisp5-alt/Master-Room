package com.dennis.masterroom.ui;

import android.app.ActivityManager;
import android.content.Context;

import java.util.Locale;

/**
 * How long a song the phone can master, from measured memory use rather than a guess.
 *
 * Measured with tools/MemoryCheck (the same full path the app runs: prepare, three takes, the
 * distortion check, delivery): the heap a song needs grows in step with its length in frames.
 * FRAMES_PER_MB is the measured frames per megabyte of heap with a margin kept back, so a song at
 * the limit still has room. The phone's own large-heap size (largeHeap is on) sets the budget,
 * so a phone with more memory gets a longer limit.
 */
final class Limits {
    private Limits() {}

    /** Frames per MB of heap: 224 s at 48 kHz (10.75M frames) masters in 300 MB, about 35,800 per MB; 8% kept back. */
    static final double FRAMES_PER_MB = 33000;
    /** Heap kept for the screens, playback and everything that is not the song. */
    static final int RESERVE_MB = 48;
    /** Never lower than this, so a small heap still takes an ordinary song (4:30 at 48 kHz). */
    static final long FLOOR = 270L * 48000;

    private static long frames;

    static long maxFrames(Context c) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        int mb = am == null ? 256 : am.getLargeMemoryClass();
        frames = Math.max(FLOOR, Math.min(Integer.MAX_VALUE - 16L, (long) ((mb - RESERVE_MB) * FRAMES_PER_MB)));
        return frames;
    }

    /** The limit in words, for when memory runs out anyway. */
    static String advice() {
        if (frames <= 0) return "Try a shorter song, or a 44.1 or 48 kHz copy.";
        return String.format(Locale.US, "The most this phone takes is about %.0f minutes at 48 kHz (%.0f at 96 kHz).",
                frames / 48000.0 / 60, frames / 96000.0 / 60);
    }
}
