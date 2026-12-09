package com.dennis.masterroom.engine;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.Collections;

/**
 * v0.9 checks: Preserve take, already-mastered protection, full-track codec status, export reopening,
 * translation, forensics and the release report. Synthetic material: useful for measuring, useless for judging sound.
 */
public final class V09Checks {
    static int failures;
    static void ok(boolean c, String what) { System.out.println((c ? "PASS " : "FAIL ") + what); if (!c) failures++; }
    static final Engineer.Progress QUIET = (s, p) -> {};

    /** A loud, limited copy, like a streaming-ready master: gain, then a look-ahead brickwall limiter at -0.3 dBFS. */
    static Audio denseMaster(Audio in) {
        Audio a = in.gained(-9 - Loudness.measure(in).integrated + 5); // pushed well into the limiter
        int n = a.frames(), look = a.rate / 500, rel = a.rate / 20; // 2 ms look-ahead, 50 ms release
        float ceiling = (float) Math.pow(10, -0.3 / 20);
        double[] need = new double[n];
        for (int i = 0; i < n; i++) need[i] = Math.min(1, ceiling / Math.max(1e-9, Math.max(Math.abs(a.l[i]), Math.abs(a.r[i]))));
        double g = 1, fall = Math.exp(-1.0 / rel);
        java.util.ArrayDeque<Integer> win = new java.util.ArrayDeque<>();
        float[] l = new float[n], r = new float[n];
        for (int i = 0; i < n + look; i++) {
            if (i < n) { while (!win.isEmpty() && need[win.peekLast()] >= need[i]) win.pollLast(); win.addLast(i); }
            int out = i - look;
            if (out < 0) continue;
            while (win.peekFirst() < out - look) win.pollFirst();
            double target = need[win.peekFirst()];
            g = target < g ? target : target - (target - g) * fall;
            l[out] = (float) (a.l[out] * g); r[out] = (float) (a.r[out] * g);
            float m = Math.max(Math.abs(l[out]), Math.abs(r[out]));
            if (m > ceiling) { l[out] *= ceiling / m; r[out] *= ceiling / m; }
        }
        return new Audio(l, r, a.rate);
    }

