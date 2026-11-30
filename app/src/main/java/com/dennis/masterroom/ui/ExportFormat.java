package com.dennis.masterroom.ui;

import java.util.ArrayList;
import java.util.List;

/**
 * Selects the LOSSLESS delivery files only. Internal 16-bit WAVs and MP3 codecs still
 * exist for mastering, streaming checks and regression tests; they are not exported.
 */
enum ExportFormat {
    FLAC(true, false, "24-bit FLAC"),
    WAV(false, true, "24-bit WAV"),
    BOTH(true, true, "24-bit WAV + FLAC");

    final boolean flac;
    final boolean wav;
    final String label;

    ExportFormat(boolean flac, boolean wav, String label) {
        this.flac = flac;
        this.wav = wav;
        this.label = label;
    }

    /** Migrate the old 'Also FLAC' preference without surprising existing users. */
    static ExportFormat restore(String saved, boolean oldFlacEnabled) {
        if (saved == null) return oldFlacEnabled ? BOTH : FLAC;
        try { return valueOf(saved); }
        catch (IllegalArgumentException e) { return FLAC; }
    }

    /** The only filenames the normal delivery export is permitted to publish. */
    List<String> files(String base) {
        List<String> names = new ArrayList<>();
        if (wav) names.add(base + "_24bit.wav");
        if (flac) names.add(base + "_24bit.flac");
        names.add(base + "_session.txt");
        return names;
    }

    String explanation() {
        switch (this) {
            case WAV:
                return "24-bit WAV at the master's native sample rate, plus a session report. Uncompressed; no MP3 or 16-bit copy.";
            case BOTH:
                return "24-bit WAV and verified 24-bit FLAC at the same native sample rate, plus a session report. No MP3 or 16-bit copy.";
            default:
                return "Verified 24-bit FLAC at the master's native sample rate, plus a session report. Lossless and compact; no MP3 or 16-bit copy.";
        }
    }
}
