package com.dennis.masterroom.engine;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

/**
 * v0.9.2 Audio Forensics Inspector checks: synthetic controls for every classification, plus the read-only guarantee.
 * Run: java -cp build/host com.dennis.masterroom.engine.ForensicsChecks   (prints "ALL FORENSICS CHECKS PASSED")
 */
public final class ForensicsChecks {
    static int failed = 0;
    static void ok(boolean c, String what) { System.out.println((c ? "PASS " : "FAIL ") + what); if (!c) failed++; }
    static final int SR = 48000;

    /** Notes with 16 harmonics (1/n), formant-like emphasis, vibrato on long notes, rests with a faint room tone. */
    static Audio music(int rate, double seconds, long seed, double[] formants, boolean vibrato) {
        int n = (int) (seconds * rate); Audio a = new Audio(n, rate); Random rnd = new Random(seed);
        double[] notes = {146.83, 146.83, 164.81, 196.00, 146.83, 220.00, 246.94, 146.83, 174.61, 130.81};
        int pos = 0, idx = 0;
        while (pos < n) {
            double f0 = notes[idx++ % notes.length], dur = 0.35 + rnd.nextDouble() * 0.9; int len = Math.min(n - pos, (int) (dur * rate));
            double ph[] = new double[17], pan = 0.35 + 0.3 * rnd.nextDouble();
            for (int i = 0; i < len; i++) {
                double t = i / (double) rate, env = Math.min(1, t / 0.02) * Math.exp(-1.2 * t) * (i > len - rate / 20 ? (len - i) / (rate / 20.0) : 1);
                double vib = vibrato && dur > 0.8 ? Math.pow(2, 25 / 1200.0 * Math.sin(2 * Math.PI * 5.5 * t)) : 1, s = 0;
                for (int h = 1; h <= 16; h++) {
                    double f = f0 * h * vib; if (f > rate / 2.2) break; ph[h] += 2 * Math.PI * f / rate;
                    double g = 1.0 / h; for (double fm : formants) g *= 1 + 3.0 * Math.exp(-Math.pow(Math.log(f0 * h / fm) / 0.06, 2));
                    s += g * Math.sin(ph[h]);
                }
                a.l[pos + i] += (float) (0.12 * env * s * (1 - pan)); a.r[pos + i] += (float) (0.12 * env * s * pan);
            }
            pos += len + (rnd.nextDouble() < 0.35 ? (int) (0.4 * rate) : rate / 50); // occasional rests
        }
        for (int i = 0; i < n; i++) { a.l[i] += (float) (rnd.nextGaussian() * 3e-6); a.r[i] += (float) (rnd.nextGaussian() * 3e-6); }
        return a;
    }
    /** RBJ peaking filter. */
    static float[] peak(float[] x, int rate, double f, double q, double db) {
        double A = Math.pow(10, db / 40), w = 2 * Math.PI * f / rate, al = Math.sin(w) / (2 * q), c = Math.cos(w);
        double b0 = 1 + al * A, b1 = -2 * c, b2 = 1 - al * A, a0 = 1 + al / A, a1 = -2 * c, a2 = 1 - al / A;
        float[] y = new float[x.length]; double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
        for (int i = 0; i < x.length; i++) { double v = (b0 * x[i] + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2) / a0; x2 = x1; x1 = x[i]; y2 = y1; y1 = v; y[i] = (float) v; }
        return y;
    }
    static Audio copy(Audio a) { return new Audio(a.l.clone(), a.r.clone(), a.rate); }
    static void addSine(Audio a, double hz, double db, boolean stereo) {
        double g = Math.pow(10, db / 20) * Math.sqrt(2);
        for (int i = 0; i < a.frames(); i++) { float v = (float) (g * Math.sin(2 * Math.PI * hz * i / a.rate)); a.l[i] += v; if (stereo) a.r[i] += v; }
    }
    static Forensics.Resonance near(Forensics.Report r, double hz) {
        Forensics.Resonance best = null;
        for (Forensics.Resonance x : r.resonanceFindings) if (Math.abs(Math.log(x.hz / hz)) < 0.03 && (best == null || Math.abs(x.hz - hz) < Math.abs(best.hz - hz))) best = x;
        return best;
    }
    static Forensics.Item item(Forensics.Report r, String label) {
        for (Forensics.Section s : r.sections) for (Forensics.Item i : s.items) if (i.label.startsWith(label)) return i;
        return null;
    }
    static Audio pinkNoise(int n, int rate, double db, long seed) {
        Random rnd = new Random(seed); Audio a = new Audio(n, rate); double b0 = 0, b1 = 0, b2 = 0, b3 = 0, b4 = 0, b5 = 0, b6 = 0;
        double[] x = new double[n]; double ms = 0;
        for (int i = 0; i < n; i++) { double w = rnd.nextGaussian();
            b0 = 0.99886 * b0 + w * 0.0555179; b1 = 0.99332 * b1 + w * 0.0750759; b2 = 0.96900 * b2 + w * 0.1538520; b3 = 0.86650 * b3 + w * 0.3104856;
            b4 = 0.55000 * b4 + w * 0.5329522; b5 = -0.7616 * b5 - w * 0.0168980; x[i] = b0 + b1 + b2 + b3 + b4 + b5 + b6 + w * 0.5362; b6 = w * 0.115926; ms += x[i] * x[i]; }
        double g = Math.pow(10, db / 20) / Math.sqrt(ms / n);
        Random r2 = new Random(seed + 1);
        for (int i = 0; i < n; i++) { a.l[i] = (float) (x[i] * g); a.r[i] = (float) (x[(i + 977) % n] * g * (0.9 + 0.2 * r2.nextDouble() * 0)); }
        return a;
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "forensics-checks"); dir.mkdirs();

