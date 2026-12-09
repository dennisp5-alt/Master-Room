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

    /** Replaces a line's detail, keeping it NOT TESTED (e.g. a check switched off). */
    public void note(String check, String detail) {
        for (int i = 0; i < lines.size(); i++) if (lines.get(i).check.equals(check)) lines.set(i, new Line(check, Status.NOT_TESTED, detail));
    }

    public String firstFailure() {
        for (Line l : lines) if (l.status == Status.FAIL) return l.check + ": " + l.detail;
        return "";
    }

    public Status overall() {
        Status worst = Status.PASS;
        for (Line l : lines) {
            if (l.status == Status.FAIL) return Status.FAIL;
            if (l.status == Status.NOT_TESTED || l.status == Status.WARNING) worst = Status.WARNING;
        }
        return worst;
    }

    public long count(Status s) { return lines.stream().filter(l -> l.status == s).count(); }

    /** v0.9.1: technical file integrity is kept apart from audio measurements and from listening. */
    static String group(Line l) {
        if (l.check.startsWith("Exported file") || l.check.equals("Exported files")) return "TECHNICAL FILE INTEGRITY";
        if (l.check.equals("Listening")) return "LISTENING (subjective; not assessed by this report)";
        if (l.check.startsWith("Forensics")) return "DIAGNOSTICS (informational)";
        return "AUDIO MEASUREMENTS (automated; not a judgement of how it sounds)";
    }

    /** The worst status among lines of one group (NOT TESTED counts as not passed). */
    public Status statusOf(String groupStart) {
        Status worst = null;
        for (Line l : lines) {
            if (!group(l).startsWith(groupStart)) continue;
            if (l.status == Status.FAIL) return Status.FAIL;
            if (worst == null || l.status.ordinal() > worst.ordinal()) worst = l.status;
        }
        return worst == null ? Status.NOT_TESTED : worst;
    }

    /** One line for the save message, shown before the save is called successful. */
    public String summary() {
        return String.format(Locale.US, "File integrity %s; measurements %d PASS, %d WARNING, %d FAIL, %d NOT TESTED; listening not assessed",
                statusOf("TECHNICAL").word(), count(Status.PASS), count(Status.WARNING), count(Status.FAIL), count(Status.NOT_TESTED));
    }

    public String text() {
        StringBuilder b = new StringBuilder("RELEASE VERIFICATION\n");
        b.append(String.format(Locale.US, "Summary: %d PASS, %d WARNING, %d FAIL, %d NOT TESTED%n", count(Status.PASS), count(Status.WARNING), count(Status.FAIL), count(Status.NOT_TESTED)));
        for (String g : new String[]{"TECHNICAL", "AUDIO", "DIAGNOSTICS", "LISTENING"}) {
            boolean head = false;
            for (Line l : lines) {
                if (!group(l).startsWith(g)) continue;
                if (!head) { b.append('\n').append(group(l)).append('\n'); head = true; }
                b.append(String.format(Locale.US, "[%s] %s: %s%n", l.status.word(), l.check, l.detail));
            }
        }
        b.append("\nThese checks measure the files. They cannot approve the sound: decide by level-matched listening and a blind comparison.\n");
        if (!provenance.isEmpty()) { b.append("\nPROVENANCE\n"); for (String p : provenance) b.append(p).append('\n'); }
        return b.toString();
    }

    /** Builds the report for the selected final master. Any argument may be null, which makes that line NOT TESTED. */
    public static ReleaseReport build(Engineer.Session s, Engineer.Result r, List<ExportCheck.Result> exports, Streaming.Report full,
                                      Translation.Report translation, Forensics.Report forensics) {
        ReleaseReport rep = new ReleaseReport();
        // Exported files, reopened.
        if (exports == null || exports.isEmpty()) rep.add("Exported files", Status.NOT_TESTED, "no exported file was reopened");
        else for (ExportCheck.Result e : exports) {
            rep.add("Exported file " + e.file, e.memoryShort ? Status.NOT_TESTED : e.integrityPassed() ? Status.PASS : Status.FAIL, e.describe());
            // v0.9.1: PCM equivalence is its own line; without a reference it is NOT TESTED, never PASS.
            rep.add("Exported file " + e.file + ", PCM against the master", !e.opened || e.memoryShort || !e.pcmCompared() ? Status.NOT_TESTED : e.pcmDifferences == 0 ? Status.PASS : Status.FAIL,
                    !e.pcmCompared() ? "no reference master to compare with" : e.pcmDifferences == 0 ? "every sample identical" : e.pcmDifferences + " samples differ");
        }
        // Loudness and true peak, from the reopened file where there is one.
        ExportCheck.Result first = exports == null ? null : exports.stream().filter(e -> e.opened).findFirst().orElse(null);
        if (r == null) rep.add("Loudness target", Status.NOT_TESTED, "no master");
        else { rep.targetLines(r.askedLufs, r.ceilingDb, first, r.after.loudness.integrated, r.after.truePeakDb, r.verdict, r.streaming); rep.protection(r.protection); }
        rep.add("Codec check, full track", codecStatus(full), codecDetail(full));
        rep.unavailableLines(full);
        if (translation == null) rep.add("Playback translation", Status.NOT_TESTED, "not run");
        else if ("silent".equals(translation.content)) rep.add("Playback translation", Status.NOT_TESTED, "the master is silent");
        else {
            if (!"stereo".equals(translation.content)) rep.add("Channel content", translation.content.contains("silent") ? Status.FAIL : Status.PASS, translation.content);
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
        rep.provenance.add("Made with Master Room. Source and processing are recorded as they happened. Master Room does not perform dedicated watermark manipulation. Watermark survival is not verified.");
        return rep;
    }

    /** Loudness, true peak, distortion and 12-second codec lines. NaN asked or a null first file are reported honestly. */
    void targetLines(double asked, double ceiling, ExportCheck.Result first, double memLufs, double memTp, String verdict, Streaming.Report quick) {
        boolean fromFile = first != null && first.opened;
        if (Double.isNaN(asked)) add("Loudness target", Status.NOT_TESTED, "the asked loudness is not known for this take (restored from an older session)");
        else if (!fromFile && Double.isNaN(memLufs)) add("Loudness target", Status.NOT_TESTED, "no reopened file and no measured master");
        else {
            double lufs = fromFile ? first.lufs : memLufs, tp = fromFile ? first.truePeakDb : memTp;
            String from = fromFile ? "measured from " + first.file : "measured from the master in memory (no file reopened)";
            double miss = lufs - asked;
            add("Loudness target", Math.abs(miss) <= 0.5 ? Status.PASS : miss < 0 ? Status.WARNING : Status.FAIL,
                    String.format(Locale.US, "%.2f LUFS for %.1f asked (%s)%s", lufs, asked, from, miss < -0.5 ? "; stopped short to stay clean" : ""));
            add("True peak ceiling", tp <= ceiling + 0.01 ? Status.PASS : Status.FAIL, String.format(Locale.US, "%.2f dBTP against a %.1f dBTP ceiling (%s)", tp, ceiling, from));
        }
        String d = verdict == null || verdict.isEmpty() ? null : verdict;
        add("Distortion check", d == null ? Status.NOT_TESTED : d.contains("may be audible") ? Status.WARNING : Status.PASS, d == null ? "not available" : d);
        add("Codec check, loudest 12 s", codecStatus(quick), codecDetail(quick));
        unavailableLines(quick);
    }

    /** v0.9.1: a codec this device lacks is its own NOT TESTED line, so it is never read as verified. */
    void unavailableLines(Streaming.Report q) {
        if (q == null) return;
        for (String u : q.unavailable) {
            String check = "Codec " + u.replaceFirst(" \\(.*", "");
            boolean seen = false;
            for (Line l : lines) if (l.check.equals(check)) seen = true;
            if (!seen) add(check, Status.NOT_TESTED, u + ": not verified");
        }
    }

    /** v0.9.1: the already-mastered protection outcome for the saved take (null when the take was not protected). */
    public void protection(String note) {
        if (note == null || note.isEmpty()) return;
        add("Already-mastered protection", note.startsWith("Protection verified") ? Status.PASS : Status.WARNING, note);
    }

    /** For the phone's save: what is known about the chosen take, plus the files as written. */
    public static ReleaseReport forFiles(double asked, double ceiling, String verdict, Streaming.Report quick, List<ExportCheck.Result> exports,
                                         Streaming.Report full, Translation.Report translation, Forensics.Report forensics, List<String> provenance) {
        ReleaseReport rep = build(null, null, exports, full, translation, forensics);
        ExportCheck.Result first = exports == null ? null : exports.stream().filter(e -> e.opened).findFirst().orElse(null);
        ReleaseReport out = new ReleaseReport();
        for (Line l : rep.lines) {
            if (l.check.equals("Loudness target")) out.targetLines(asked, ceiling, first, Double.NaN, Double.NaN, verdict, quick);
            else out.lines.add(l);
        }
        if (provenance != null) out.provenance.addAll(provenance);
        out.provenance.addAll(rep.provenance);
        return out;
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
        if ("NOT RUN".equals(q.status())) return "NOT RUN, " + q.coverage + (q.notRunReason.isEmpty() ? "" : ": " + q.notRunReason);
        StringBuilder b = new StringBuilder(q.status() + ", " + q.coverage + ", " + q.lines.size() + " of " + q.attempted + " codecs");
        for (String u : q.unavailable) b.append("; unavailable: ").append(u);
        for (Streaming.Line l : q.lines) b.append(String.format(Locale.US, "; %s %.2f dBTP (%+.2f LU)", l.name, l.truePeakDb, l.lufsChange));
        for (String f : q.failures) b.append("; failed: ").append(f);
        if (q.status().equals("COMPLETE") && q.worstPeakDb > 0) b.append("; over 0 dBTP after encoding");
        return b.toString();
    }

    private static Status st(String s) { return "PASS".equals(s) ? Status.PASS : "FAIL".equals(s) ? Status.FAIL : "WARNING".equals(s) ? Status.WARNING : Status.NOT_TESTED; }
}
