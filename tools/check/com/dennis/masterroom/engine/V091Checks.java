package com.dennis.masterroom.engine;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.Collections;

/** v0.9.1 review corrections and the real-world addendum, on synthetic controls. */
final class V091Checks {
    static int failures;
    static void ok(boolean c, String what) { System.out.println((c ? "PASS " : "FAIL ") + what); if (!c) failures++; }
    static final Engineer.Progress Q = (s, p) -> {};

    static void run() throws Exception {
        Target t = Target.builtIn(Target.Style.values()[0]);
        Audio song = AudioIntegrity.song(48000, 30, 7);

        // Preserve: gain only first. A quiet, dynamic source like the reported session (about -16 LUFS, -3 dBTP).
        Audio quiet = song.gained(-16 - Loudness.measure(song).integrated);
        double tp = Oversample.truePeakDb(quiet);
        if (tp > -3.2) quiet = quiet.gained(-3.2 - tp); // keep -3 dBTP or lower, like the real session
        Engineer.Options keepSrc = new Engineer.Options(); keepSrc.keepSource = true;
        double asked = Math.round((Loudness.measure(quiet).integrated + 2.0) * 10) / 10.0; // about +2 dB needed, as in the real session
        Engineer.Session s = Engineer.prepare(quiet, t, asked, keepSrc, Q);
        Engineer.Result g = Engineer.master(s, Engineer.preserve(), asked, Q);
        boolean gainOnly = g.notes.stream().anyMatch(n -> n.startsWith("Preserve: gain only"));
        ok(gainOnly, "Preserve takes gain only when it reaches the spec: " + g.notes.get(0));
        double k = g.after.loudness.integrated - Loudness.measure(quiet).integrated;
        Audio expect = quiet.gained(k);
        double worst = 0;
        for (int i = 0; i < quiet.frames(); i++) worst = Math.max(worst, Math.abs(expect.l[i] - g.master.l[i]));
        ok(worst < 1e-5, "Gain-only Preserve is the source times one gain (largest difference " + worst + ")");
        ok(g.after.truePeakDb <= g.ceilingDb - 0.05, String.format("Gain-only true peak %.2f dBTP leaves a margin under %.1f", g.after.truePeakDb, g.ceilingDb));
        ok(g.after.loudness.lra >= Loudness.measure(quiet).lra - 0.05, "Gain-only keeps the source's loudness range");
        Engineer.Result c = Engineer.master(s, Engineer.Take.CLEAN, asked, Q);
        Engineer.Session legacy = Engineer.prepare(quiet, t, asked, Q);
        Engineer.Result c0 = Engineer.master(legacy, Engineer.Take.CLEAN, asked, Q);
        ok(Arrays.equals(c.master.l, c0.master.l) && Arrays.equals(c.master.r, c0.master.r), "Keeping the source for Preserve leaves Clean PCM-identical");
        s.release(); legacy.release();
        // A source that would need real limiting falls back to the limiter path, stopping short rather than limit hard.
        Audio peaky = song.gained(-20 - Loudness.measure(song).integrated);
        for (int i = 1000; i < peaky.frames(); i += 48000) { peaky.l[i] = 0.95f; peaky.r[i] = -0.95f; }
        Engineer.Session sp = Engineer.prepare(peaky, t, -14, keepSrc, Q);
        Engineer.Result lp = Engineer.master(sp, Engineer.preserve(), -14, Q);
        ok(lp.notes.stream().noneMatch(n -> n.startsWith("Preserve: gain only")) && lp.limiterMeanDb <= Mastered.MOST_LIMITING_DB + 0.25 && lp.compressMaxDb == 0 && lp.clipMaxDb <= 0.01,
                String.format("Peaky source: limiter only (about 1 dB average at most), %.2f dB, no compression or clipping", lp.limiterMeanDb));
        sp.release();

        // Already-mastered confidence.
        Audio dense = V09Checks.denseMaster(song);
        Audio quietMaster = dense.gained(-5); // a mastered song turned down: headroom, lower loudness
        Mastered.Finding fq = Mastered.find(Listen.to(quietMaster), quietMaster);
        ok(fq.mastered, "Quiet master with 5 dB headroom recognised: " + fq.describe());
        Audio loudDynamic = song.gained(-10.5 - Loudness.measure(song).integrated); // loud, never limited (float, peaks above full scale allowed)
        Mastered.Finding fl = Mastered.find(Listen.to(loudDynamic), loudDynamic);
        ok(!fl.mastered, "Loud but unlimited recording not called mastered: " + fl.describe());
        Engineer.Options force = new Engineer.Options(); force.forceProtect = true;
        Engineer.Session sf = Engineer.prepare(song, t, -14, force, Q);
        ok(sf.protect && !sf.mastered.mastered, "Manual override protects a song the detector would not");
        Engineer.Result pf = Engineer.master(sf, Engineer.Take.PUNCH, -14, Q);
        String pv = pf.notes.stream().filter(n -> n.startsWith("Protection")).findFirst().orElse("none");
        ok(pv.startsWith("Protection verified, measured: compressor") && Mastered.exceeded(pf).isEmpty(), "Protection holds on MEASURED gain reduction (lighter second pass if needed): " + pv
                + pf.notes.stream().filter(n -> n.startsWith("First pass")).findFirst().map(x -> " | " + x).orElse(""));
        sf.release();

        // Codec status.
        Streaming.Report quick = Streaming.check(song);
        ok(quick.unavailable.size() == 1 && quick.unavailable.get(0).startsWith("AAC"), "No AAC encoder is reported as unavailable, not failed");
        Streaming.phoneCodec = new Streaming.Codec() {
            public String name() { return "AAC"; }
            public Audio roundTrip(Audio in) { Audio h = new Audio(Arrays.copyOf(in.l, in.frames() / 2), Arrays.copyOf(in.r, in.frames() / 2), in.rate); return h; }
        };
        Streaming.Report half = Streaming.checkFull(song);
        Streaming.phoneCodec = null;
        ok("INCOMPLETE".equals(half.status()) && !half.safe() && half.failures.get(0).contains("incomplete output"), "Cut-short AAC output: INCOMPLETE and not safe: " + half.failures);
        java.util.function.LongSupplier was = Streaming.memory;
        Streaming.memory = () -> 1L << 20;
        Streaming.Report low = Streaming.checkFull(song);
        Streaming.memory = was;
        ok("NOT RUN".equals(low.status()) && low.notRunReason.contains("not enough memory") && ReleaseReport.codecStatus(low) == ReleaseReport.Status.NOT_TESTED,
                "Too little memory: full check NOT RUN with the reason, NOT TESTED in the report");

        // Translation edge cases.
        Audio silent = new Audio(new float[48000 * 5], new float[48000 * 5], 48000);
        Translation.Report ts = Translation.check(silent);
        ok("silent".equals(ts.content) && "NOT TESTED".equals(ts.monoStatus), "Silence: not assessed (not a mono pass)");
        Audio oneSide = EngineChecks.sine(200, -12, 5, 48000, 0);
        Arrays.fill(oneSide.r, 0);
        Translation.Report to = Translation.check(oneSide);
        ok("FAIL".equals(to.balanceStatus) && to.content.contains("right channel silent"), "Silent right channel: balance FAIL (" + to.describe() + ")");

        // Restoration: musical tone versus interference.
        ok(Noise.toneConfidence(207.65, Collections.singletonList(207.65)) < 0.35, "207.65 Hz (G#3/Ab3) judged musical: confidence " + Noise.toneConfidence(207.65, Collections.singletonList(207.65)));
        ok(Noise.toneConfidence(60, Collections.singletonList(60.0)) >= 0.75 && Noise.toneConfidence(150, Collections.singletonList(150.0)) >= 0.75, "60 Hz hum and its 150 Hz harmonic judged interference");
        ok(Noise.toneConfidence(15734, Collections.singletonList(15734.0)) >= 0.75, "15.7 kHz whine judged interference");
        for (Engineer.Restoration mode : Engineer.Restoration.values()) {
            Engineer.Options o = new Engineer.Options(); o.restoration = mode;
            Engineer.Session sr = Engineer.prepare(song, t, -14, o, Q);
            boolean said = mode == Engineer.Restoration.LEGACY || sr.notes.stream().anyMatch(n -> n.startsWith("Combined tonal change"));
            ok(said, "Restoration " + mode + ": prepares" + (mode == Engineer.Restoration.LEGACY ? "" : " and reports the combined tonal change"));
            sr.release();
        }
        // Onset protection: a hi-hat-like burst is left dry for its attack.
        Audio burst = new Audio(new float[48000], new float[48000], 48000);
        java.util.Random rnd = new java.util.Random(3);
        for (int i = 24000; i < 26000; i++) { float v = (float) (rnd.nextGaussian() * 0.3 * Math.exp(-(i - 24000) / 600.0)); burst.l[i] = v; burst.r[i] = v; }
        float[] keep = Restore.onsets(burst);
        ok(keep[24100] > 0.99 && keep[10000] == 0, "High-frequency attack protected, quiet passage not");

        // RIFF validation and long files.
        File dir = new File(System.getProperty("java.io.tmpdir"), "mr-v091-" + System.nanoTime()); dir.mkdirs();
        File w = new File(dir, "a.wav"); Wav.write(w, song, 24);
        File tagged = new File(dir, "tagged.wav");
        Release.Info info = new Release.Info(); info.title = "Test"; info.artist = "Master Room";
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(tagged)) { Release.copyTagged(w, o, info); }
        ok(ExportCheck.riff(tagged).isEmpty() && ExportCheck.verify(tagged, null, 24, 48000).integrityOk, "Tagged WAV (with metadata chunks) passes RIFF validation; hash covers the tags: "
                + !ExportCheck.sha256(tagged).equals(ExportCheck.sha256(w)));
        try (RandomAccessFile f = new RandomAccessFile(w, "rw")) { f.seek(29); f.write(0x7F); }
        ok(ExportCheck.riff(w).stream().anyMatch(x -> x.contains("byte rate")), "Corrupted byte rate caught: " + ExportCheck.riff(w));
        File big = new File(dir, "long.wav");
        Audio longSong = AudioIntegrity.song(44100, 480, 5); // 8 minutes
        Wav.write(big, longSong, 24);
        ExportCheck.Result lr = ExportCheck.verify(big, longSong, 24, 44100);
        ok(lr.ok(), "8-minute export reopened and verified: " + lr.describe());
        Streaming.Report lf = Streaming.checkFull(longSong);
        ok("COMPLETE".equals(lf.status()) && lf.coverage.contains("8:00"), "8-minute full-track codec check: " + lf.status() + ", " + lf.coverage);
        for (File f : dir.listFiles()) f.delete(); dir.delete();

        // Report wording and grouping.
        ReleaseReport rr = ReleaseReport.build(null, null, null, null, null, null);
        String txt = rr.text();
        ok(txt.contains("TECHNICAL FILE INTEGRITY") && txt.contains("LISTENING (subjective") && txt.contains("does not perform dedicated watermark manipulation. Watermark survival is not verified")
                && !txt.contains("no provenance or watermark is altered"), "Report: integrity, measurements and listening apart; corrected watermark statement");
        ok(rr.summary().startsWith("File integrity NOT TESTED"), "Summary line shown before success: " + rr.summary());
    }
}
