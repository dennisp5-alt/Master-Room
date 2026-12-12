package com.dennis.masterroom.engine;

import java.io.File;
import java.util.Locale;
import java.util.Random;

/**
 * v0.9.3 restoration restraint: measurements and checks for the top-end clean-up (swirl) and click repair.
 *   java -Xmx4g -cp build/host com.dennis.masterroom.engine.RestorationChecks [REAL_DIR]
 * Top-end clean-up:
 *   - evidence score on natural material vs material with injected swirl (isolated top-end specks);
 *   - how much injected swirl is removed (residual artefact energy) and how much clean material is changed;
 *   - modulation products around a steady 15 kHz tone through the clean-up alone.
 * Click repair (section 2): false repairs on clean plucked and struck material, and real repair success on
 * synthetic clicks, scored separately.
 * Run with -Dmasterroom.legacyRestoration=true for the v0.9.2 baseline figures.
 */
public final class RestorationChecks {
    static int failures = 0;

    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail.isEmpty() ? "" : "  (" + detail + ")"));
        if (!ok) failures++;
    }

    public static void main(String[] a) throws Exception {
        Locale.setDefault(Locale.US);
        System.out.println("RESTORATION CHECKS  " + (CleanUp.LEGACY ? "[LEGACY v0.9.2 behaviour]" : "[v0.9.3+]"));
        swirl(a.length > 0 ? new File(a[0]) : null);
        clicks(a.length > 0 ? new File(a[0]) : null);
        System.out.println(failures == 0 ? "RESTORATION CHECKS PASSED" : "RESTORATION CHECKS: " + failures + " FAILED");
        if (failures > 0 && !CleanUp.LEGACY) System.exit(1);
    }

    // ------------------------------------------------------------------ top-end clean-up

    static final class SwirlResult { double evidence, confidence, maxDb, percent, removedDb, changedDb; }

    /** Runs the clean-up (swirl half only) and scores it against the clean original. */
    static SwirlResult runSwirl(Audio clean, Audio input) {
        CleanUp.Outcome o = new CleanUp.Outcome();
        Audio out = CleanUp.apply(input.copy(), o, false);
        SwirlResult r = new SwirlResult();
        r.evidence = o.swirlEvidence; r.confidence = o.swirlConfidence; r.maxDb = o.swirlMaxDb; r.percent = o.swirlPercent;
        double injected = hfEnergy(diff(input, clean), clean.rate), residual = hfEnergy(diff(out, clean), clean.rate), orig = hfEnergy(clean, clean.rate);
        if (input == clean) r.changedDb = 10 * Math.log10(Math.max(1e-30, residual) / Math.max(1e-30, orig));
        else r.removedDb = 10 * Math.log10(Math.max(1e-30, residual) / Math.max(1e-30, injected));
        return r;
    }

    static Audio diff(Audio x, Audio y) {
        Audio d = new Audio(x.frames(), x.rate);
        for (int i = 0; i < x.frames(); i++) { d.l[i] = x.l[i] - y.l[i]; d.r[i] = x.r[i] - y.r[i]; }
        return d;
    }

    /** Energy in 7-16 kHz (FFT in 1 s blocks). */
    static double hfEnergy(Audio a, int rate) {
        int n = 1; while (n < rate) n <<= 1;
        double e = 0;
        double[] re = new double[n], im = new double[n];
        for (int st = 0; st + n <= a.frames(); st += n) {
            for (int ch = 0; ch < 2; ch++) {
                float[] x = ch == 0 ? a.l : a.r;
                for (int k = 0; k < n; k++) { re[k] = x[st + k]; im[k] = 0; }
                QualityAudit.fft(re, im);
                for (int k = 1; k < n / 2; k++) { double f = k * (double) rate / n; if (f >= 7000 && f <= 16000) e += re[k] * re[k] + im[k] * im[k]; }
            }
        }
        return e;
    }

    /** Injects 'birdies': short (8-20 ms) Hann-windowed narrowband bursts at random 7-16 kHz frequencies, each
     *  10-16 dB above the local top-end level per bin. rate = bursts per second. */
    static Audio injectBirdies(Audio src, double perSecond, long seed) {
        Audio out = src.copy(); Random rnd = new Random(seed); int rate = src.rate;
        double binHz = rate / 2048.0;
        int count = (int) (perSecond * src.seconds());
        for (int b = 0; b < count; b++) {
            int len = (int) (rate * (0.008 + 0.012 * rnd.nextDouble())), st = rnd.nextInt(Math.max(1, src.frames() - len));
            double f = 7000 + 9000 * rnd.nextDouble();
            // local top-end level per bin: RMS of the source's high-passed signal around the burst, spread over the band
            double e = 0; for (int i = st; i < st + len; i++) { double d = src.l[i] - (i > 0 ? src.l[i - 1] : 0); e += d * d; }
            double perBin = Math.sqrt(e / len / Math.max(1, 9000 / binHz));
            double amp = perBin * Math.pow(10, (10 + 6 * rnd.nextDouble()) / 20) * 2;
            double pan = rnd.nextDouble();
            for (int i = 0; i < len; i++) {
                double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (len - 1)), x = amp * w * Math.sin(2 * Math.PI * f * i / rate);
                out.l[st + i] += (float) (x * (1 - pan)); out.r[st + i] += (float) (x * pan);
            }
        }
        return out;
    }

    /** Injects isolated top-end specks: random 2-bin cells raised by 10-14 dB for one STFT frame. */
    static Audio injectSwirl(Audio src, double density, long seed) {
        int rate = src.rate, size = rate > 60000 ? 4096 : 2048, hop = size / 4, n = src.frames();
        double hz = (double) rate / size;
        int first = (int) Math.ceil(7000 / hz), last = (int) Math.floor(Math.min(16000, rate * 0.45) / hz);
        double[] w = new double[size];
        for (int i = 0; i < size; i++) w[i] = Math.sin(Math.PI * (i + 0.5) / size);
        Fft fft = new Fft(size);
        Random rnd = new Random(seed);
        Audio out = new Audio(n, rate);
        double[] re = new double[size], im = new double[size];
        for (int st = -size; st < n; st += hop) {
            for (int i = 0; i < size; i++) { int p = st + i; boolean in = p >= 0 && p < n; re[i] = in ? src.l[p] * w[i] : 0; im[i] = in ? src.r[p] * w[i] : 0; }
            fft.forward(re, im);
            for (int k = first; k < last; k += 2) {
                if (rnd.nextDouble() >= density) continue;
                double g = Math.pow(10, (10 + 4 * rnd.nextDouble()) / 20);
                for (int j = k; j <= k + 1; j++) { int m = size - j; re[j] *= g; im[j] *= g; re[m] *= g; im[m] *= g; }
            }
            fft.inverse(re, im);
            for (int i = 0; i < size; i++) { int p = st + i; if (p >= 0 && p < n) { out.l[p] += (float) (re[i] * w[i] * 0.5); out.r[p] += (float) (im[i] * w[i] * 0.5); } }
        }
        return out;
    }

    static Audio withAir(Audio a, long seed) {
        // a little broadband top end (cymbal-like), so the synthetic songs have content to judge in 7-16 kHz
        Random r = new Random(seed); double h = 0, prev = 0;
        for (int i = 0; i < a.frames(); i++) {
            double x = r.nextGaussian() * 0.01; double y = x - prev; prev = x; h = y;
            double env = 0.5 + 0.5 * Math.sin(2 * Math.PI * 2 * i / (double) a.rate);
            a.l[i] += (float) (h * env); a.r[i] += (float) (h * env * 0.9);
        }
        return a;
    }

    static void swirl(File realDir) throws Exception {
        System.out.println("\n[1] Top-end clean-up (swirl): evidence, confidence, activity, swirl removed, clean material changed");
        System.out.println(String.format("  %-34s %8s %6s %6s %7s %10s %10s", "material", "evidence", "conf", "maxdB", "active%", "removed dB", "changed dB"));
        double maxNatural = 0, minSwirl = 1;
        java.util.List<Object[]> items = new java.util.ArrayList<>();
        for (int s = 0; s < 3; s++) items.add(new Object[]{"synthetic song " + s, withAir(AudioIntegrity.song(48000, 20, 31 + s), 7 + s)});
        if (realDir != null && realDir.isDirectory()) {
            File[] fs = realDir.listFiles((d, n) -> n.endsWith(".wav"));
            java.util.Arrays.sort(fs);
            for (File f : fs) { Audio x = Wav.read(f); items.add(new Object[]{f.getName().substring(0, Math.min(30, f.getName().length())), x.seconds() > 40 ? slice(x, 40) : x}); }
        }
        for (Object[] it : items) {
            Audio clean = (Audio) it[1];
            SwirlResult nat = runSwirl(clean, clean);
            maxNatural = Math.max(maxNatural, nat.evidence);
            System.out.println(String.format("  %-34s %8.4f %6.2f %6.2f %7.1f %10s %10.1f", it[0], nat.evidence, nat.confidence, nat.maxDb, nat.percent, "-", nat.changedDb));
            if (((String) it[0]).startsWith("synthetic") || ((String) it[0]).startsWith("Karissa")) for (double d : new double[]{10, 30, 60}) {
                Audio sw = injectBirdies(clean, d, 99);
                SwirlResult r = runSwirl(clean, sw);
                minSwirl = Math.min(minSwirl, r.evidence);
                System.out.println(String.format("  %-34s %8.4f %6.2f %6.2f %7.1f %10.1f %10s", "  + birdies per second " + (int) d, r.evidence, r.confidence, r.maxDb, r.percent, r.removedDb, "-"));
            }
        }
        System.out.println(String.format("  natural evidence max %.4f, injected-swirl evidence min %.4f (gate %.3f .. %.3f)", maxNatural, minSwirl, CleanUp.EVIDENCE_NATURAL, CleanUp.EVIDENCE_CLEAR));

        // steady 15 kHz tone through the clean-up alone
        Audio tone = QualityAudit.tone("alias15k", 48000, 12);
        CleanUp.Outcome o = new CleanUp.Outcome();
        Audio t2 = CleanUp.apply(tone.copy(), o, false);
        String src = QualityAudit.distortion("alias15k", tone), got = QualityAudit.distortion("alias15k", t2);
        System.out.println("  15 kHz tone, source:     " + src);
        System.out.println("  15 kHz tone, clean-up:   " + got + String.format("  (max cut %.2f dB, active %.1f%%)", o.swirlMaxDb, o.swirlPercent));
        if (!CleanUp.LEGACY) {
            double total = Double.parseDouble(got.replaceAll(".*below 20 kHz\\s+(-?[0-9.]+) dB total.*", "$1"));
            check("15 kHz tone: no modulation products above -80 dB", total < -80, String.format("%.1f dB", total));
            check("natural recordings get no swirl processing (below the gate)", maxNatural < CleanUp.EVIDENCE_NATURAL, String.format("max %.4f", maxNatural));
            System.out.println("  NOTE  injected birdies are not separated from natural material by this statistic; real generated-music examples are needed to calibrate (not a pass/fail check)");
        }
    }

    static Audio slice(Audio x, double secs) {
        int n = (int) (secs * x.rate), st = Math.max(0, x.frames() / 2 - n / 2);
        Audio o = new Audio(n, x.rate);
        System.arraycopy(x.l, st, o.l, 0, n); System.arraycopy(x.r, st, o.r, 0, n);
        return o;
    }

    // ------------------------------------------------------------------ click repair

    static void clicks(File realDir) throws Exception {
        System.out.println("\n[2] Click repair: false repairs on clean transients; genuine repairs on injected clicks");
        int falseTotal = 0;
        String[] kinds = {"nylon plucks 1 ms", "steel plucks 0.2 ms", "rimshots/sticks", "castanets 0.1 ms", "piano-like hammers", "vocal consonants"};
        for (int k = 0; k < kinds.length; k++) {
            Audio p = k < 4 ? QualityAblation.plucks(44100, 30, k) : k == 4 ? hammers(44100, 30) : consonants(44100, 30);
            Repair.Outcome out = Repair.apply(p.copy(), true);
            falseTotal += out.clicks;
            System.out.println(String.format("  %-24s false repairs %3d", kinds[k], out.clicks));
        }
        int injected = 0, found = 0, falseOnBed = 0; double residualDb = 0; int nres = 0;
        for (int k = 0; k < 3; k++) {
            Audio bed = k < 2 ? QualityAblation.plucks(44100, 30, k) : AudioIntegrity.song(44100, 30, 77);
            Audio dirty = bed.copy();
            int[] pos = injectClicks(dirty, 10, 500 + k);   // 20 a minute: under the engine's 30-a-minute music guard
            injected += pos.length;
            Repair.Outcome out = Repair.apply(dirty, true);
            // a click counts as repaired if the residual error around it fell by at least 10 dB
            for (int c : pos) {
                double before = 0, after = 0;
                Audio orig = bed;
                for (int i = c - 20; i <= c + 20; i++) {
                    double e0 = clickAt(i, c), e1 = dirty.l[i] - orig.l[i];
                    before += e0 * e0; after += e1 * e1;
                }
                if (after < before * 0.1) found++;
                residualDb += 10 * Math.log10(Math.max(1e-20, after) / Math.max(1e-20, before)); nres++;
            }
            falseOnBed += Math.max(0, out.clicks - pos.length);
        }
        System.out.println(String.format("  injected clicks repaired (residual -10 dB or better): %d / %d, mean residual %.1f dB", found, injected, residualDb / nres));
        System.out.println(String.format("  false repairs on clean transients: %d", falseTotal));
        if (!CleanUp.LEGACY) {
            check("no false click repairs on clean plucks, strikes, hammers or consonants", falseTotal == 0, falseTotal + " false");
            check("genuine clicks still repaired (at least 75%; v0.9.2 repaired 93% with 9 false repairs)", found >= 0.75 * injected, found + "/" + injected);
        }
    }

    static double clickAt(int i, int c) { int d = i - c; return d >= 0 && d < 3 ? CLICK[d] : 0; }
    static final double[] CLICK = {0.6, -0.45, 0.2};

    static int[] injectClicks(Audio a, int count, long seed) {
        Random r = new Random(seed); int[] pos = new int[count];
        for (int k = 0; k < count; k++) {
            int c = a.rate + (int) (r.nextDouble() * (a.frames() - 3 * a.rate));
            pos[k] = c;
            for (int d = 0; d < 3; d++) { a.l[c + d] += (float) CLICK[d]; a.r[c + d] += (float) CLICK[d]; }
        }
        java.util.Arrays.sort(pos);
        return pos;
    }

    /** Piano-like notes: very fast hammer attack with an inharmonic, bright partial set. */
    static Audio hammers(int rate, int secs) {
        Audio a = new Audio(rate * secs, rate); Random r = new Random(41);
        for (double t0 = 0.3; t0 < secs - 1; t0 += 0.2 + 0.3 * r.nextDouble()) {
            double f = 110 * Math.pow(2, r.nextInt(36) / 12.0), amp = 0.2 + 0.3 * r.nextDouble();
            int s = (int) (t0 * rate);
            for (int i = 0; i < rate && s + i < a.frames(); i++) {
                double t = i / (double) rate, env = Math.min(1, t / 0.0004) * Math.exp(-t * 3), x = 0;
                for (int h = 1; h <= 8; h++) x += Math.sin(2 * Math.PI * f * h * Math.sqrt(1 + 0.0004 * h * h) * t) / h;
                x += r.nextGaussian() * 0.3 * Math.exp(-t * 300);
                a.l[s + i] += (float) (amp * env * x * 0.3); a.r[s + i] += (float) (amp * env * x * 0.28);
            }
        }
        return a;
    }

    /** Voice-like: vowel tones with sharp plosive bursts (p, t, k) and short fricatives. */
    static Audio consonants(int rate, int secs) {
        Audio a = new Audio(rate * secs, rate); Random r = new Random(43);
        for (double t0 = 0.3; t0 < secs - 1; t0 += 0.35 + 0.2 * r.nextDouble()) {
            int s = (int) (t0 * rate);
            for (int i = 0; i < rate * 0.012 && s + i < a.frames(); i++) {             // plosive burst
                double t = i / (double) rate, env = Math.min(1, t / 0.0002) * Math.exp(-t * 400);
                double x = r.nextGaussian() * env * 0.5; a.l[s + i] += (float) x; a.r[s + i] += (float) x;
            }
            double f = 120 + 80 * r.nextDouble();
            for (int i = (int) (rate * 0.012); i < rate * 0.25 && s + i < a.frames(); i++) {   // vowel
                double t = i / (double) rate, env = Math.min(1, (t - 0.012) / 0.01) * Math.exp(-t * 4), x = 0;
                for (int h = 1; h <= 20; h++) x += Math.sin(2 * Math.PI * f * h * t) * Math.exp(-Math.pow((f * h - 700) / 400, 2) - 0.1 * h * 0) / h;
                a.l[s + i] += (float) (0.3 * env * x); a.r[s + i] += (float) (0.3 * env * x);
            }
        }
        return a;
    }
}
