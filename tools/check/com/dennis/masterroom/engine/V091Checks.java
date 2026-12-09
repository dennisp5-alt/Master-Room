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

    public static void main(String[] args) throws Exception {
        run();
        System.out.println(failures == 0 ? "ALL V0.9.1 CHECKS PASSED" : failures + " V0.9.1 CHECK(S) FAILED");
        if (failures > 0) System.exit(1);
    }

    /** A bowed note: vibrato (5.5 Hz, ±0.3 %), phrases that start and stop, three partials. */
    static Audio bowedNote(double f, int seconds, int rate) {
        int n = seconds * rate; float[] x = new float[n]; double ph = 0;
        for (int i = 0; i < n; i++) {
            double t = (double) i / rate, phrase = t % 4.0, env = phrase < 3.0 ? Math.min(1, phrase / 0.15) * Math.min(1, (3.0 - phrase) / 0.3) : 0;
            ph += 2 * Math.PI * f * (1 + 0.003 * Math.sin(2 * Math.PI * 5.5 * t)) / rate;
            x[i] = (float) (env * 0.12 * (Math.sin(ph) + 0.5 * Math.sin(2 * ph) + 0.3 * Math.sin(3 * ph)));
        }
        return new Audio(x, x.clone(), rate);
    }

    /** Music (a song) with a fixed electrical tone running under all of it, gaps included. */
    static Audio withSteadyTone(Audio music, double f, double db) {
        Audio a = music.copy(); double g = Math.pow(10, db / 20);
        for (int i = 0; i < a.frames(); i++) { float v = (float) (g * Math.sin(2 * Math.PI * f * i / a.rate)); a.l[i] += v; a.r[i] += v; }
        return a;
    }

    /** Music with gaps: the song with two seconds of silence every eight. */
    static Audio withGaps(Audio song) {
        Audio a = song.copy();
        for (int i = 0; i < a.frames(); i++) if ((i / a.rate) % 8 >= 6) { a.l[i] = 0; a.r[i] = 0; }
        return a;
    }

    /** A plucked string (Karplus-Strong) every half second: an acoustic instrument with bright transients. */
    static Audio plucks(int seconds, int rate) {
        int n = seconds * rate; float[] x = new float[n]; java.util.Random r = new java.util.Random(9);
        double[] notes = {196.0, 246.94, 293.66, 392.0};
        for (int s = 0, k = 0; s + rate / 2 < n; s += rate / 2, k++) {
            int p = (int) (rate / notes[k % 4]); double[] buf = new double[p];
            for (int i = 0; i < p; i++) buf[i] = r.nextDouble() * 2 - 1;
            for (int i = 0; i < rate / 2 && s + i < n; i++) { int j = i % p; double v = buf[j]; buf[j] = 0.996 * 0.5 * (v + buf[(j + 1) % p]); x[s + i] += (float) (0.3 * v); }
        }
        return new Audio(x, x.clone(), rate);
    }

    /** Cymbal strikes: bright noise with a 1.2 s exponential decay, every 3 seconds. */
    static Audio cymbals(int seconds, int rate) {
        int n = seconds * rate; float[] x = new float[n]; java.util.Random r = new java.util.Random(4); double hp = 0, last = 0;
        for (int i = 0; i < n; i++) {
            double t = (i % (3 * rate)) / (double) rate, w = r.nextGaussian();
            hp = 0.85 * (hp + w - last); last = w; // simple high-pass: cymbal energy sits high
            x[i] = (float) (0.25 * hp * Math.exp(-t / 1.2));
        }
        return new Audio(x, x.clone(), rate);
    }

    /** Level above 6 kHz in the last second of each cymbal decay (dB, relative to the overall level, so EQ gain is set aside). */
    static double hfTail(Audio a) { return band(a, 6000, (i, rate) -> (i % (3 * rate)) >= 2 * rate) - Loudness.measure(a).integrated; }
    /** Level above 6 kHz in the first 30 ms after each pluck. */
    static double hfAttack(Audio a) { return band(a, 6000, (i, rate) -> (i % (rate / 2)) < rate * 3 / 100) - Loudness.measure(a).integrated; }
    interface Pick { boolean at(int i, int rate); }
    static double band(Audio a, double hz, Pick pick) {
        float[] m = new float[a.frames()]; for (int i = 0; i < m.length; i++) m[i] = (a.l[i] + a.r[i]) * 0.5f;
        float[] h = Translation.highPass(m, a.rate, hz);
        double e = 0; long n = 0;
        for (int i = 0; i < h.length; i++) if (pick.at(i, a.rate)) { e += h[i] * (double) h[i]; n++; }
        return 10 * Math.log10(Math.max(1e-20, e / Math.max(1, n)));
    }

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

        // Restoration: musical tone versus interference, decided by behaviour, not frequency alone.
        Audio gappy = withGaps(AudioIntegrity.song(48000, 40, 3));
        Audio bowed = bowedNote(207.65, 40, 48000);
        Audio mixBowed = gappy.copy(); for (int i = 0; i < mixBowed.frames(); i++) { mixBowed.l[i] += bowed.l[i]; mixBowed.r[i] += bowed.r[i]; }
        double cBowed = Noise.confidence(207.65, Collections.singletonList(207.65), mixBowed);
        ok(cBowed < Engineer.Restoration.INTENSIVE.threshold(), String.format("Bowed 207.65 Hz note with vibrato judged musical, left alone even when intensive (%.2f; %s)", cBowed, Noise.evidence(207.65, Collections.singletonList(207.65), mixBowed)));
        Audio buzz207 = withSteadyTone(gappy, 207.0, -50);
        double cBuzz = Noise.confidence(207.0, Collections.singletonList(207.0), buzz207);
        ok(cBuzz >= Engineer.Restoration.BALANCED.threshold(), String.format("Steady 207 Hz electrical tone (5 cents from a note) still judged interference by its behaviour (%.2f; %s)", cBuzz, Noise.evidence(207.0, Collections.singletonList(207.0), buzz207)));
        Audio hum = withSteadyTone(withSteadyTone(gappy, 60, -48), 180, -56);
        double cHum = Noise.confidence(60, java.util.Arrays.asList(60.0, 180.0), hum);
        ok(cHum >= Engineer.Restoration.CONSERVATIVE.threshold(), String.format("60 Hz hum with its 180 Hz harmonic judged interference, even conservatively (%.2f)", cHum));
        Audio bass60 = bowedNote(60.0, 40, 48000);
        Audio mixBass = gappy.copy(); for (int i = 0; i < mixBass.frames(); i++) { mixBass.l[i] += bass60.l[i]; mixBass.r[i] += bass60.r[i]; }
        double cBass = Noise.confidence(60.0, Collections.singletonList(60.0), mixBass);
        ok(cBass < Engineer.Restoration.BALANCED.threshold(), String.format("A played 60 Hz bass note is not called hum just for its frequency (%.2f; %s)", cBass, Noise.evidence(60.0, Collections.singletonList(60.0), mixBass)));
        Audio whine = withSteadyTone(gappy, 15734, -60);
        ok(Noise.confidence(15734, Collections.singletonList(15734.0), whine) >= Engineer.Restoration.CONSERVATIVE.threshold(), "15.7 kHz whine judged interference");
        // Acoustic instruments and cymbal decay through balanced restoration: transients and the decay survive.
        Audio guitar = plucks(20, 48000), cym = cymbals(21, 48000);
        Audio both = new Audio(guitar.l.clone(), guitar.r.clone(), 48000);
        for (int i = 0; i < both.frames(); i++) { both.l[i] += cym.l[i]; both.r[i] += cym.r[i]; }
        Engineer.Options bal = new Engineer.Options(); bal.restoration = Engineer.Restoration.BALANCED;
        Engineer.Session sb = Engineer.prepare(both, t, -16, bal, Q);
        Audio prepared = sb.load();
        double tailIn = hfTail(both), tailOut = hfTail(prepared), attackIn = hfAttack(both), attackOut = hfAttack(prepared);
        Engineer.Session sl = Engineer.prepare(both, t, -16, Q);
        Audio legacyOut = sl.load();
        double tailLegacy = hfTail(legacyOut);
        ok(tailOut - tailIn >= -3 && tailOut >= tailLegacy - 0.5, String.format("Cymbal decay kept under balanced restoration: tail %+.1f dB against the source (legacy %+.1f)", tailOut - tailIn, tailLegacy - tailIn));
        ok(attackOut - attackIn >= -3, String.format("Plucked and struck attacks kept: %+.1f dB against the source", attackOut - attackIn));
        sb.release(); sl.release();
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
