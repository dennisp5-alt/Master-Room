package com.dennis.masterroom.engine;

import java.util.Locale;
import java.util.Random;

/**
 * v0.9.4 noise reduction and whine removal: evidence and modulation.
 *   java -Xmx4g -cp build/host com.dennis.masterroom.engine.NoiseChecks
 * For each case the residual (output - input) is split into the intended removal (power at the whine frequency,
 * +-6 Hz) and collateral (everything else the stage changed, 20 Hz - 20 kHz), which includes modulation products.
 * Comparison runs: -Dmasterroom.legacyNoise=true (v0.9.3 noise stage), -Dmasterroom.legacyRestoration=true (v0.9.2).
 */
public final class NoiseChecks {
    static int failures = 0;
    static final int RATE = 48000, SECS = 30;

    static void check(String n, boolean ok, String d) { System.out.println((ok ? "  PASS  " : "  FAIL  ") + n + "  (" + d + ")"); if (!ok) failures++; }

    public static void main(String[] a) {
        Locale.setDefault(Locale.US);
        String mode = CleanUp.LEGACY ? "v0.9.2 (legacy restoration)" : CleanUp.LEGACY_NOISE ? "v0.9.3 noise stage" : "v0.9.4";
        System.out.println("NOISE CHECKS  [" + mode + "]");
        System.out.println(String.format("  %-46s %-6s %7s %9s %9s %9s", "case", "found", "treated", "removed", "skirt", "far") + "   in gaps: cut, ripple (dB)   skirt in music only");
        System.out.println("  (removed: change at the tone, dB; skirt: change 6-150 Hz from it, far: change elsewhere, both dB re the input)");
        Audio bed = gappedSong(1);
        // genuine interference: constant whines, two levels, four frequencies
        int genuine = 0, genuineTreated = 0; double worstGenuineCollateral = -999;
        for (double f : new double[]{6000, 10000, 15625, 18000}) for (double db : new double[]{-60, -45}) {
            Result r = run(add(bed, tone(f, db, 0, true)), f);
            print(String.format("whine %.0f Hz at %.0f dBFS under gapped music", f, db), r);
            genuine++; if (r.treated) genuineTreated++;
            if (r.treated) worstGenuineCollateral = Math.max(worstGenuineCollateral, r.farDb);
        }
        // hum
        Audio hum = bed.copy();
        for (int h = 1; h <= 4; h++) hum = add(hum, tone(50 * h, -55 - 4 * h, 0, true));
        Result rh = run(hum, 50); print("mains hum 50 Hz + harmonics at -59..-71 dBFS", rh);
        // interference on a musical harmonic: note A4 with harmonics (stops in gaps), whine at its 8th harmonic
        Audio note = add(bed, playedNote(440, 8));
        Result rc = run(add(note, tone(3520, -50, 0, true)), 3520); print("whine at 3520 Hz = 8th harmonic of a played A4", rc);
        // legitimate musical tones: must not be treated
        Result m1 = run(add(bed, synthPad(10000, -30)), 10000); print("synth tone 10 kHz with vibrato, stops in gaps", m1);
        Result m2 = run(add(bed, synthPad(15000, -32)), 15000); print("synth tone 15 kHz with vibrato, stops in gaps", m2);
        Result m3 = run(add(bed, heldOrgan(1760, -26)), 1760); print("held organ note A6 (steady, follows sections)", m3);
        // A musical drone held straight through the gaps (fixed pitch, ignores the music, steady): the hardest case.
        Result d1 = run(add(bed, drone(220, -30)), 660); print("organ drone A3 held through the gaps (3rd partial)", d1);
        Result d2 = run(add(bed, drone(1318.5, -36)), 1318.5); print("high synth drone E6 held through the gaps", d2);
        Result d3 = run(add(bed, drone(2093, -36)), 6279); print("synth drone C7 held through gaps (partials 6-8 kHz)", d3);
        Result d4 = run(add(bed, tone(8000, -40, 0, true)), 8000); print("pure 8 kHz sine held through everything (*)", d4);
        System.out.println("  (*) a pure steady sine that never stops cannot be told from interference by behaviour alone");
        // the controlled 15 kHz test tone alone
        Audio pure = tone(15000, -20, 1e-5, true);
        Result p = run(pure, 15000); print("15 kHz test tone alone (no music)", p);
        Result pm = run(add(bed, tone(15000, -40, 0, false)), 15000); print("15 kHz tone in music, stops in gaps", pm);
        System.out.println(String.format("  genuine whines treated %d/%d; worst far-field change %.1f dB", genuineTreated, genuine, worstGenuineCollateral));
        // Collateral on music right next to a treated whine: a played partial (stops in the gaps) 20, 60 and 140 Hz away.
        System.out.println("  music next to a treated 6 kHz whine (-45 dBFS): level change of a played partial during the music");
        double worstNear = 0, worstInside = 0;
        for (double off : new double[]{20, 60, 140}) for (double pdb : new double[]{-50, -35}) {
            Audio in = add(add(bed, tone(6000, -45, 0, true)), tone(6000 + off, pdb, 0, false));
            Noise.Finding nf = Noise.find(in); if (!CleanUp.LEGACY_NOISE && nf.found()) Noise.restrain(nf, in);
            Audio out = in.copy(); if (nf.found()) Noise.apply(out, nf);
            double ch = sectionChange(in, out, 6000 + off);
            if (off >= 60) worstNear = Math.min(worstNear, ch); else worstInside = Math.min(worstInside, ch);
            System.out.println(String.format("    partial %+4.0f Hz at %3.0f dBFS: %+.2f dB", off, pdb, ch));
        }
        if (!CleanUp.LEGACY_NOISE) check("a played partial 60 Hz or more from a treated whine changes by under 0.5 dB", worstNear > -0.5, String.format("worst %+.2f dB; inside the notch (20 Hz) %+.2f dB, unavoidable when masked by the whine", worstNear, worstInside));
        // Gain stability while the processor is actively removing a genuine whine: long (4 s) gaps, the cut fully engaged.
        System.out.println("  active removal, 4 s gaps: cut and gain ripple in the gap body; strongest product 30-150 Hz from the whine, dB re the original whine");
        double worstRipple = 0, worstProducts = -999;
        for (double f : new double[]{6000, 15625}) for (double db : new double[]{-60, -45}) {
            Audio in = add(longGapSong(), tone(f, db, 0, true));
            Noise.Finding nf = Noise.find(in); if (!CleanUp.LEGACY_NOISE && nf.found()) Noise.restrain(nf, in);
            Audio out = in.copy(); if (nf.found()) Noise.apply(out, nf);
            double[] st = gapStability(in, out, f);
            worstRipple = Math.max(worstRipple, st[1]); worstProducts = Math.max(worstProducts, st[2]);
            System.out.println(String.format("    whine %5.0f Hz %4.0f dBFS: treated %-3s cut %5.1f dB, ripple %.2f dB p-p, products %.1f dB",
                    f, db, nf.found() && nf.most > 0.05 ? "yes" : "no", st[0], st[1], st[2]));
        }
        if (!CleanUp.LEGACY_NOISE) {
            check("gain steady while removing (ripple under 1 dB p-p in the gap body)", worstRipple < 1.0, String.format("%.2f dB", worstRipple));
            check("products of an actively removed whine at least 55 dB below the original whine", worstProducts <= -55, String.format("%.1f dB", worstProducts));
        }
        if (!CleanUp.LEGACY_NOISE) {
            check("musical tones left alone (synth 10/15 kHz, organ)", !m1.treated && !m2.treated && !m3.treated, m1.treated + "/" + m2.treated + "/" + m3.treated);
            check("musical drones held through the gaps left alone", !d1.treated && !d2.treated && !d3.treated, d1.treated + "/" + d2.treated + "/" + d3.treated);
            check("15 kHz test tone alone left alone (insufficient evidence)", !p.treated, p.found + " found");
            check("15 kHz tone that stops with the music left alone", !pm.treated, "");
            check("genuine whines at -45 dBFS treated (4/4)", genuineTreatedAt(bed, -45) == 4, "");
            check("no change further than 150 Hz from a treated whine (below -80 dB)", worstGenuineCollateral <= -80, String.format("%.1f dB", worstGenuineCollateral));
        }
        System.out.println(failures == 0 ? "NOISE CHECKS PASSED" : "NOISE CHECKS: " + failures + " FAILED");
        if (failures > 0) System.exit(1);
    }