        // 1. The reported case: peaks at 586, 744, 1324, 1770 and 2355 Hz are harmonics 4, 5, 9, 12 and 16 of a D3 (146.8 Hz).
        Audio song = music(SR, 40, 1, new double[]{586, 744, 1324, 1770, 2355}, true);
        Audio before = copy(song);
        long t0 = System.nanoTime();
        Forensics.Report r = Forensics.inspect(song, null);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        ok(Arrays.equals(before.l, song.l) && Arrays.equals(before.r, song.r), "Read-only: inspecting leaves the audio sample-identical");
        int musical = 0, anomalies = 0;
        for (double f : new double[]{586, 744, 1324, 1770, 2355}) { Forensics.Resonance x = near(r, f); if (x != null && x.kind.equals(Forensics.MUSICAL)) musical++; }
        for (Forensics.Resonance x : r.resonanceFindings) if (x.kind.equals(Forensics.ANOMALY)) anomalies++;
        for (Forensics.Resonance x : r.resonanceFindings) System.out.println("  " + x.line() + " :: " + String.join("; ", x.evidence));
        ok(musical >= 4, "Harmonic-rich notes with vibrato: at least 4 of the 5 reported peaks classed as likely musical harmonics (" + musical + ")");
        ok(anomalies == 0, "No musical peak is called a narrowband anomaly");
        ok(r.resonanceFindings.stream().anyMatch(x -> x.f0 > 145 && x.f0 < 149), "Harmonic relationship to ~146.8 Hz found");
        ok(item(r, "Correction").value.equals("none applied"), "No correction is applied from resonance findings");

        // 2. Deliberate narrowband interference: a steady 3150 Hz tone that continues through the rests.
        Audio inter = music(SR, 40, 2, new double[]{}, false); addSine(inter, 3150, -48, true);
        Forensics.Resonance ix = near(Forensics.inspect(inter, null), 3150);
        ok(ix != null && ix.kind.equals(Forensics.ANOMALY), "Steady 3150 Hz interference classed as a persistent narrowband anomaly (" + (ix == null ? "not found" : ix.line()) + ")");

        // 3. A fixed resonance excited by broadband music (pink-noise bursts through a +12 dB, Q 8 peak at 2.4 kHz).
        Audio res = pinkNoise(SR * 40, SR, -20, 3); Random rnd = new Random(4);
        for (int i = 0; i < res.frames(); i += SR / 4) { double g = 0.3 + rnd.nextDouble(); for (int j = i; j < Math.min(res.frames(), i + SR / 4); j++) { res.l[j] *= g; res.r[j] *= g; } }
        System.arraycopy(peak(res.l, SR, 2400, 8, 12), 0, res.l, 0, res.frames()); System.arraycopy(peak(res.r, SR, 2400, 8, 12), 0, res.r, 0, res.frames());
        Forensics.Resonance rx = near(Forensics.inspect(res, null), 2400);
        if (rx != null) System.out.println("  " + rx.line() + " :: " + String.join("; ", rx.evidence));
        ok(rx != null && !rx.kind.equals(Forensics.MUSICAL), "Fixed 2.4 kHz resonance on broadband material is not called musical (" + (rx == null ? "not found" : rx.line()) + ")");
        ok(rx != null && rx.kind.equals(Forensics.RESONANCE), "Fixed 2.4 kHz resonance classed as a possible unwanted resonance");

