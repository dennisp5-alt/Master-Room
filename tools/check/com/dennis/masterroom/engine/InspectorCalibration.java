package com.dennis.masterroom.engine;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * Calibration of the inspector's confidence labels against known truth.
 *
 * Synthetic corpus (always): harmonic music in several keys, with and without vibrato and formants; the same music
 * with a steady interference tone, with mains hum, and with a fixed resonance on a broadband bed (including one placed
 * on a harmonic); fixed resonances on broadband material; brickwall, gradual and full-band spectra.
 *
 * Real recordings (optional, REAL_DIR=folder of 24-bit WAVs): each recording as found (no known faults, so any
 * confirmed defect or confident anomaly there is a false alarm), and each with a known fault added: a steady tone,
 * mains hum, full-scale clipping, a brickwall low-pass.
 *
 * Requirement: "high" must be right at least 90 % of the time, "medium" at least 70 %. Inconclusive and low findings
 * are abstentions, reported but not scored. Prints "INSPECTOR CALIBRATION PASSED".
 */
public final class InspectorCalibration {
    static final int SR = 48000;
    /** label → confidence → [right, wrong] */
    static final Map<String, int[][]> tally = new LinkedHashMap<>();
    static final List<String> wrongs = new ArrayList<>(), missed = new ArrayList<>();
    static final Forensics.Confidence[] LEVELS = {Forensics.Confidence.HIGH, Forensics.Confidence.MEDIUM, Forensics.Confidence.LOW};

    static void score(String family, boolean right, Forensics.Confidence c, String note) {
        int[][] t = tally.computeIfAbsent(family, k -> new int[3][2]);
        int i = c == Forensics.Confidence.HIGH ? 0 : c == Forensics.Confidence.MEDIUM ? 1 : 2;
        t[i][right ? 0 : 1]++;
        if (!right && i < 2) wrongs.add(family + " [" + c.label + "] " + note);
    }

    /** Peaks in the 60 Hz–12 kHz range: each matched against what was put into the signal. */
    static void resonances(Forensics.Report r, double[] musicF0s, double injectedHz, String injectedKind, String name) {
        for (Forensics.Resonance x : r.resonanceFindings) {
            if (x.kind.equals(Forensics.INCONCLUSIVE)) { score("resonance: inconclusive", true, Forensics.Confidence.LOW, name); continue; }
            String truth;
            if (injectedHz > 0 && Math.abs(Math.log(x.hz / injectedHz)) < 0.02) truth = injectedKind;
            else if (musicF0s != null && harmonic(x.hz, musicF0s)) truth = Forensics.MUSICAL;
            else truth = null; // a peak of the bed or an intermodulation: no ground truth
            if (truth == null) continue;
            score(truth.equals(Forensics.MUSICAL) ? "music peaks" : "interference tone", x.kind.equals(truth), x.confidence, String.format(Locale.US, "%s %.0f Hz called '%s', truth '%s'", name, x.hz, x.kind, truth));
        }
    }
    static boolean harmonic(double hz, double[] f0s) {
        for (double f0 : f0s) { double m = hz / f0, h = Math.rint(m); if (h >= 1 && h <= 16 && Math.abs(m - h) / h < 0.012) return true; }
        return false;
    }