    static int genuineTreatedAt(Audio bed, double db) {
        int n = 0;
        for (double f : new double[]{6000, 10000, 15625, 18000}) if (run(add(bed, tone(f, db, 0, true)), f).treated) n++;
        return n;
    }

    static final class Result { boolean found, treated; double removedDb, skirtDb, farDb, ripple, gapCut, musicSkirtDb; String note = ""; }

    /** The noise stage alone, as the engine runs it (find, evidence step, apply). */
    static Result run(Audio in, double f) {
        Noise.Finding nf = Noise.find(in);
        Result r = new Result();
        r.found = nf.found();
        if (!CleanUp.LEGACY_NOISE && nf.found()) Noise.restrain(nf, in);
        Audio out = in.copy();
        if (nf.found()) Noise.apply(out, nf);
        r.treated = nf.found() && nf.most > 0.05;
        r.note = nf.describe() + (nf.uncertain.isEmpty() ? "" : " | left alone: " + String.join("; ", nf.uncertain));
        double[] sp = residual(in, out, f);
        double inTone = toneOnly(in, f);
        r.removedDb = sp[0] <= 0 ? 0 : -10 * Math.log10(Math.max(1e-30, inTone) / Math.max(1e-30, inTone - Math.min(inTone * 0.999999, sp[0]) ));
        r.musicSkirtDb = musicSkirt(in, out, f);
        double[] rp = ripple(in, out, f); r.ripple = rp[0]; r.gapCut = rp[1];
        r.skirtDb = 10 * Math.log10(Math.max(1e-30, sp[1]) / Math.max(1e-30, sp[3]));
        r.farDb = 10 * Math.log10(Math.max(1e-30, sp[4]) / Math.max(1e-30, sp[3]));
        return r;
    }