        // 4. A clean sine: one fixed peak, no noise floor claim.
        Audio sine = EngineChecks.sine(1000, -12, 20, SR, 0);
        Forensics.Report rs = Forensics.inspect(sine, null);
        ok(item(rs, "Estimated background noise floor").value.equals("Insufficient evidence"), "Clean sine: no noise floor is claimed (" + rs.noiseFloorReason + ")");
        ok(item(rs, "Quiet-passage RMS level") != null && rs.describe().contains("Quiet-passage RMS level") && !rs.describe().contains("Noise floor (quietest"), "The old 'noise floor' label is renamed to Quiet-passage RMS level");

        // 5. Quiet musical passages are not a noise floor; a steady pink-noise background under rests is.
        Forensics.Report quietMusic = Forensics.inspect(music(SR, 40, 5, new double[]{}, true), null);
        ok(Double.isNaN(quietMusic.noiseFloorDb), "Quiet music with a negligible background: noise floor 'Insufficient evidence' (" + quietMusic.noiseFloorReason + ")");
        Audio withBed = music(SR, 40, 6, new double[]{}, false); Audio pink = pinkNoise(withBed.frames(), SR, -70, 7);
        for (int i = 0; i < withBed.frames(); i++) { withBed.l[i] += pink.l[i]; withBed.r[i] += pink.r[i]; }
        Forensics.Report bed = Forensics.inspect(withBed, null);
        ok(!Double.isNaN(bed.noiseFloorDb) && Math.abs(bed.noiseFloorDb - -70) <= 4, "Steady pink background at −70 dBFS estimated as " + bed.noiseFloorDb + " (" + bed.noiseFloorReason + ")");

        // 6. White noise alone: broadband, no resonances, bandwidth to Nyquist.
        Audio white = new Audio(SR * 20, SR); Random wr = new Random(8);
        for (int i = 0; i < white.frames(); i++) { white.l[i] = (float) (wr.nextGaussian() * 0.05); white.r[i] = (float) (wr.nextGaussian() * 0.05); }
        Forensics.Report rw = Forensics.inspect(white, null);
        ok(rw.resonanceFindings.stream().noneMatch(x -> x.kind.equals(Forensics.ANOMALY) || x.kind.equals(Forensics.RESONANCE)), "White noise: no resonance or anomaly reported");
        ok(rw.cutoffKind.startsWith("Content extends"), "White noise: bandwidth to Nyquist (" + rw.cutoffKind + ")");
        ok(Math.abs(rw.correlation) < 0.05 && rw.bandMonoDb[2] < -2 && rw.bandMonoDb[2] > -4, "Unrelated channels: correlation ≈ 0, mono sum ≈ −3 dB");

        // 7. Electrical hum (50 Hz + harmonics) and hiss under music with rests.
        Audio hum = music(SR, 40, 9, new double[]{}, false); addSine(hum, 50, -56, true); addSine(hum, 100, -60, true); addSine(hum, 150, -62, true);
        Forensics.Report rh = Forensics.inspect(hum, null);
        ok(!item(rh, "Electrical hum").value.equals("none found"), "Hum found at mains frequencies (" + item(rh, "Electrical hum").value + ")");
        Audio hiss = music(SR, 40, 10, new double[]{}, false); Random hr = new Random(11); float prev = 0;
        for (int i = 0; i < hiss.frames(); i++) { float w = (float) (hr.nextGaussian() * 2.5e-4); float hp = w - prev; prev = w; hiss.l[i] += hp; hiss.r[i] += (float) (hr.nextGaussian() * 2.5e-4); }
        Forensics.Report rhs = Forensics.inspect(hiss, null);
        ok(item(rhs, "Hiss").value.startsWith("present"), "Hiss found (" + item(rhs, "Hiss").value + ")");

