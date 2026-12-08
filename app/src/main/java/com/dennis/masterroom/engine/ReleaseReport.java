package com.dennis.masterroom.engine;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v0.9 professional release verification report. Every line is PASS, WARNING, FAIL or NOT TESTED, never
 * blank and never a silent pass: a check that did not run, ran partly, or failed says so. It also carries the
 * provenance record (source, processing, files). It cannot approve release quality on its own: that is
 * decided by level-matched listening and blind comparison.
 */
public final class ReleaseReport {
    public enum Status { PASS, WARNING, FAIL, NOT_TESTED;
        public String word() { return this == NOT_TESTED ? "NOT TESTED" : name(); } }

    public static final class Line {
        public final String check; public final Status status; public final String detail;
        Line(String check, Status status, String detail) { this.check = check; this.status = status; this.detail = detail; }
    }

    public final List<Line> lines = new ArrayList<>();
    public final List<String> provenance = new ArrayList<>();

    public void add(String check, Status status, String detail) { lines.add(new Line(check, status, detail)); }

    public Status overall() {
        Status worst = Status.PASS;
        for (Line l : lines) {
            if (l.status == Status.FAIL) return Status.FAIL;
            if (l.status == Status.NOT_TESTED || l.status == Status.WARNING) worst = Status.WARNING;
        }
        return worst;
    }

    public long count(Status s) { return lines.stream().filter(l -> l.status == s).count(); }

    public String text() {
        StringBuilder b = new StringBuilder("RELEASE VERIFICATION\n");
        b.append(String.format(Locale.US, "Summary: %d PASS, %d WARNING, %d FAIL, %d NOT TESTED%n", count(Status.PASS), count(Status.WARNING), count(Status.FAIL), count(Status.NOT_TESTED)));
        for (Line l : lines) b.append(String.format(Locale.US, "[%s] %s: %s%n", l.status.word(), l.check, l.detail));
        b.append("These checks measure the files. They cannot approve the sound: decide by level-matched listening and a blind comparison.\n");
        if (!provenance.isEmpty()) { b.append("\nPROVENANCE\n"); for (String p : provenance) b.append(p).append('\n'); }
        return b.toString();
    }