    public static void main(String[] args) throws Exception {
        Random rnd = new Random(2026);
        double[][] keys = {{146.83, 164.81, 196.00, 220.00, 246.94, 174.61, 130.81}, {110.00, 130.81, 146.83, 164.81, 196.00},
                {196.00, 220.00, 246.94, 261.63, 293.66}, {98.00, 123.47, 146.83, 196.00}, {261.63, 293.66, 329.63, 392.00}};
        // 1. Music alone, interference, hum, and resonances (on beds, and on a harmonic).
        for (int i = 0; i < 10; i++) {
            double[] key = keys[i % keys.length];
            double[] formants = new double[rnd.nextInt(3)]; for (int f = 0; f < formants.length; f++) formants[f] = 400 + rnd.nextDouble() * 2600;
            Audio m = Music.of(SR, 30, 100 + i, key, formants, rnd.nextBoolean());
            resonances(Forensics.inspect(m, null), key, 0, null, "music " + i);
            // Interference: a steady tone away from any harmonic.
            double tone; do tone = 400 + rnd.nextDouble() * 8000; while (harmonic(tone, key));
            Audio t = ForensicsChecks.copy(m); ForensicsChecks.addSine(t, tone, -56 + rnd.nextDouble() * 14, rnd.nextBoolean());
            resonances(Forensics.inspect(t, null), key, tone, Forensics.ANOMALY, "music+tone " + i);
            // Fixed resonance on a broadband bed under the music (sometimes right on a harmonic).
            boolean onHarmonic = i % 3 == 0;
            double res = onHarmonic ? key[0] * (3 + rnd.nextInt(4)) : 300 + rnd.nextDouble() * 5000;
            Audio b = ForensicsChecks.copy(m); Audio bed = ForensicsChecks.pinkNoise(b.frames(), SR, -36 + rnd.nextDouble() * 6, 300 + i);
            double q = 5 + rnd.nextDouble() * 10, g = 10 + rnd.nextDouble() * 6;
            float[] bl = ForensicsChecks.peak(bed.l, SR, res, q, g), brr = ForensicsChecks.peak(bed.r, SR, res, q, g);
            for (int k = 0; k < b.frames(); k++) { b.l[k] += bl[k]; b.r[k] += brr[k]; }
            Forensics.Report rb = Forensics.inspect(b, null);
            for (Forensics.Resonance x : rb.resonanceFindings) if (Math.abs(Math.log(x.hz / res)) < 0.02 && !x.kind.equals(Forensics.INCONCLUSIVE))
                score("resonance" + (onHarmonic ? " on a harmonic" : ""), x.kind.equals(Forensics.RESONANCE), x.confidence,
                        String.format(Locale.US, "bed %d: %.0f Hz called '%s'", i, x.hz, x.kind));
            // Hum.
            Audio h = ForensicsChecks.copy(m); double mains = i % 2 == 0 ? 50 : 60;
            ForensicsChecks.addSine(h, mains, -58, true); ForensicsChecks.addSine(h, 2 * mains, -62, true); ForensicsChecks.addSine(h, 3 * mains, -64, true);
            Forensics.Report rh = Forensics.inspect(h, null);
            Forensics.Item hum = ForensicsChecks.item(rh, "Electrical hum");
            score("hum", !hum.value.equals("none found"), hum.confidence == Forensics.Confidence.NONE ? Forensics.Confidence.MEDIUM : hum.confidence, "hum " + i + ": " + hum.value);
        }
        // 2. Fixed resonances on broadband material alone.
        for (int i = 0; i < 6; i++) {
            Audio a = ForensicsChecks.pinkNoise(SR * 30, SR, -20, 500 + i);
            for (int k = 0; k < a.frames(); k += SR / 4) { double gg = 0.3 + rnd.nextDouble(); for (int j = k; j < Math.min(a.frames(), k + SR / 4); j++) { a.l[j] *= gg; a.r[j] *= gg; } }
            double res = 300 + rnd.nextDouble() * 6000, q = 4 + rnd.nextDouble() * 8, g = 9 + rnd.nextDouble() * 6;
            System.arraycopy(ForensicsChecks.peak(a.l, SR, res, q, g), 0, a.l, 0, a.frames()); System.arraycopy(ForensicsChecks.peak(a.r, SR, res, q, g), 0, a.r, 0, a.frames());
            for (Forensics.Resonance x : Forensics.inspect(a, null).resonanceFindings) {
                if (x.kind.equals(Forensics.INCONCLUSIVE)) continue;
                boolean at = Math.abs(Math.log(x.hz / res)) < 0.02;
                if (at) score("resonance", x.kind.equals(Forensics.RESONANCE), x.confidence, String.format(Locale.US, "noise %d: %.0f Hz called '%s'", i, x.hz, x.kind));
                else score("resonance: false peak on noise", !x.kind.equals(Forensics.ANOMALY) && !x.kind.equals(Forensics.RESONANCE), x.confidence, String.format(Locale.US, "noise %d: spurious %.0f Hz called '%s'", i, x.hz, x.kind));
            }
        }
        // 3. Bandwidth: brickwalls (with and without a faint floor), gradual roll-offs, full band.
        for (int i = 0; i < 6; i++) {
            int low = new int[]{22050, 24000, 32000, 36000, 40000, SR}[i];
            Audio n = new Audio(low * 15, low); Random nr = new Random(700 + i);
            for (int k = 0; k < n.frames(); k++) { n.l[k] = (float) (nr.nextGaussian() * 0.05); n.r[k] = (float) (nr.nextGaussian() * 0.05); }
            Audio up = Resample.to(n, SR);
            if (i % 2 == 1) for (int k = 0; k < up.frames(); k++) { up.l[k] += (float) (nr.nextGaussian() * 2e-5); up.r[k] += (float) (nr.nextGaussian() * 2e-5); }
            Forensics.Report rc = Forensics.inspect(up, null);
            boolean full = low >= SR;
            boolean right = full ? !rc.cutoffKind.startsWith("Clearly") : rc.cutoffKind.startsWith("Clearly") && Math.abs(rc.cutoffHz - low / 2.0) < 1200;
            score("bandwidth", right, rc.cutoffConfidence, String.format(Locale.US, "wall at %.1f kHz: %s %.0f", low / 2000.0, rc.cutoffKind, rc.cutoffHz));
        }
        for (int i = 0; i < 4; i++) { // gradual: first-order low-pass on white noise
            Audio a = new Audio(SR * 15, SR); Random nr = new Random(800 + i); double fc = 2000 + 2000 * i, al = Math.exp(-2 * Math.PI * fc / SR), y = 0, z = 0;
            for (int k = 0; k < a.frames(); k++) { y = (1 - al) * nr.nextGaussian() * 0.1 + al * y; z = (1 - al) * nr.nextGaussian() * 0.1 + al * z; a.l[k] = (float) y; a.r[k] = (float) z; }
            Forensics.Report rc = Forensics.inspect(a, null);
            score("bandwidth", !rc.cutoffKind.startsWith("Clearly"), rc.cutoffConfidence, "gradual roll-off from " + fc + " Hz: " + rc.cutoffKind);
        }
        // 4. Real recordings.
        String dir = System.getenv("REAL_DIR"); int real = 0;
        if (dir != null && new File(dir).isDirectory()) {
            File[] files = new File(dir).listFiles((d, n) -> n.endsWith(".wav"));
            java.util.Arrays.sort(files);
            for (File f : files) {
                Audio a = Wav.read(f); real++;
                Forensics.Report r = Forensics.inspect(a, f);
                System.out.println("REAL " + f.getName() + ": " + r.seconds + " s; declared " + r.declaredBits + "-bit " + r.declaredFormat + " (" + r.declaredFrom + "), grid " + r.usedBits
                        + "; " + r.cutoffKind + " " + Math.round(r.cutoffHz) + " Hz [" + r.cutoffConfidence.label + "], extent " + Math.round(r.extentHz)
                        + "; noise floor " + (Double.isNaN(r.noiseFloorDb) ? "insufficient" : String.format(Locale.US, "%.1f", r.noiseFloorDb)) + "; C2PA " + r.c2paState.label);
                for (Forensics.Resonance x : r.resonanceFindings) System.out.println("     " + x.line());
                for (Forensics.Section s : r.sections) for (Forensics.Item it : s.items)
                    if (it.level != Forensics.Level.INFO) System.out.println("     ! " + it.level.label + " — " + it.label + ": " + it.value);
                // As found: no known faults. A confirmed defect, or a confident anomaly, counts as a false alarm.
                for (Forensics.Section s : r.sections) for (Forensics.Item it : s.items)
                    if (it.level == Forensics.Level.DEFECT) score("real: no false defects", false, Forensics.Confidence.HIGH, f.getName() + " " + it.label + ": " + it.value);
                for (Forensics.Resonance x : r.resonanceFindings)
                    if (x.kind.equals(Forensics.ANOMALY) && x.confidence != Forensics.Confidence.LOW) score("real: anomalies as found", false, x.confidence, f.getName() + " " + x.line());
                score("real: no false defects", true, Forensics.Confidence.HIGH, f.getName());
                // Known faults added to the real recording.
                double tone = 1000 + 3000 * Math.abs(Math.sin(real));
                Audio t = ForensicsChecks.copy(a); ForensicsChecks.addSine(t, tone, -50, true);
                Forensics.Resonance tx = ForensicsChecks.near(Forensics.inspect(t, null), tone);
                if (tx == null) missed.add(f.getName() + String.format(Locale.US, " tone %.0f Hz", tone));
                else score("real + steady tone", tx.kind.equals(Forensics.ANOMALY), tx.confidence, f.getName() + String.format(Locale.US, " tone %.0f Hz: %s", tone, tx.line()));
                Audio h = ForensicsChecks.copy(a); ForensicsChecks.addSine(h, 50, -54, true); ForensicsChecks.addSine(h, 100, -58, true);
                Forensics.Item hum = ForensicsChecks.item(Forensics.inspect(h, null), "Electrical hum");
                score("real + hum", !hum.value.equals("none found"), hum.confidence == Forensics.Confidence.NONE ? Forensics.Confidence.LOW : hum.confidence, f.getName() + " hum: " + hum.value);
                Audio c = ForensicsChecks.copy(a); for (int k = 0; k < c.frames(); k++) { c.l[k] = Math.max(-1f, Math.min(1f, c.l[k] * 4f)); c.r[k] = Math.max(-1f, Math.min(1f, c.r[k] * 4f)); }
                Forensics.Item clip = ForensicsChecks.item(Forensics.inspect(c, null), "Full-scale clipping");
                score("real + clipping", clip.level == Forensics.Level.DEFECT, clip.confidence, f.getName() + " clipping: " + clip.value);
            }
        }
        // Report.
        System.out.println("\nCALIBRATION (right / wrong at each confidence; low and inconclusive are not scored)");
        int[] all = new int[4]; boolean pass = true;
        for (Map.Entry<String, int[][]> e : tally.entrySet()) {
            int[][] t = e.getValue();
            System.out.printf(Locale.US, "  %-34s high %d/%d   medium %d/%d   low %d/%d%n", e.getKey(), t[0][0], t[0][0] + t[0][1], t[1][0], t[1][0] + t[1][1], t[2][0], t[2][0] + t[2][1]);
            all[0] += t[0][0]; all[1] += t[0][1]; all[2] += t[1][0]; all[3] += t[1][1];
        }
        double hi = all[0] + all[1] == 0 ? 1 : all[0] / (double) (all[0] + all[1]), med = all[2] + all[3] == 0 ? 1 : all[2] / (double) (all[2] + all[3]);
        System.out.printf(Locale.US, "  ALL: high %.0f%% right (%d), medium %.0f%% right (%d); real recordings: %d%n", 100 * hi, all[0] + all[1], 100 * med, all[2] + all[3], real);
        for (String w : wrongs) System.out.println("  WRONG " + w);
        for (String w : missed) System.out.println("  NOT DETECTED (no claim made) " + w);
        if (hi < 0.9) { pass = false; System.out.println("FAIL high-confidence accuracy below 90%"); }
        if (med < 0.7) { pass = false; System.out.println("FAIL medium-confidence accuracy below 70%"); }
        System.out.println(pass ? "INSPECTOR CALIBRATION PASSED" : "INSPECTOR CALIBRATION FAILED");
        if (!pass) System.exit(1);
    }

    /** Harmonic music in a given key (shared with ForensicsChecks' generator, but with a chosen note set). */
    static final class Music {
        static Audio of(int rate, double seconds, long seed, double[] notes, double[] formants, boolean vibrato) {
            int n = (int) (seconds * rate); Audio a = new Audio(n, rate); Random rnd = new Random(seed);
            int pos = 0;
            while (pos < n) {
                double f0 = notes[rnd.nextInt(notes.length)], dur = 0.35 + rnd.nextDouble() * 0.9; int len = Math.min(n - pos, (int) (dur * rate));
                double[] ph = new double[17]; double pan = 0.35 + 0.3 * rnd.nextDouble();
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
                pos += len + (rnd.nextDouble() < 0.35 ? (int) (0.4 * rate) : rate / 50);
            }
            for (int i = 0; i < n; i++) { a.l[i] += (float) (rnd.nextGaussian() * 3e-6); a.r[i] += (float) (rnd.nextGaussian() * 3e-6); }
            return a;
        }
    }
}