        // 8. Mono, and deliberate phase cancellation in the bass.
        Audio mono = music(SR, 20, 12, new double[]{}, false); System.arraycopy(mono.l, 0, mono.r, 0, mono.frames());
        for (int i = 0; i < mono.frames(); i++) mono.r[i] = mono.l[i];
        Forensics.Report rm = Forensics.inspect(mono, null);
        ok(rm.mono && rm.correlation > 0.999 && rm.sections.stream().filter(s -> s.title.startsWith("Stereo")).allMatch(s -> s.worst() == Forensics.Level.INFO), "Mono: reported as mono, not as a defect");
        Audio cancel = copy(mono); addSine(cancel, 60, -12, false);
        for (int i = 0; i < cancel.frames(); i++) cancel.r[i] = mono.r[i] - (float) (Math.pow(10, -12 / 20.0) * Math.sqrt(2) * Math.sin(2 * Math.PI * 60 * i / SR));
        Forensics.Report rc = Forensics.inspect(cancel, null);
        ok(rc.bandMonoDb[0] < -10 && item(rc, "By frequency").level == Forensics.Level.DEFECT, "Out-of-phase bass: low band cancels in mono and is flagged (" + String.format("%.1f dB", rc.bandMonoDb[0]) + ")");
        Audio narrow = copy(mono); for (int i = 0; i < narrow.frames(); i++) narrow.r[i] = 0.97f * narrow.l[i];
        Forensics.Report rn = Forensics.inspect(narrow, null);
        ok(rn.msRatioDb < -25 && item(rn, "Mid/side energy").level == Forensics.Level.INFO, "Narrow stereo image is information, not a defect");

        // 9. Clipped versus unclipped.
        Audio clip = EngineChecks.sine(220, 6, 10, SR, 0); for (int i = 0; i < clip.frames(); i++) { clip.l[i] = Math.max(-1f, Math.min(1f, clip.l[i])); clip.r[i] = clip.l[i]; }
        ok(item(Forensics.inspect(clip, null), "Full-scale clipping").level == Forensics.Level.DEFECT, "Hard-clipped audio: confirmed defect");
        ok(item(Forensics.inspect(EngineChecks.sine(220, -3, 10, SR, 0), null), "Full-scale clipping").level == Forensics.Level.INFO, "Unclipped sine: no clipping");

        // 10. 16-bit and 24-bit WAV, dither, and 16-bit audio padded into a 24-bit container.
        Audio src = music(SR, 20, 13, new double[]{}, false);
        File w16 = new File(dir, "s16.wav"), w24 = new File(dir, "s24.wav"), pad = new File(dir, "pad24.wav");
        Wav.write(w16, src, 16); Wav.write(w24, src, 24);
        Audio a16 = Wav.read(w16), a24 = Wav.read(w24);
        SourceInfo i16 = new SourceInfo(); i16.bits = 16; SourceInfo i24 = new SourceInfo(); i24.bits = 24;
        Forensics.Report r16 = Forensics.inspect(a16, w16, i16), r24 = Forensics.inspect(a24, w24, i24);
        ok(r16.usedBits == 16 && r16.declaredBits == 16, "16-bit WAV (dithered by the writer): declared 16, observed 16-bit grid");
        ok(r24.usedBits == 24 && r24.declaredBits == 24, "24-bit WAV: declared 24, observed 24-bit grid");
        Wav.write(pad, a16, 24); Forensics.Report rp = Forensics.inspect(Wav.read(pad), pad, i24);
        ok(rp.usedBits == 16 && item(rp, "Observed sample quantisation").level == Forensics.Level.CAUTION, "16-bit audio in a 24-bit container: the empty bits are reported");
        ok(item(r24, "Estimated effective resolution").meaning.contains("does not by itself mean 24-bit"), "States that a 24-bit container is not proof of 24-bit detail");