    /** Builds the report for the selected final master. Any argument may be null, which makes that line NOT TESTED. */
    public static ReleaseReport build(Engineer.Session s, Engineer.Result r, List<ExportCheck.Result> exports, Streaming.Report full,
                                      Translation.Report translation, Forensics.Report forensics) {
        ReleaseReport rep = new ReleaseReport();
        // Exported files, reopened.
        if (exports == null || exports.isEmpty()) rep.add("Exported files", Status.NOT_TESTED, "no exported file was reopened");
        else for (ExportCheck.Result e : exports) rep.add("Exported file " + e.file, e.ok() ? Status.PASS : Status.FAIL, e.describe());
        // Loudness and true peak, from the reopened file where there is one.
        ExportCheck.Result first = exports == null ? null : exports.stream().filter(e -> e.opened).findFirst().orElse(null);
        if (r == null) rep.add("Loudness target", Status.NOT_TESTED, "no master");
        else {
            double lufs = first != null ? first.lufs : r.after.loudness.integrated, tp = first != null ? first.truePeakDb : r.after.truePeakDb;
            String from = first != null ? "measured from " + first.file : "measured from the master in memory (no file reopened)";
            double miss = lufs - r.askedLufs;
            rep.add("Loudness target", Math.abs(miss) <= 0.5 ? Status.PASS : miss < 0 ? Status.WARNING : Status.FAIL,
                    String.format(Locale.US, "%.2f LUFS for %.1f asked (%s)%s", lufs, r.askedLufs, from, miss < -0.5 ? "; stopped short to stay clean" : ""));
            rep.add("True peak ceiling", tp <= r.ceilingDb + 0.01 ? Status.PASS : Status.FAIL, String.format(Locale.US, "%.2f dBTP against a %.1f dBTP ceiling (%s)", tp, r.ceilingDb, from));
            String d = r.verdict == null || r.verdict.isEmpty() ? null : r.verdict;
            rep.add("Distortion check", d == null ? Status.NOT_TESTED : d.contains("may be audible") ? Status.WARNING : Status.PASS, d == null ? "not run" : d);
            Streaming.Report q = r.streaming;
            rep.add("Codec check, loudest 12 s", codecStatus(q), codecDetail(q));
        }
        rep.add("Codec check, full track", codecStatus(full), codecDetail(full));
        if (translation == null) rep.add("Playback translation", Status.NOT_TESTED, "not run");
        else {
            rep.add("Mono compatibility", st(translation.monoStatus), String.format(Locale.US, "loudness change %.1f dB, correlation %.2f, out of phase %.1f%% of the time", translation.monoLossDb, translation.correlation, translation.negativePercent));
            rep.add("Low end in mono", st(translation.lowStatus), String.format(Locale.US, "%.1f dB below 120 Hz when summed", translation.lowCancelDb));
            rep.add("Small speaker", st(translation.smallStatus), String.format(Locale.US, "%.1f dB quieter through 180 Hz-10 kHz", translation.smallSpeakerLossDb));
            rep.add("Stereo balance", st(translation.balanceStatus), String.format(Locale.US, "left %+.1f dB against right", translation.balanceDb));
        }
        rep.add("Forensics inspector", forensics == null ? Status.NOT_TESTED : Status.PASS, forensics == null ? "not run (optional)" : "run; see its findings (informational, not a quality verdict)");
        rep.add("Listening", Status.NOT_TESTED, "level-matched and blind comparison are done by ear, not by this report");
        // Provenance.
        if (s != null) {
            rep.provenance.add(String.format(Locale.US, "Source: %.1f LUFS, %.1f dBTP as delivered to Master Room", s.before.loudness.integrated, s.before.truePeakDb));
            if (s.mastered != null) rep.provenance.add("Already-mastered check: " + s.mastered.describe() + (s.protect ? " — protection applied" : " — no protection applied"));
            for (String n : s.notes) rep.provenance.add("Shared processing: " + n);
        }
        if (r != null) {
            rep.provenance.add("Take: " + r.take.label + " (" + r.take.settings() + ")");
            for (String n : r.notes) rep.provenance.add("Take processing: " + n);
        }
        if (exports != null) for (ExportCheck.Result e : exports) rep.provenance.add("Delivered: " + e.file + " SHA-256 " + e.sha256);
        rep.provenance.add("Made with Master Room. Source and processing are recorded as they happened; no provenance or watermark is altered or removed.");
        return rep;
    }

    /** A source-file line for the provenance record: name, size, SHA-256 and the decoder's description. */
    public static String source(File f, SourceInfo info) {
        try {
            return String.format(Locale.US, "Source file: %s, %d bytes, SHA-256 %s%s", f.getName(), f.length(), ExportCheck.sha256(f), info == null ? "" : ", " + info.words());
        } catch (java.io.IOException e) { return "Source file: " + f.getName() + " (could not be hashed: " + e.getMessage() + ")"; }
    }

    static Status codecStatus(Streaming.Report q) {
        if (q == null) return Status.NOT_TESTED;
        switch (q.status()) {
            case "COMPLETE": return q.worstPeakDb > 0 ? Status.WARNING : Status.PASS;
            case "INCOMPLETE": return Status.WARNING;
            case "FAILED": return Status.FAIL;
            default: return Status.NOT_TESTED;
        }
    }

    static String codecDetail(Streaming.Report q) {
        if (q == null) return "not run";
        StringBuilder b = new StringBuilder(q.status() + ", " + q.coverage + ", " + q.lines.size() + " of " + q.attempted + " codecs");
        for (Streaming.Line l : q.lines) b.append(String.format(Locale.US, "; %s %.2f dBTP (%+.2f LU)", l.name, l.truePeakDb, l.lufsChange));
        for (String f : q.failures) b.append("; failed: ").append(f);
        if (q.status().equals("COMPLETE") && q.worstPeakDb > 0) b.append("; over 0 dBTP after encoding");
        return b.toString();
    }

    private static Status st(String s) { return "PASS".equals(s) ? Status.PASS : "FAIL".equals(s) ? Status.FAIL : "WARNING".equals(s) ? Status.WARNING : Status.NOT_TESTED; }
}
