package com.dennis.masterroom.ui;

import com.dennis.masterroom.engine.Audio;
import com.dennis.masterroom.engine.ExportCheck;
import com.dennis.masterroom.engine.Forensics;
import com.dennis.masterroom.engine.ReleaseReport;
import com.dennis.masterroom.engine.Streaming;
import com.dennis.masterroom.engine.Translation;
import com.dennis.masterroom.engine.Wav;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * v0.9 save-time release verification for the chosen take: reopens the 24-bit WAV and the FLAC exactly as
 * they will be published, runs the full-track codec check and the translation diagnostics on the final PCM,
 * and returns the PASS / WARNING / FAIL / NOT TESTED report that goes into the session report. Anything it
 * cannot do (memory, a missing encoder) is reported as such, never as a pass.
 */
final class ReleaseCheck {
    static final class Context {
        double asked = Double.NaN, ceiling = -1;
        String verdict;
        Streaming.Report quick;
        final List<String> provenance = new ArrayList<>();
    }

    private ReleaseCheck() {}

    static String run(File masterWav, File flacOrNull, ExportFormat format, Context c) {
        List<ExportCheck.Result> exports = new ArrayList<>();
        Streaming.Report full = null;
        Translation.Report tr = null;
        Audio master = null;
        try {
            master = Wav.read(masterWav);
        } catch (Exception | OutOfMemoryError e) {
            c.provenance.add("Final master could not be reopened for the checks: " + (e instanceof OutOfMemoryError ? "not enough memory" : e.getMessage()));
        }
        // The master WAV holds the published PCM (its integers are what the WAV copy and the FLAC carry).
        if (format.wav || master == null) exports.add(ExportCheck.verify(masterWav, master, 24, master == null ? 0 : master.rate));
        if (flacOrNull != null) exports.add(ExportCheck.verify(flacOrNull, master, 24, master == null ? 0 : master.rate));
        if (master != null) {
            full = Streaming.checkFull(master);
            try { tr = Translation.check(master); } catch (OutOfMemoryError e) { tr = null; }
        }
        Forensics.Report none = null;
        return ReleaseReport.forFiles(c.asked, c.ceiling, c.verdict, c.quick, exports, full, tr, none, c.provenance).text();
    }
}