    static void print(String name, Result r) {
        System.out.println(String.format("  %-46s %-6s %7s %9.1f %9s %9s", name, r.found ? "found" : "-", r.treated ? "YES" : "no",
                r.removedDb, db(r.skirtDb), db(r.farDb)) + (r.treated ? String.format("   %5.1f  %.2f   %s", r.gapCut, r.ripple, db(r.musicSkirtDb)) : ""));
        if (!r.note.isEmpty() && (r.note.contains("left alone") || r.treated)) System.out.println("        " + r.note.substring(0, Math.min(230, r.note.length())));
    }

    /**
     * Gain modulation of the tone in the steady part of each gap (from 0.3 s after it starts to 0.1 s before it ends):
     * peak-to-peak spread, in dB, of output/input tone level measured every 10 ms with a 20 ms Goertzel window.
     */
    static double[] ripple(Audio in, Audio out, double f) {
        int sec = (int) (7.5 * RATE), on = 6 * RATE, win = RATE / 50, step = RATE / 100; double worst = 0, sum = 0; int n = 0;
        for (int st = 0; st + sec <= in.frames(); st += sec) {
            double lo = 1e9, hi = -1e9;
            for (int i = st + on + (int) (0.3 * RATE); i + win < st + sec - RATE / 10; i += step) {
                double g = 10 * Math.log10(goertzel(out, i, win, f) / Math.max(1e-30, goertzel(in, i, win, f)));
                lo = Math.min(lo, g); hi = Math.max(hi, g); sum += g; n++;
            }
            if (hi > lo) worst = Math.max(worst, hi - lo);
        }
        return new double[]{worst, n == 0 ? 0 : sum / n};
    }