        // 11. Upsampled audio (44.1 kHz → 96 kHz): a clear cutoff near 22 kHz; ultrasonic band reported for 96 kHz.
        Audio cd = new Audio(44100 * 20, 44100); Random cr = new Random(14);
        for (int i = 0; i < cd.frames(); i++) { cd.l[i] = (float) (cr.nextGaussian() * 0.05); cd.r[i] = (float) (cr.nextGaussian() * 0.05); }
        Audio up = Resample.to(cd, 96000);
        Forensics.Report ru = Forensics.inspect(up, null);
        ok(ru.cutoffKind.startsWith("Clearly") && Math.abs(ru.cutoffHz - 22050) < 1500, "Upsampled 44.1 → 96 kHz: clear cutoff near 22 kHz (" + ru.cutoffKind + " " + ru.cutoffHz + ")");
        ok(item(ru, "Musical bandwidth").meaning.contains("does not prove"), "Cutoff wording makes no claim of lossy encoding, AI generation or upsampling");
        ok(ru.ultrasonicBandwidthHz == 28000, "96 kHz: 28 kHz of ultrasonic bandwidth available");
        Forensics.Report r441 = Forensics.inspect(cd, null);
        ok(r441.ultrasonicKind.contains("bandwidth-limited"), "44.1 kHz: ultrasonic measurement marked bandwidth-limited (" + r441.ultrasonicKind + ")");
        Audio low = new Audio(32000 * 10, 32000); for (int i = 0; i < low.frames(); i++) { low.l[i] = (float) (cr.nextGaussian() * 0.05); low.r[i] = low.l[i]; }
        ok(Forensics.inspect(low, null).ultrasonicKind.startsWith("Unavailable"), "32 kHz: ultrasonic measurement unavailable");
        Audio rs441 = Resample.to(src, 44100);
        ok(Forensics.inspect(rs441, null).rate == 44100, "Resampled 48 → 44.1 kHz inspected at its native rate");
        Audio ultra = pinkNoise(96000 * 10, 96000, -20, 15); addSine(ultra, 30000, -50, true);
        Forensics.Report rul = Forensics.inspect(ultra, null);
        ok(rul.ultrasonicKind.startsWith("Persistent") && item(rul, "Ultrasonic").level == Forensics.Level.INFO && item(rul, "Ultrasonic").meaning.contains("not evidence of watermarking"),
                "Steady ultrasonic tone: persistent, information only, not called a watermark");

        // 12. FLAC: declared tags (including Suno-style) read; audio inspected.
        Release.Info info = new Release.Info(); info.title = "Test"; info.artist = "Suno test";
        File flac = new File(dir, "s.flac"); Flac.encode(w24, flac, info);
        Flac.Decoded dinfo = new Flac.Decoded(); Audio fa; try (InputStream in = new FileInputStream(flac)) { fa = Flac.read(in, Long.MAX_VALUE, dinfo); }
        Forensics.Report rf = Forensics.inspect(fa, flac);
        ok(!rf.metadata.isEmpty() && rf.suno && item(rf, "Declared metadata").label.contains("not verified"), "FLAC: declared tags read and labelled as declared, Suno metadata noted");
        ok(rf.c2paState == Forensics.C2pa.NONE && item(rf, "Cryptographic provenance").value.startsWith("No manifest detected"), "FLAC without credentials: no manifest detected (" + rf.c2paDetail + ")");
        File fake = new File(dir, "c2pa.wav"); byte[] wb = java.nio.file.Files.readAllBytes(w16.toPath());
        byte[] chunk = "C2PA\u0008\u0000\u0000\u0000jumbc2pa".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        byte[] out = new byte[wb.length + chunk.length]; System.arraycopy(wb, 0, out, 0, 36); System.arraycopy(chunk, 0, out, 36, chunk.length); System.arraycopy(wb, 36, out, 36 + chunk.length, wb.length - 36);
        java.nio.file.Files.write(fake.toPath(), out);
        Forensics.Report rcp = new Forensics.Report(); Forensics.readTags(fake, rcp);
        ok(rcp.c2paState == Forensics.C2pa.DETECTED, "A C2PA chunk is detected and reported as not verified (" + rcp.c2paDetail + ")");

        // 13. Comparison, wording and limits.
        Map<String, Forensics.Report> cmp = new LinkedHashMap<>(); cmp.put("Source", r); cmp.put("Clean", rs); cmp.put("Preserve", rw);
        Forensics.Section cs = Forensics.compare(cmp);
        ok(cs.items.size() >= 8 && cs.items.get(0).value.split("\\|").length == 3, "Source vs Clean vs Preserve comparison has a column per version");
        String text = r.describe().toLowerCase();
        ok(text.contains("cannot show who or what made") && !text.contains("ai-generated") && !text.contains("watermark detected") && !text.contains("watermark present"), "States its limits; no authorship or watermark claim");
        ok(r.sections.size() == 7 && r.sections.get(0).title.equals("Signal integrity") && r.sections.get(6).title.equals("Metadata and provenance"), "Seven sections in the requested order");

