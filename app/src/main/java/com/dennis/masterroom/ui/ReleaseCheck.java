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
        boolean fullCodec = true;
        /** v0.9.1: the take's measured protection outcome; empty when it was not protected. */
        String protection = "";
        final List<String> provenance = new ArrayList<>();
    }

    private ReleaseCheck() {}

    /**
     * v0.9.5: the full-track codec check depends only on the take's audio, so a take saved again (another
     * format, or after a failed save) reuses the result it already has. A check that did not complete is
     * not kept, so it runs again next time.
     */
    private static final java.util.Map<String, Streaming.Report> codecChecks = new java.util.LinkedHashMap<String, Streaming.Report>(8, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Streaming.Report> e) { return size() > 6; }
    };

    static Streaming.Report codecCheck(File masterWav, Audio master) {
        String key = masterWav.getAbsolutePath() + "|" + masterWav.length() + "|" + masterWav.lastModified();
        synchronized (codecChecks) {
            Streaming.Report kept = codecChecks.get(key);
            if (kept != null) return kept;
        }
        Streaming.Report r = Streaming.checkFull(master);
        if ("COMPLETE".equals(r.status())) synchronized (codecChecks) { codecChecks.put(key, r); }
        return r;
    }

    /** @param delivered the files as published (read back from their pending entries), WAV and/or FLAC */
    static ReleaseReport run(File masterWav, List<File> delivered, Context c) {
        List<ExportCheck.Result> exports = new ArrayList<>();
        Streaming.Report full = null;
        Translation.Report tr = null;
        Audio master = null;
        try {
            master = Wav.read(masterWav);
        } catch (Exception | OutOfMemoryError e) {
            c.provenance.add("Final master could not be reopened for the checks: " + (e instanceof OutOfMemoryError ? "not enough memory" : e.getMessage()));
        }
        int rate = master == null ? 0 : master.rate;
        for (File f : delivered) {
            ExportCheck.Result r = ExportCheck.verify(f, master, 24, rate);
            r.file = f.getName().replaceFirst("^check-\\d+-", "");
            exports.add(r);
        }
        if (master != null) {
            if (c.fullCodec) full = codecCheck(masterWav, master);
            try { tr = Translation.check(master); } catch (OutOfMemoryError e) { tr = null; }
        }
        ReleaseReport rep = ReleaseReport.forFiles(c.asked, c.ceiling, c.verdict, c.quick, exports, full, tr, null, c.provenance);
        rep.protection(c.protection);
        if (!c.fullCodec) rep.note("Codec check, full track", "switched off in Settings (the 12-second check still ran)");
        return rep;
    }
}