    static double goertzel(Audio a, int from, int n, double f) {
        double w = 2 * Math.PI * f / RATE, c = 2 * Math.cos(w), s1 = 0, s2 = 0;
        for (int i = 0; i < n; i++) { double h = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (n - 1)); double s0 = (a.l[from + i] + a.r[from + i]) * 0.5 * h + c * s1 - s2; s2 = s1; s1 = s0; }
        return s1 * s1 + s2 * s2 - c * s1 * s2;
    }

    /** Change 6-150 Hz from f during the music only (each 6 s section, 0.3 s in from either edge), dB re the input there. */
    static double musicSkirt(Audio in, Audio out, double f) {
        int sec = (int) (7.5 * RATE), n = 65536; double ch = 0, tot = 0;
        double[] re = new double[n], im = new double[n], ri = new double[n], ii = new double[n];
        for (int st = 0; st + sec <= in.frames(); st += sec) {
            for (int w0 = st + (int) (0.3 * RATE); w0 + n <= st + 6 * RATE - (int) (0.3 * RATE); w0 += n) {
                for (int i = 0; i < n; i++) { double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (n - 1));
                    re[i] = ((out.l[w0 + i] - in.l[w0 + i]) + (out.r[w0 + i] - in.r[w0 + i])) * 0.5 * w; im[i] = 0; ri[i] = (in.l[w0 + i] + in.r[w0 + i]) * 0.5 * w; ii[i] = 0; }
                QualityAudit.fft(re, im); QualityAudit.fft(ri, ii);
                for (int k = 1; k < n / 2; k++) { double d = Math.abs(k * (double) RATE / n - f); if (d < 6 || d > 150) continue; ch += re[k] * re[k] + im[k] * im[k]; tot += ri[k] * ri[k] + ii[k] * ii[k]; }
            }
        }
        return 10 * Math.log10(Math.max(1e-30, ch) / Math.max(1e-30, tot));
    }

    /** Level change of the component at f over the music sections only (0.3 s in from each edge), via 40 ms Goertzel. */
    static double sectionChange(Audio in, Audio out, double f) {
        int sec = (int) (7.5 * RATE), win = RATE / 25; double a = 0, b = 0;
        for (int st = 0; st + sec <= in.frames(); st += sec)
            for (int i = st + (int) (0.3 * RATE); i + win < st + 6 * RATE - (int) (0.3 * RATE); i += win) { a += goertzel(in, i, win, f); b += goertzel(out, i, win, f); }
        return 10 * Math.log10(Math.max(1e-30, b) / Math.max(1e-30, a));
    }

    static final double LONG_SEC = 10, LONG_ON = 6;
    /** 10 s cycles: 6 s of music, 4 s at -60 dB. */
    static Audio longGapSong() {
        Audio s = RestorationChecks.withAir(AudioIntegrity.song(RATE, SECS, 51), 1);
        int sec = (int) (LONG_SEC * RATE), on = (int) (LONG_ON * RATE);
        for (int i = 0; i < s.frames(); i++) { int ph = i % sec; float g = ph < on ? 1f : 0.001f;
            if (ph < on && ph > on - RATE / 20) g = (float) Math.max(0.001, (on - ph) / (RATE / 20.0)); s.l[i] *= g; s.r[i] *= g; }
        return s;
    }

    /** [mean cut dB, worst ripple p-p dB, rise of 30-150 Hz products relative to the whine, out vs in] in gap bodies. */
    static double[] gapStability(Audio in, Audio out, double f) {
        int sec = (int) (LONG_SEC * RATE), on = (int) (LONG_ON * RATE), win = RATE / 50, step = RATE / 100;
        double sum = 0, worst = 0; int n = 0; double rise = -999;
        for (int st = 0; st + sec <= in.frames(); st += sec) {
            int a = st + on + (int) (0.5 * RATE), b = st + sec - RATE / 5;
            double lo = 1e9, hi = -1e9;
            for (int i = a; i + win < b; i += step) { double g = 10 * Math.log10(goertzel(out, i, win, f) / Math.max(1e-30, goertzel(in, i, win, f))); lo = Math.min(lo, g); hi = Math.max(hi, g); sum += g; n++; }
            worst = Math.max(worst, hi - lo);
            int len = 65536; if (b - a < len) len = 32768; if (b - a < len) continue;
            double[] pi = bandRatio(in, a, len, f), po = bandRatio(out, a, len, f);
            // strongest bin of the output 30-150 Hz away (minus what the input already had there), re the input whine
            double extra = Math.max(1e-30, po[2] - pi[2]);
            rise = Math.max(rise, 10 * Math.log10(Math.max(extra, po[2] * 1e-3) / pi[0]));
        }
        return new double[]{n == 0 ? 0 : sum / n, worst, rise};
    }

    /** [power within +-6 Hz of f, power 30-150 Hz away, strongest bin 30-150 Hz away] over one window. */
    static double[] bandRatio(Audio x, int from, int n, double f) {
        double[] re = new double[n], im = new double[n];
        for (int i = 0; i < n; i++) { double w = 0.35875 - 0.48829 * Math.cos(2 * Math.PI * i / (n - 1)) + 0.14128 * Math.cos(4 * Math.PI * i / (n - 1)) - 0.01168 * Math.cos(6 * Math.PI * i / (n - 1)); re[i] = (x.l[from + i] + x.r[from + i]) * 0.5 * w; }
        QualityAudit.fft(re, im); double t = 0, sk = 0, peak = 0;
        for (int k = 1; k < n / 2; k++) { double d = Math.abs(k * (double) RATE / n - f), p = re[k] * re[k] + im[k] * im[k]; if (d <= 6) t += p; else if (d >= 30 && d <= 150) { sk += p; peak = Math.max(peak, p); } }
        return new double[]{Math.max(1e-30, t), Math.max(1e-30, sk), Math.max(1e-30, peak)};
    }

    static String db(double d) { return d < -200 ? "none" : String.format("%.1f", d); }

    /** [residual at f (+-6 Hz), residual 6-150 Hz from f, (unused), input power, residual further away] (20 Hz-20 kHz) */
    static double[] residual(Audio in, Audio out, double f) {
        int n = 65536; double atF = 0, rest = 0, total = 0, far = 0;
        double[] re = new double[n], im = new double[n], ri = new double[n], ii = new double[n];
        for (int st = RATE; st + n < in.frames() - RATE; st += n) {
            for (int i = 0; i < n; i++) { double w = 0.35875 - 0.48829 * Math.cos(2 * Math.PI * i / (n - 1)) + 0.14128 * Math.cos(4 * Math.PI * i / (n - 1)) - 0.01168 * Math.cos(6 * Math.PI * i / (n - 1));
                re[i] = ((out.l[st + i] - in.l[st + i]) + (out.r[st + i] - in.r[st + i])) * 0.5 * w; im[i] = 0; ri[i] = (in.l[st + i] + in.r[st + i]) * 0.5 * w; ii[i] = 0; }
            QualityAudit.fft(re, im); QualityAudit.fft(ri, ii);
            for (int k = 1; k < n / 2; k++) { double fr = k * (double) RATE / n; if (fr < 20 || fr > 20000) continue;
                double p = re[k] * re[k] + im[k] * im[k];
                double d = Math.abs(fr - f);
                if (d <= 6) atF += p; else if (d <= 150 || (f <= 200 && fr <= 260)) rest += p; else far += p; total += ri[k] * ri[k] + ii[k] * ii[k]; }
        }
        return new double[]{atF, rest, 0, total, far};
    }

    static double toneOnly(Audio in, double f) {
        int n = 65536; double t = 0; double[] re = new double[n], im = new double[n];
        for (int st = RATE; st + n < in.frames() - RATE; st += n) {
            for (int i = 0; i < n; i++) { double w = 0.35875 - 0.48829 * Math.cos(2 * Math.PI * i / (n - 1)) + 0.14128 * Math.cos(4 * Math.PI * i / (n - 1)) - 0.01168 * Math.cos(6 * Math.PI * i / (n - 1)); re[i] = (in.l[st + i] + in.r[st + i]) * 0.5 * w; im[i] = 0; }
            QualityAudit.fft(re, im);
            for (int k = 1; k < n / 2; k++) { double fr = k * (double) RATE / n; if (Math.abs(fr - f) <= 6) t += re[k] * re[k] + im[k] * im[k]; }
        }
        return t;
    }

    // ---------------- signals

    /** Music with real quiet gaps: 6 s sections, each followed by 1.5 s at -60 dB. */
    static Audio gappedSong(long seed) {
        Audio s = RestorationChecks.withAir(AudioIntegrity.song(RATE, SECS, 50 + seed), seed);
        int sec = (int) (7.5 * RATE), on = 6 * RATE;
        for (int i = 0; i < s.frames(); i++) { int ph = i % sec; float g = ph < on ? 1f : 0.001f;
            if (ph < on && ph > on - RATE / 20) g = (float) Math.max(0.001, (on - ph) / (RATE / 20.0)); s.l[i] *= g; s.r[i] *= g; }
        return s;
    }

    static boolean inSection(int i) { int ph = i % (int) (7.5 * RATE); return ph < 6 * RATE; }

    static Audio tone(double f, double dbfs, double noise, boolean everywhere) {
        Audio a = new Audio(RATE * SECS, RATE); double amp = Math.pow(10, dbfs / 20) * Math.sqrt(2); Random r = new Random(3);
        for (int i = 0; i < a.frames(); i++) { double x = (everywhere || inSection(i)) ? amp * Math.sin(2 * Math.PI * f * i / RATE) : 0; x += noise * r.nextGaussian(); a.l[i] = a.r[i] = (float) x; }
        return a;
    }

    static Audio playedNote(double f, int harmonics) {
        Audio a = new Audio(RATE * SECS, RATE);
        for (int i = 0; i < a.frames(); i++) { if (!inSection(i)) continue; double t = i / (double) RATE, x = 0;
            for (int h = 1; h <= harmonics; h++) x += Math.sin(2 * Math.PI * f * h * t * (1 + 0.002 * Math.sin(2 * Math.PI * 5 * t))) * 0.05 / h;
            a.l[i] += (float) x; a.r[i] += (float) x; }
        return a;
    }

    static Audio synthPad(double f, double dbfs) {
        Audio a = new Audio(RATE * SECS, RATE); double amp = Math.pow(10, dbfs / 20) * Math.sqrt(2);
        double ph = 0;
        for (int i = 0; i < a.frames(); i++) { double t = i / (double) RATE; ph += 2 * Math.PI * f * (1 + 0.003 * Math.sin(2 * Math.PI * 5.5 * t)) / RATE;
            double env = inSection(i) ? 1 : 0; a.l[i] = a.r[i] = (float) (amp * env * Math.sin(ph)); }
        return a;
    }

    /** A held note with a few partials that never stops (sustained through every gap), with slow tremolo-free level. */
    static Audio drone(double f, double dbfs) {
        Audio a = new Audio(RATE * SECS, RATE); double amp = Math.pow(10, dbfs / 20) * Math.sqrt(2);
        for (int i = 0; i < a.frames(); i++) { double t = i / (double) RATE;
            a.l[i] = a.r[i] = (float) (amp * (Math.sin(2 * Math.PI * f * t) + 0.5 * Math.sin(4 * Math.PI * f * t) + 0.35 * Math.sin(6 * Math.PI * f * t) + 0.2 * Math.sin(8 * Math.PI * f * t))); }
        return a;
    }

    static Audio heldOrgan(double f, double dbfs) {
        Audio a = new Audio(RATE * SECS, RATE); double amp = Math.pow(10, dbfs / 20) * Math.sqrt(2);
        for (int i = 0; i < a.frames(); i++) { double env = inSection(i) ? 1 : 0; double t = i / (double) RATE;
            a.l[i] = a.r[i] = (float) (amp * env * (Math.sin(2 * Math.PI * f * t) + 0.3 * Math.sin(4 * Math.PI * f * t))); }
        return a;
    }

    static Audio add(Audio x, Audio y) { Audio o = x.copy(); for (int i = 0; i < o.frames(); i++) { o.l[i] += y.l[i]; o.r[i] += y.r[i]; } return o; }
}
