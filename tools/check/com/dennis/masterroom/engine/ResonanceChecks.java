package com.dennis.masterroom.engine;

import java.io.File;
import java.util.Locale;
import java.util.Random;

/**
 * v0.9.4 resonance control audit.
 *   java -Xmx3g -cp build/host com.dennis.masterroom.engine.ResonanceChecks [dir-of-wavs ...]
 * Compare with -Dmasterroom.legacyResonance=true (v0.9.3 resonance stage).
 * Resonance half only (top-end clean-up off), so each processor is judged alone.
 */
public final class ResonanceChecks {
    static int failures = 0;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "  PASS  " : "  FAIL  ") + n + "  (" + d + ")"); if (!ok) failures++; }

    public static void main(String[] a) throws Exception {
        Locale.setDefault(Locale.US);
        System.out.println("RESONANCE CHECKS  [" + (CleanUp.LEGACY_RESONANCE ? "v0.9.3 resonance stage" : "v0.9.4") + "]");
        int rate = 48000, secs = 30;
        System.out.println(String.format("  %-44s %7s %7s %9s %6s %12s %12s", "material", "active%", "max dB", "harm.skip%", "bands", "at peak dB", "elsewhere"));
        // legitimate harmonics
        Audio mel = melody(rate, secs, 1, false);
        Out m1 = run(mel, 0); print("melody, rich harmonic notes", m1);
        Audio mel3 = melody(rate, secs, 2, true);
        Out m2 = run(mel3, 0); print("melody, strong 3rd/5th partials (clarinet-like)", m2);
        Audio chords = melody(rate, secs, 3, false); addInto(chords, melody(rate, secs, 4, false));
        Out m3 = run(chords, 0); print("two-voice harmony", m3);
        // a fixed resonance is a tonal-balance matter (the EQ's job); this stage is meant for ringing that comes and goes
        Audio bedR = RestorationChecks.withAir(AudioIntegrity.song(rate, secs, 60), 0);
        Out fixed = run(resonate(bedR, 2500, 14, 30), 2500); print("song + fixed resonance 2.5 kHz (for reference)", fixed);
        // genuine transient ringing: a non-harmonic metallic ring that appears on some hits and decays (generator artefact,
        // snare/tom ring): measured as the share of the injected ring energy that is removed
        double[] ringHz = {1370, 3110, 5230}; Out[] rings = new Out[3]; int reduced = 0;
        for (int i = 0; i < 3; i++) {
            Audio bed = RestorationChecks.withAir(AudioIntegrity.song(rate, secs, 70 + i), i);
            Audio ring = rings(rate, secs, ringHz[i], 80 + i);
            Audio dirty = bed.copy(); for (int k = 0; k < dirty.frames(); k++) { dirty.l[k] += ring.l[k]; dirty.r[k] += ring.r[k]; }
            rings[i] = run(dirty, ringHz[i]);
            CleanUp.Outcome o = new CleanUp.Outcome(); Audio out = CleanUp.apply(dirty.copy(), o, true, false);
            double inj = 0, resid = 0; for (int k = 0; k < dirty.frames(); k++) { double e0 = ring.l[k], e1 = out.l[k] - bed.l[k]; inj += e0 * e0; resid += e1 * e1; }
            rings[i].ringRemovedDb = 10 * Math.log10(resid / inj);
            print(String.format("song + ringing bursts %.0f Hz", ringHz[i]), rings[i]);
            System.out.println(String.format("        ring energy after the stage: %.2f dB re injected", rings[i].ringRemovedDb));
            if (rings[i].ringRemovedDb <= -1.0) reduced++;
        }
        Out plain = run(RestorationChecks.withAir(AudioIntegrity.song(rate, secs, 60), 0), 0); print("same song, no resonance", plain);

        for (String d : a) {
            File dir = new File(d);
            File[] fs = dir.isDirectory() ? dir.listFiles((x, n) -> n.endsWith(".wav")) : new File[]{dir};
            java.util.Arrays.sort(fs);
            for (File f : fs) { Audio x = Wav.read(f); Out o = run(x, 0); print(f.getName().substring(0, Math.min(44, f.getName().length())), o); }
        }
        if (!CleanUp.LEGACY_RESONANCE) {
            check("resonance-control restoration is off by default (engine and stems)", !new Engineer.Options().resonanceControl && !CleanUp.RESONANCE_DEFAULT
                    || Boolean.getBoolean("masterroom.resonanceControl"), "Options.resonanceControl=" + new Engineer.Options().resonanceControl);
            check("melodies and harmony: no cut beyond 0.5 dB anywhere", m1.change < 0.5 && m2.change < 0.5 && m3.change < 0.5,
                    String.format("%.2f / %.2f / %.2f dB largest band change", m1.change, m2.change, m3.change));
            System.out.println("  NOTE  transient ringing reduced by 1 dB or more in " + reduced + " of 3 cases. Neither v0.9.3 nor v0.9.4 removes this"
                    + " synthetic ringing; the stage needs real defect examples before any claim of benefit (not a pass/fail check)");
            check("song without a resonance: no cut beyond 0.5 dB", plain.change < 0.5, String.format("%.2f dB", plain.change));
        }
        System.out.println(failures == 0 ? "RESONANCE CHECKS PASSED" : "RESONANCE CHECKS: " + failures + " FAILED");
        if (failures > 0) System.exit(1);
    }

    static final class Out { double active, max, harm, atPeak, elsewhere, change, reference, ringRemovedDb; int kept, dropped; }

    static Out run(Audio in, double f) {
        CleanUp.Outcome o = new CleanUp.Outcome();
        Audio out = CleanUp.apply(in.copy(), o, true, false);
        Out r = new Out();
        r.active = o.resonancePercent; r.max = o.resonanceMaxDb; r.harm = o.resonanceHarmonicPercent; r.kept = o.resonanceBandsKept; r.dropped = o.resonanceBandsDropped;
        double[] ch = thirdOctaveChange(in, out);
        for (int b = 0; b < ch.length; b++) r.change = Math.max(r.change, Math.abs(ch[b]));
        if (f > 0) { r.atPeak = bandChange(in, out, f); double e = 0; int c = 0; double fc = 250;
            for (int b = 0; b < ch.length; b++, fc *= Math.pow(2, 1 / 3.0)) if (Math.abs(Math.log(fc / f) / Math.log(2)) > 0.5) { e = Math.max(e, Math.abs(ch[b])); c++; }
            r.elsewhere = e; }
        return r;
    }

    static void print(String name, Out o) {
        System.out.println(String.format("  %-44s %7.1f %7.2f %9.1f %6s %12s %12s", name, o.active, o.max, o.harm,
                CleanUp.LEGACY_RESONANCE ? "-" : o.kept + "/" + (o.kept + o.dropped),
                o.atPeak != 0 ? String.format("%.2f", o.atPeak) : "-", o.atPeak != 0 ? String.format("%.2f", o.elsewhere) : String.format("(max %.2f)", o.change)));
    }

    /** Level change (dB) in 1/3-octave bands 250 Hz .. 16 kHz, whole file. */
    static double[] thirdOctaveChange(Audio x, Audio y) {
        int bands = 19; double[] px = new double[bands], py = new double[bands]; int n = 16384;
        double[] rx = new double[n], ix = new double[n], ry = new double[n], iy = new double[n];
        for (int st = 0; st + n < x.frames(); st += n) {
            for (int i = 0; i < n; i++) { double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (n - 1)); rx[i] = (x.l[st + i] + x.r[st + i]) * w; ix[i] = 0; ry[i] = (y.l[st + i] + y.r[st + i]) * w; iy[i] = 0; }
            QualityAudit.fft(rx, ix); QualityAudit.fft(ry, iy);
            for (int k = 1; k < n / 2; k++) { double f = k * (double) x.rate / n; int b = (int) Math.floor(3 * Math.log(f / 250 * Math.pow(2, 1 / 6.0)) / Math.log(2)); if (b < 0 || b >= bands) continue;
                px[b] += rx[k] * rx[k] + ix[k] * ix[k]; py[b] += ry[k] * ry[k] + iy[k] * iy[k]; }
        }
        double[] d = new double[bands]; for (int b = 0; b < bands; b++) d[b] = px[b] <= 0 ? 0 : 10 * Math.log10(Math.max(1e-30, py[b]) / px[b]);
        return d;
    }

    /** Level change (dB) within +-1/12 octave of f. */
    static double bandChange(Audio x, Audio y, double f) {
        int n = 16384; double px = 0, py = 0; double[] rx = new double[n], ix = new double[n], ry = new double[n], iy = new double[n];
        for (int st = 0; st + n < x.frames(); st += n) {
            for (int i = 0; i < n; i++) { double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (n - 1)); rx[i] = (x.l[st + i] + x.r[st + i]) * w; ix[i] = 0; ry[i] = (y.l[st + i] + y.r[st + i]) * w; iy[i] = 0; }
            QualityAudit.fft(rx, ix); QualityAudit.fft(ry, iy);
            for (int k = 1; k < n / 2; k++) { double fk = k * (double) x.rate / n; if (Math.abs(Math.log(fk / f) / Math.log(2)) > 1 / 12.0) continue; px += rx[k] * rx[k] + ix[k] * ix[k]; py += ry[k] * ry[k] + iy[k] * iy[k]; }
        }
        return 10 * Math.log10(Math.max(1e-30, py) / Math.max(1e-30, px));
    }

    /** Sustained notes (0.4-1.2 s) of a diatonic melody with natural partial roll-off, light vibrato, over soft noise. */
    static Audio melody(int rate, int secs, long seed, boolean oddStrong) {
        Audio a = new Audio(rate * secs, rate); Random r = new Random(seed);
        int[] scale = {0, 2, 4, 5, 7, 9, 11, 12, 14, 16};
        double t0 = 0.1;
        while (t0 < secs - 1.5) {
            double dur = 0.4 + 0.8 * r.nextDouble(), f0 = 220 * Math.pow(2, scale[r.nextInt(scale.length)] / 12.0) * (seed > 2 ? 0.5 : 1);
            int s0 = (int) (t0 * rate), s1 = Math.min(a.frames(), (int) ((t0 + dur) * rate));
            double ph = 0;
            for (int i = s0; i < s1; i++) {
                double t = (i - s0) / (double) rate, env = Math.min(1, t / 0.02) * Math.exp(-t * 1.2) * Math.min(1, (s1 - i) / (0.03 * rate));
                ph += 2 * Math.PI * f0 * (1 + 0.004 * Math.sin(2 * Math.PI * 5.2 * t)) / rate;
                double x = 0;
                for (int h = 1; h <= 14; h++) { if (f0 * h > rate * 0.45) break; double amp = (oddStrong ? (h % 2 == 1 ? 1.0 / h : 0.15 / h) : 1.0 / h) * (h == 3 && oddStrong ? 1.8 : 1); x += amp * Math.sin(h * ph); }
                x *= 0.12 * env; a.l[i] += (float) x; a.r[i] += (float) x;
            }
            t0 += dur * (0.85 + 0.3 * r.nextDouble());
        }
        Random nz = new Random(seed + 9); for (int i = 0; i < a.frames(); i++) { float z = (float) (nz.nextGaussian() * 0.0015); a.l[i] += z; a.r[i] += z; }
        return a;
    }

    /** Decaying non-harmonic rings (about 150 ms) at a fixed frequency, on roughly every second beat at 120 bpm. */
    static Audio rings(int rate, int secs, double f, long seed) {
        Audio a = new Audio(rate * secs, rate); Random r = new Random(seed);
        for (double t0 = 0.5; t0 < secs - 1; t0 += 0.5) {
            if (r.nextDouble() < 0.5) continue;
            int s0 = (int) (t0 * rate);
            for (int i = 0; i < (int) (0.6 * rate) && s0 + i < a.frames(); i++) { double t = i / (double) rate;
                float x = (float) (0.05 * Math.exp(-t / 0.15) * Math.min(1, t / 0.002) * Math.sin(2 * Math.PI * f * t)); a.l[s0 + i] += x; a.r[s0 + i] += x; }
        }
        return a;
    }

    static void addInto(Audio a, Audio b) { for (int i = 0; i < a.frames(); i++) { a.l[i] += b.l[i] * 0.8f; a.r[i] += b.r[i] * 0.8f; } }

    /** A fixed peaking resonance (RBJ peaking EQ) of the given gain and Q: a body, room or generator resonance. */
    static Audio resonate(Audio x, double f, double gainDb, double q) {
        Audio y = x.copy(); double A = Math.pow(10, gainDb / 40), w = 2 * Math.PI * f / x.rate, al = Math.sin(w) / (2 * q);
        double b0 = 1 + al * A, b1 = -2 * Math.cos(w), b2 = 1 - al * A, a0 = 1 + al / A, a1 = -2 * Math.cos(w), a2 = 1 - al / A;
        for (float[] ch : new float[][]{y.l, y.r}) { double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
            for (int i = 0; i < ch.length; i++) { double in = ch[i], o = (b0 * in + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2) / a0; x2 = x1; x1 = in; y2 = y1; y1 = o; ch[i] = (float) o; } }
        // keep overall level comparable
        return y;
    }
}