    public static void main(String[] args) throws Exception {
        Target t = Target.builtIn(Target.Style.values()[0]);
        Audio song = AudioIntegrity.song(48000, 30, 7);

        // 1. Preserve take: minimal intervention.
        Engineer.Session s = Engineer.prepare(song, t, -14, QUIET);
        Engineer.Result clean = Engineer.master(s, Engineer.Take.CLEAN, -14, QUIET);
        Engineer.Result keep = Engineer.master(s, Engineer.preserve(), -14, QUIET);
        ok(keep.compressMaxDb == 0 && keep.rideUpDb == 0 && keep.rideDownDb == 0, "Preserve: no bus compression or rides");
        ok(keep.clipMaxDb <= 0.01, "Preserve: no clipping (" + keep.clipMaxDb + " dB)");
        ok(keep.after.truePeakDb <= keep.ceilingDb + 0.01, "Preserve: true peak under the ceiling");
        ok(keep.after.loudness.lra >= clean.after.loudness.lra - 0.05, String.format("Preserve keeps at least Clean's range (%.2f vs %.2f LU)", keep.after.loudness.lra, clean.after.loudness.lra));
        ok(keep.notes.stream().anyMatch(n -> n.startsWith("Preserve:")), "Preserve: says what it left out");
        ok(Arrays.stream(Engineer.Take.values()).noneMatch(x -> x.label.equals("Preserve")), "Preserve is not a default take (Clean, Warm, Punch unchanged)");

        // 2. Already-mastered source: a loud, limited master of the same song.
        Audio loud = denseMaster(song);
        Engineer.Session plain = Engineer.prepare(loud, t, -14, QUIET);
        ok(plain.mastered.mastered, "Detects an already-mastered source: " + plain.mastered.describe());
        ok(!plain.protect, "Detection alone changes nothing (protection off by default)");
        Engineer.Options o = new Engineer.Options(); o.protectMastered = true;
        Engineer.Session prot = Engineer.prepare(loud, t, -14, o, QUIET);
        ok(prot.protect, "Protection applies when switched on and detected");
        Engineer.Result a = Engineer.master(plain, Engineer.Take.PUNCH, -14, QUIET), b = Engineer.master(prot, Engineer.Take.PUNCH, -14, QUIET);
        ok(b.clipMaxDb <= a.clipMaxDb + 1e-9 && b.compressMeanDb <= a.compressMeanDb + 1e-9, String.format("Protected Punch: less clipping (%.2f vs %.2f dB) and compression (%.2f vs %.2f dB)", b.clipMaxDb, a.clipMaxDb, b.compressMeanDb, a.compressMeanDb));
        ok(b.after.loudness.lra >= a.after.loudness.lra - 0.05, String.format("Protected Punch keeps the source's range (%.2f vs %.2f LU)", b.after.loudness.lra, a.after.loudness.lra));
        ok(Math.abs(b.after.loudness.integrated + 14) <= 0.3, String.format("Protected Punch reaches -14 by turning down (%.2f LUFS)", b.after.loudness.integrated));
        ok(b.take.protectedTake && b.notes.stream().anyMatch(n -> n.startsWith("Already-mastered protection")), "Protected take is labelled");
        plain.release(); prot.release();
        // A dynamic source with protection on is unchanged.
        Engineer.Session dyn = Engineer.prepare(song, t, -14, o, QUIET);
        ok(!dyn.protect, "Dynamic source: protection does not engage");
        Engineer.Result c2 = Engineer.master(dyn, Engineer.Take.CLEAN, -14, QUIET);
        ok(Arrays.equals(c2.master.l, clean.master.l) && Arrays.equals(c2.master.r, clean.master.r), "Dynamic source with protection switched on: Clean PCM-identical");
        dyn.release();

        // 3. Full-track codec check with explicit status.
        Streaming.Report full = Streaming.checkFull(keep.master);
        ok("COMPLETE".equals(full.status()) && full.coverage.startsWith("full track") && full.lines.size() == 2, "Full-track codec check: " + full.status() + ", " + full.coverage);
        Streaming.phoneCodec = new Streaming.Codec() {
            public String name() { return "AAC"; }
            public Audio roundTrip(Audio in) throws java.io.IOException { throw new java.io.IOException("encoder unavailable"); }
        };
        Streaming.Report part = Streaming.checkFull(keep.master);
        Streaming.phoneCodec = null;
        ok("INCOMPLETE".equals(part.status()) && part.failures.get(0).contains("AAC"), "A failed codec makes the check INCOMPLETE, not safe: " + part.failures);
        ok(ReleaseReport.codecStatus(part) == ReleaseReport.Status.WARNING && ReleaseReport.codecStatus(null) == ReleaseReport.Status.NOT_TESTED, "Report: incomplete WARNING, missing NOT TESTED");
        Streaming.Report none = new Streaming.Report(); none.attempted = 2; none.failures.add("x");
        ok(ReleaseReport.codecStatus(none) == ReleaseReport.Status.FAIL, "Report: all codecs failed is FAIL");

        // 4. Export: reopen and measure the real file.
        File dir = new File(System.getProperty("java.io.tmpdir"), "mr-v09-" + System.nanoTime()); dir.mkdirs();
        File wav = new File(dir, "m_24bit.wav"), flac = new File(dir, "m_24bit.flac");
        Wav.write(wav, keep.master, 24);
        ExportCheck.Result ew = ExportCheck.verify(wav, keep.master, 24, 48000);
        ok(ew.ok() && ew.pcmDifferences == 0 && ew.bits == 24 && ew.rate == 48000, "WAV reopened: " + ew.describe());
        ok(Math.abs(ew.lufs - keep.after.loudness.integrated) < 0.02 && Math.abs(ew.truePeakDb - keep.after.truePeakDb) < 0.05, "WAV loudness and true peak match the master");
        Flac.encode(wav, flac, new Release.Info());
        ExportCheck.Result ef = ExportCheck.verify(flac, keep.master, 24, 48000);
        ok(ef.ok() && ef.integrityOk, "FLAC reopened: " + ef.describe());
        try (RandomAccessFile f = new RandomAccessFile(wav, "rw")) { f.seek(44 + 3 * 1000); f.write(0x55); f.write(0x7f); }
        ExportCheck.Result bad = ExportCheck.verify(wav, keep.master, 24, 48000);
        ok(!bad.ok() && bad.pcmDifferences > 0, "Changed WAV bytes are caught: " + bad.pcmDifferences + " samples");
        try (RandomAccessFile f = new RandomAccessFile(flac, "rw")) { f.seek(flac.length() / 2); int v = f.read(); f.seek(flac.length() / 2); f.write(v ^ 0xFF); }
        ok(!ExportCheck.verify(flac, keep.master, 24, 48000).ok(), "Damaged FLAC is caught");
        File cut = new File(dir, "cut.wav"); Wav.write(cut, keep.master, 24);
        try (RandomAccessFile f = new RandomAccessFile(cut, "rw")) { f.setLength(cut.length() / 2); }
        ok(!ExportCheck.verify(cut, keep.master, 24, 48000).ok(), "Truncated WAV is caught");
        ok(!ExportCheck.verify(new File(dir, "missing.wav"), keep.master, 24, 48000).opened, "Missing file reported as not reopened");

        // 5. Translation.
        Audio same = EngineChecks.sine(80, -12, 6, 48000, 0);
        ok("PASS".equals(Translation.check(same).monoStatus) && "PASS".equals(Translation.check(same).lowStatus), "Translation: identical channels pass");
        Audio flip = same.copy(); for (int i = 0; i < flip.frames(); i++) flip.r[i] = -flip.l[i];
        Translation.Report tf = Translation.check(flip);
        ok("FAIL".equals(tf.monoStatus) && "FAIL".equals(tf.lowStatus), "Translation: opposite polarity fails mono and low end (" + tf.describe() + ")");
        Audio lean = same.copy(); for (int i = 0; i < lean.frames(); i++) lean.r[i] *= 0.6f;
        ok("FAIL".equals(Translation.check(lean).balanceStatus), "Translation: 4.4 dB left lean fails balance");
        float[] beforeL = keep.master.l.clone(), beforeR = keep.master.r.clone();
        Translation.Report tm = Translation.check(keep.master);
        ok(Arrays.equals(beforeL, keep.master.l) && Arrays.equals(beforeR, keep.master.r), "Translation leaves both channels of the master unchanged (before/after PCM)");

        // 6. Forensics.
        Audio clipped = EngineChecks.sine(440, 3, 6, 48000, 0);
        for (int i = 0; i < clipped.frames(); i++) { clipped.l[i] = Math.max(-0.9f, Math.min(0.9f, clipped.l[i])); clipped.r[i] = clipped.l[i]; }
        Forensics.Report fr = Forensics.inspect(clipped, null);
        ok(fr.flatPeaks > 100, "Forensics: clipping found (" + fr.flatPeaks + " flat runs)");
        Audio tone = FlacChecks.class == null ? null : AudioIntegrity.song(48000, 10, 3);
        for (int i = 0; i < tone.frames(); i++) { float v = (float) (0.05 * Math.sin(2 * Math.PI * 1000 * i / 48000.0)); tone.l[i] += v; tone.r[i] += v; }
        Forensics.Report ft = Forensics.inspect(tone, wav);
        ok(ft.resonances.stream().anyMatch(x -> x.startsWith("1000") || x.startsWith("99") || x.startsWith("100")), "Forensics: 1 kHz resonance found " + ft.resonances);
        ok(!Double.isNaN(ft.ultrasonicDb), "Forensics: ultrasonic band measured at 48 kHz");
        String text = ft.describe().toLowerCase();
        ok(text.contains("cannot show who or what made") && !text.contains("ai-generated") && !text.contains("watermark detected"), "Forensics: states its limits, makes no authorship or watermark claim");

        // 7. Release report.
        java.util.List<ExportCheck.Result> ex = java.util.Arrays.asList(ExportCheck.verify(flac, keep.master, 24, 48000));
        ReleaseReport rr = ReleaseReport.build(s, keep, ex, full, tm, null);
        ok(rr.overall() == ReleaseReport.Status.FAIL && rr.text().contains("[FAIL] Exported file"), "Report: a damaged export makes the release FAIL");
        File good = new File(dir, "g_24bit.wav"); Wav.write(good, keep.master, 24);
        ReleaseReport gr = ReleaseReport.build(s, keep, Collections.singletonList(ExportCheck.verify(good, keep.master, 24, 48000)), full, tm, null);
        ok(gr.count(ReleaseReport.Status.FAIL) == 0 && gr.text().contains("[NOT TESTED] Listening") && gr.text().contains("[NOT TESTED] Forensics"), "Report: good files, listening and optional forensics NOT TESTED");
        ok(gr.text().contains("PROVENANCE") && gr.text().contains("SHA-256"), "Report: provenance with file hashes");
        System.out.println(gr.text());
        for (File f : dir.listFiles()) f.delete(); dir.delete();
        s.release();
        V091Checks.run();
        failures += V091Checks.failures;
        System.out.println(failures == 0 ? "ALL V0.9 CHECKS PASSED" : failures + " V0.9 CHECK(S) FAILED");
        if (failures > 0) System.exit(1);
    }
}
