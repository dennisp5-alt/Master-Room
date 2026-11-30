package com.dennis.masterroom.ui;

import android.app.ActivityManager;
import android.content.Context;

import java.util.Locale;

/**
 * How long a song the phone can master, from measured memory use rather than a guess.
 *
 * Measured with tools/MemoryCheck (the full path the app runs: prepare, three takes, the
 * distortion check, delivery), smallest heap that works:
 *   3:44 at 48 kHz (10.75M frames): fails at 215 MB, works at 250 MB
 *   7:28 at 48 kHz (21.5M frames):  fails at 420 MB, works at 470 MB
 * So mastering needs about 30 MB plus one MB per 48,900 frames (taking the upper figures).
 * Louder targets (-12, -11, -10 LUFS) need more, as the distortion check works harder:
 *   at -10, 3:44 fails at 280 MB (works at 300 MB); 5:50 works at 464 MB; 6:46 fails at 464 MB
 * so about one MB per 36,000 frames with no fixed part. Louder targets get their own limits.
 *
 * Two limits come from the phone's own large-heap size (largeHeap stays on: without it the heap
 * would be a fraction of this):
 *  - tested: what is left after the screens' share (RESERVE_MB), at FRAMES_PER_MB, which keeps
 *    an 8% margin under the measured rate. CI masters a song this long in that much heap.
 *  - hard: where the song cannot fit even with the whole heap. Longer files are refused.
 * In between, the song is tried with a clear warning, so a long Suno song is not turned away
 * when it may well work; if memory does run out, the app says so and keeps the session.
 * No minimum is promised: a phone with a small heap gets a short limit.
 */
final class Limits {
    private Limits() {}

    /** Measured frames per MB of heap, with an 8% margin. */
    static final double FRAMES_PER_MB = 45000;
    /** Measured rate with no margin, for the hard limit. */
    static final double MEASURED_FRAMES_PER_MB = 48900;
    /** The fixed part of mastering's memory, measured. */
    static final int FIXED_MB = 30;
    /** Heap the screens, playback and the rest of the app keep while mastering runs. */
    static final int SCREENS_MB = 48;
    /** Louder than -14 LUFS: measured frames per MB, and with the same 8% margin. */
    static final double LOUD_MEASURED_FRAMES_PER_MB = 36000, LOUD_FRAMES_PER_MB = 33000;

    private static long tested, hard, testedLoud, hardLoud;
    private static int heapMb;

    /** Sets both limits from the phone's large-heap size; returns the hard one (files longer are refused). */
    static long maxFrames(Context c) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        heapMb = am == null ? 256 : am.getLargeMemoryClass();
        return set(heapMb);
    }

    static long set(int mb) {
        heapMb = mb;
        tested = Math.max(0, (long) ((mb - SCREENS_MB - FIXED_MB) * FRAMES_PER_MB));
        hard = Math.max(tested, (long) ((mb - FIXED_MB) * MEASURED_FRAMES_PER_MB));
        testedLoud = Math.max(0, (long) ((mb - SCREENS_MB) * LOUD_FRAMES_PER_MB));
        hardLoud = Math.max(testedLoud, (long) (mb * LOUD_MEASURED_FRAMES_PER_MB));
        return Math.min(Integer.MAX_VALUE - 16L, hard);
    }

    static long tested() { return tested; }
    static long hard() { return hard; }
    static boolean louder(double lufs) { return lufs > -13.95; }
    static long tested(double lufs) { return louder(lufs) ? testedLoud : tested; }
    static long hard(double lufs) { return louder(lufs) ? hardLoud : hard; }

    /**
     * Checked when Master It is pressed, for the chosen loudness. Returns null when the song fits the
     * tested limit, a warning when it is between the limits (it is still tried), or a refusal
     * (starting with "Too long") when it cannot fit at this loudness.
     */
    static String forTarget(long frames, int rate, double lufs) {
        if (frames <= 0 || tested <= 0) return null;
        String at = String.format(Locale.US, "%.0f LUFS", lufs);
        if (frames > hard(lufs)) {
            return "Too long to master at " + at + " on this phone (" + clock(frames / (double) rate) + "; the most at this rate is " + clock(hard(lufs) / (double) rate) + ")."
                    + (louder(lufs) && frames <= hard ? " At -14 LUFS it fits." : " A shorter edit or a 44.1 kHz copy will work.");
        }
        if (frames > tested(lufs)) {
            return String.format(Locale.US, "This song is longer than the %s this phone is tested to master at %s and %.1f kHz. It may run out of memory; if it does, nothing is lost.",
                    clock(tested(lufs) / (double) rate), at, rate / 1000.0);
        }
        return null;
    }
    static int heapMb() { return heapMb; }

    /** A warning for a song over the tested length, or null when it is within it. */
    static String warning(long frames, int rate) {
        if (tested <= 0 || frames <= tested) return null;
        return String.format(Locale.US, "This song is %s at %.1f kHz, longer than the %s this phone is tested to master at that rate. "
                        + "It may run out of memory; if it does, nothing is lost, and a 44.1 kHz copy or a shorter edit will work.",
                clock(frames / (double) rate), rate / 1000.0, clock(tested / (double) rate));
    }

    /** The limits in words, for when memory runs out anyway. */
    static String advice() {
        if (tested <= 0) return "Try a shorter song, or a 44.1 kHz copy.";
        return String.format(Locale.US, "This phone is tested to master songs up to %s at 48 kHz (%s at 44.1 kHz) at -14 LUFS, and %s at 48 kHz at louder levels.",
                clock(tested / 48000.0), clock(tested / 44100.0), clock(testedLoud / 48000.0));
    }

    private static String clock(double seconds) {
        int s = (int) Math.floor(seconds);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }
}