        // 14. Bounded work on a full-length song.
        Audio full = music(SR, 240, 16, new double[]{586, 1770}, true);
        t0 = System.nanoTime(); Forensics.inspect(full, null); long fullMs = (System.nanoTime() - t0) / 1_000_000;
        System.out.println("  40 s song: " + ms + " ms; 4 min song: " + fullMs + " ms (host)");
        ok(fullMs < 20000, "4-minute song inspected in bounded time on the host");

        // 15. Refinements (v0.9.2 review).
        // 15a. Musical bandwidth vs detectable extent: a 16 kHz wall stays a cutoff under a faint broadband floor.
        Audio n32 = new Audio(32000 * 20, 32000); Random br = new Random(21);
        for (int i = 0; i < n32.frames(); i++) { n32.l[i] = (float) (br.nextGaussian() * 0.05); n32.r[i] = (float) (br.nextGaussian() * 0.05); }
        Audio walled = Resample.to(n32, SR);
        for (int i = 0; i < walled.frames(); i++) { walled.l[i] += (float) (br.nextGaussian() * 1e-5); walled.r[i] += (float) (br.nextGaussian() * 1e-5); }
        Forensics.Report rwl = Forensics.inspect(walled, null);
        ok(rwl.cutoffKind.startsWith("Clearly") && Math.abs(rwl.cutoffHz - 16000) < 800 && rwl.extentHz > 22000,
                "16 kHz wall under a −100 dBFS floor: musical bandwidth " + rwl.cutoffHz + " Hz (" + rwl.cutoffKind + "), detectable extent " + rwl.extentHz + " Hz");
        Audio u96 = Resample.to(cd, 96000); addSine(u96, 30000, -110, true);
        Forensics.Report ru96 = Forensics.inspect(u96, null);
        ok(ru96.cutoffKind.startsWith("Clearly") && Math.abs(ru96.cutoffHz - 22050) < 1500, "A very low ultrasonic tone does not cancel the 22 kHz cutoff (" + ru96.cutoffKind + " " + ru96.cutoffHz + ")");
        // 15b. Declared bit depth from the original header, without the decoder's help.
        Forensics.Report hdr24 = Forensics.inspect(a24, w24), hdr16 = Forensics.inspect(a16, w16), hdrF = Forensics.inspect(fa, flac);
        ok(hdr24.declaredBits == 24 && hdr24.declaredFrom.equals("WAV header") && hdr24.declaredRate == SR, "WAV header: 24-bit, 48 kHz declared");
        ok(hdr16.declaredBits == 16 && hdrF.declaredBits == 24 && hdrF.declaredFrom.equals("FLAC STREAMINFO"), "WAV 16-bit and FLAC STREAMINFO 24-bit declared");
        // 15c. A persistent resonance sitting on a harmonic is not cleared as music with confidence.
        Audio co = music(SR, 40, 22, new double[]{}, false); Audio bedC = pinkNoise(co.frames(), SR, -34, 23);
        System.arraycopy(peak(bedC.l, SR, 587.3, 10, 16), 0, bedC.l, 0, co.frames()); System.arraycopy(peak(bedC.r, SR, 587.3, 10, 16), 0, bedC.r, 0, co.frames());
        for (int i = 0; i < co.frames(); i++) { co.l[i] += bedC.l[i]; co.r[i] += bedC.r[i]; }
        Forensics.Resonance cx = near(Forensics.inspect(co, null), 587.3);
        if (cx != null) System.out.println("  " + cx.line() + " :: " + String.join("; ", cx.evidence));
        ok(cx != null && !(cx.kind.equals(Forensics.MUSICAL) && cx.confidence != Forensics.Confidence.LOW), "Resonance on a harmonic (587 Hz = 4 × D3): not a confident 'musical harmonic'");
        // 15d. Full-scale clipping versus flattened peaks below full scale.
        Audio hist = EngineChecks.sine(220, 6, 10, SR, 0);
        for (int i = 0; i < hist.frames(); i++) { float v = Math.max(-1f, Math.min(1f, hist.l[i])) * 0.7f; hist.l[i] = v; hist.r[i] = v; }
        Forensics.Report rhc = Forensics.inspect(hist, null);
        ok(item(rhc, "Full-scale clipping").level == Forensics.Level.INFO && item(rhc, "Flattened peaks below full scale") != null
                && item(rhc, "Flattened peaks below full scale").level == Forensics.Level.CAUTION, "Clipped then turned down: flattened peaks below full scale (caution), not full-scale clipping");
        // 15e. C2PA: none detected, unsupported inspection, detected but unverified.
        Forensics.Report c1 = new Forensics.Report(); Forensics.readTags(w24, c1);
        ok(c1.c2paState == Forensics.C2pa.NONE, "WAV without credentials: no manifest detected");
        Forensics.Report c2 = new Forensics.Report(); Forensics.readTags(new Forensics.Container(new byte[]{0, 0, 0, 0x20, 'f', 't', 'y', 'p', 'M', '4', 'A', ' '}, null, 12, "x.m4a"), c2);
        ok(c2.c2paState == Forensics.C2pa.UNSUPPORTED, "M4A: inspection not supported (" + c2.c2paDetail + ")");
        byte[] w24b = java.nio.file.Files.readAllBytes(w24.toPath());
        long fakeLen = 64L << 20; byte[] gapHead = Arrays.copyOf(w24b, 4096);
        long data = 36 + 8; gapHead[40] = 0; // data chunk size enlarged below so the next chunk header falls in the uninspected middle
        int ds = (int) (fakeLen - 44 - 8 * 1024 * 1024); gapHead[40] = (byte) ds; gapHead[41] = (byte) (ds >> 8); gapHead[42] = (byte) (ds >> 16); gapHead[43] = (byte) (ds >> 24);
        Forensics.Report c3 = new Forensics.Report(); Forensics.readTags(new Forensics.Container(gapHead, new byte[1024], fakeLen, "big.wav"), c3);
        ok(c3.c2paState == Forensics.C2pa.UNSUPPORTED, "WAV whose later chunks lie outside the inspected bytes: inspection incomplete, not 'none' (" + c3.c2paDetail + ")");
        byte[] id3 = new byte[200]; System.arraycopy("ID3".getBytes(), 0, id3, 0, 3); id3[3] = 3; id3[9] = 100;
        byte[] geob = ("GEOB\u0000\u0000\u0000\u0040\u0000\u0000\u0000application/x-c2pa-manifest-store\u0000").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        System.arraycopy(geob, 0, id3, 10, geob.length);
        Forensics.Report c4 = new Forensics.Report(); Forensics.readTags(new Forensics.Container(id3, null, id3.length, "x.mp3"), c4);
        ok(c4.c2paState == Forensics.C2pa.DETECTED, "MP3 with a C2PA GEOB frame: manifest detected, not verified");
        // 15f. The disclaimer appears once.
        String all = r.describe(); int once = all.indexOf(Forensics.LIMITS);
        ok(once >= 0 && all.indexOf(Forensics.LIMITS, once + 1) < 0 && r.sections.stream().flatMap(x -> x.items.stream()).noneMatch(i -> i.value.equals(Forensics.LIMITS)), "The limits disclaimer appears once");
        // 15g. Read-only: rendered masters are identical whether or not the inspector ran, before and after.
        Engineer.Progress quiet = (st, pr) -> {};
        Audio songA = AudioIntegrity.song(SR, 12, 5L);
        String m1 = AudioIntegrity.hash(Engineer.master(Engineer.prepare(new Audio[]{songA.copy()}, Target.builtIn(Target.Style.COUNTRY, false), -14, new Engineer.Options(), quiet), Engineer.Take.CLEAN, -14, quiet).master);
        String src0 = AudioIntegrity.hash(songA);
        Forensics.inspect(songA, w24);
        Engineer.Result again = Engineer.master(Engineer.prepare(new Audio[]{songA.copy()}, Target.builtIn(Target.Style.COUNTRY, false), -14, new Engineer.Options(), quiet), Engineer.Take.CLEAN, -14, quiet);
        String m2 = AudioIntegrity.hash(again.master);
        Forensics.inspect(again.master, null);
        ok(src0.equals(AudioIntegrity.hash(songA)) && m1.equals(m2) && m2.equals(AudioIntegrity.hash(again.master)), "Rendered Clean master identical with and without the inspector; inspected arrays unchanged");

        System.out.println(failed == 0 ? "ALL FORENSICS CHECKS PASSED" : failed + " FORENSICS CHECK(S) FAILED");
        System.out.flush();
        System.exit(failed > 0 ? 1 : 0);   // end the JVM even if a worker thread lingers (a CI run once stalled here after passing)
    }
}
