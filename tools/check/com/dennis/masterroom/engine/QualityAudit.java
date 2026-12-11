package com.dennis.masterroom.engine;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Engine quality audit (measurement only: it changes nothing in the engine).
 *   java -Xmx6g -cp build/host com.dennis.masterroom.engine.QualityAudit [REAL_DIR]
 *
 * Every take is compared with its source at matched integrated loudness (the master is turned to the source's
 * LUFS before any comparison), so differences are not louder-is-better effects. Measured: loudness, true peak,
 * LRA, crest and peak-to-loudness, transient attack (onset peak above the preceding 100 ms), 1/3-octave balance,
 * stereo correlation, side energy, mono fold-down, channel balance, added harmonic and intermodulation
 * distortion and aliasing on controlled tones, FIR pre-ringing, restoration activity on clean material,
 * already-mastered handling and repeated mastering.
 */
public final class QualityAudit {
    static final Engineer.Progress QUIET = (s, p) -> {};
    static final double ASK = -14;

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.US);
        String realDir = args.length > 0 ? args[0] : System.getenv("REAL_DIR");
        System.out.println("QUALITY AUDIT  (all comparisons at matched integrated loudness; ask " + ASK + " LUFS, ceiling -1 dBTP)");
        firPreRinging();
        tones();
        synthetic();
        repeated();
        if (realDir != null) real(new File(realDir));
        System.out.println("QUALITY AUDIT DONE");
    }

    // ------------------------------------------------------------------ takes

    static final class Out { String take; Engineer.Result r; double secs; }

    static List<Out> master(Audio src, Target target, double ask, Engineer.Options o, boolean warm) {
        Engineer.Session s = Engineer.prepare(new Audio[]{src.copy()}, target, ask, o, QUIET);
        List<Out> outs = new ArrayList<>();
        List<Engineer.Recipe> rs = new ArrayList<>();
        rs.add(Engineer.Take.CLEAN.recipe());
        if (warm) rs.add(Engineer.Take.WARM.recipe());
        rs.add(Engineer.Take.PUNCH.recipe());
        rs.add(Engineer.preserve());
        for (Engineer.Recipe t : rs) {
            long t0 = System.nanoTime();
            Out x = new Out(); x.take = t.label; x.r = Engineer.master(s, t, ask, QUIET); x.secs = (System.nanoTime() - t0) / 1e9;
            outs.add(x);
        }
        lastSession = s;
        return outs;
    }
    static Engineer.Session lastSession;

    static Engineer.Options opts(boolean keepSource, boolean protect) {
        Engineer.Options o = new Engineer.Options();
        o.keepSource = keepSource; o.protectMastered = protect;
        return o;
    }

    // ------------------------------------------------------------------ measurements

    static double lufs(Audio a) { return Loudness.measure(a).integrated; }
    static double db(double x) { return 20 * Math.log10(Math.max(1e-12, x)); }

    /** Lag (samples) of b against a, from a cross-correlation of the mid signal around the middle. */
    static int lag(Audio a, Audio b) {
        int n = Math.min(a.frames(), b.frames()), c = n / 2, w = Math.min(a.rate, n / 4), best = 0;
        double bestV = -1e30;
        for (int d = -2048; d <= 2048; d++) {
            double s = 0;
            for (int i = c - w / 2; i < c + w / 2; i += 2) {
                int j = i + d; if (j < 0 || j >= b.frames()) continue;
                s += (a.l[i] + a.r[i]) * (double) (b.l[j] + b.r[j]);
            }
            if (s > bestV) { bestV = s; best = d; }
        }
        return best;
    }

    static Audio shift(Audio b, int d, int frames) {
        Audio o = new Audio(frames, b.rate);
        for (int i = 0; i < frames; i++) { int j = i + d; if (j >= 0 && j < b.frames()) { o.l[i] = b.l[j]; o.r[i] = b.r[j]; } }
        return o;
    }

    /** Onsets of the source: 5 ms blocks whose energy jumps 6 dB above the previous 100 ms, at most every 150 ms. */
    static int[] onsets(Audio a) {
        int blk = a.rate / 200, n = a.frames() / blk;
        double[] e = new double[n]; double mx = 0;
        for (int b = 0; b < n; b++) { double s = 0; for (int k = b * blk; k < (b + 1) * blk; k++) { double m = (a.l[k] + a.r[k]) * 0.5; s += m * m; } e[b] = s / blk; mx = Math.max(mx, e[b]); }
        List<Integer> on = new ArrayList<>(); int last = -1000;
        for (int b = 20; b < n - 4; b++) {
            double prev = 0; for (int k = b - 20; k < b; k++) prev += e[k]; prev /= 20;
            if (e[b] > 4 * prev && e[b] > mx * 1e-4 && b - last > 30) { on.add(b * blk); last = b; }
        }
        return on.stream().mapToInt(Integer::intValue).toArray();
    }

    /** Mean onset attack: peak in the 10 ms after the onset over the RMS of the 100 ms before it (dB). */
    static double attack(Audio a, int[] on) {
        int w = a.rate / 100, pre = a.rate / 10; double sum = 0; int n = 0;
        for (int o : on) {
            if (o - pre < 0 || o + w >= a.frames()) continue;
            double pk = 0, rms = 0;
            for (int k = o; k < o + w; k++) pk = Math.max(pk, Math.abs((a.l[k] + a.r[k]) * 0.5));
            for (int k = o - pre; k < o - a.rate / 200; k++) { double m = (a.l[k] + a.r[k]) * 0.5; rms += m * m; }
            rms = Math.sqrt(rms / (pre - a.rate / 200));
            if (rms > 1e-6) { sum += db(pk / rms); n++; }
        }
        return n == 0 ? Double.NaN : sum / n;
    }

    static double crest(Audio a) {
        double pk = 0, s = 0;
        for (int i = 0; i < a.frames(); i++) { pk = Math.max(pk, Math.max(Math.abs(a.l[i]), Math.abs(a.r[i]))); s += (a.l[i] * a.l[i] + a.r[i] * a.r[i]) / 2.0; }
        return db(pk) - 10 * Math.log10(Math.max(1e-30, s / a.frames()));
    }

    static double sideRatioDb(Audio a, double fromHz, double toHz) {
        // band-limited side/mid energy ratio via FFT of the whole signal in 1 s frames
        int n = 1 << (int) Math.ceil(Math.log(a.rate) / Math.log(2));
        double sm = 0, ss = 0;
        double[] mr = new double[n], mi = new double[n], sr = new double[n], si = new double[n];
        for (int st = 0; st + n <= a.frames(); st += n) {
            for (int k = 0; k < n; k++) { mr[k] = (a.l[st + k] + a.r[st + k]) * 0.5; sr[k] = (a.l[st + k] - a.r[st + k]) * 0.5; mi[k] = si[k] = 0; }
            fft(mr, mi); fft(sr, si);
            for (int k = 1; k < n / 2; k++) { double f = k * (double) a.rate / n; if (f < fromHz || f > toHz) continue;
                sm += mr[k] * mr[k] + mi[k] * mi[k]; ss += sr[k] * sr[k] + si[k] * si[k]; }
        }
        return 10 * Math.log10(Math.max(1e-30, ss) / Math.max(1e-30, sm));
    }

    static double monoLossDb(Audio a) {
        float[] m = new float[a.frames()];
        for (int i = 0; i < m.length; i++) m[i] = (a.l[i] + a.r[i]) * 0.5f;
        return lufs(new Audio(m, m.clone(), a.rate)) - lufs(a);
    }

    static final double[][] GROUPS = {{20, 60}, {60, 250}, {250, 1000}, {1000, 4000}, {4000, 8000}, {8000, 16000}};
    static final String[] GROUP_NAMES = {"sub", "low", "lowmid", "mid", "presence", "air"};

    /** Mid-channel 1/3-octave balance change (dB) by group, master minus source, after removing the mean 100 Hz-8 kHz change. */
    static double[] balance(Audio src, Audio m) {
        double[] a = Listen.tone(src).midDb, b = Listen.tone(m).midDb;
        double mean = 0; int c = 0;
        for (int i = 0; i < a.length; i++) if (Listen.BANDS[i] >= 100 && Listen.BANDS[i] <= 8000) { mean += b[i] - a[i]; c++; }
        mean /= c;
        double[] g = new double[GROUPS.length];
        for (int k = 0; k < GROUPS.length; k++) { double s = 0; int n = 0;
            for (int i = 0; i < a.length; i++) if (Listen.BANDS[i] >= GROUPS[k][0] && Listen.BANDS[i] < GROUPS[k][1] && a[i] > -90) { s += b[i] - a[i] - mean; n++; }
            g[k] = n == 0 ? Double.NaN : s / n; }
        return g;
    }

    static String row(String name, Audio src, Out o, int[] on) {
        Audio m = o.r.master;
        int d = lag(src, m);
        Audio al = shift(m, d, src.frames());
        double gm = lufs(src) - lufs(al);
        Audio mm = al.gained(gm);
        double[] bal = balance(src, mm);
        StringBuilder b = new StringBuilder();
        Listen L = o.r.after;
        b.append(String.format("  %-9s %-9s LUFS %6.2f TP %5.2f LRA %4.1f->%4.1f PLR %4.1f->%4.1f crest %4.1f->%4.1f attack %+5.2f dB corr %.3f->%.3f "
                        + "side(<120Hz) %+5.1f->%+5.1f side(300-6k) %+5.1f->%+5.1f mono %+5.2f->%+5.2f bal %+5.2f->%+5.2f dB lag %d  %.1f s%n",
                name, o.take, L.loudness.integrated, L.truePeakDb, Loudness.measure(src).lra, L.loudness.lra,
                Oversample.truePeakDb(src) - lufs(src), L.truePeakDb - L.loudness.integrated, crest(src), crest(m),
                on.length > 3 ? attack(mm, on) - attack(src, on) : Double.NaN,
                AudioIntegrity.correlation(src), AudioIntegrity.correlation(m), sideRatioDb(src, 20, 120), sideRatioDb(m, 20, 120),
                sideRatioDb(src, 300, 6000), sideRatioDb(m, 300, 6000), monoLossDb(src), monoLossDb(m),
                AudioIntegrity.balanceDb(src), AudioIntegrity.balanceDb(m), d, o.secs));
        b.append("            balance change (dB, level-matched):");
        for (int k = 0; k < bal.length; k++) b.append(String.format(" %s %+5.2f", GROUP_NAMES[k], bal[k]));
        b.append(String.format("  | comp %.1f/%.1f dB rides +%.1f/-%.1f clip %.1f dB on %.2f%% limiter %.2f avg %.1f max | %s%n",
                o.r.compressMeanDb, o.r.compressMaxDb, o.r.rideUpDb, o.r.rideDownDb, o.r.clipMaxDb, o.r.clippedPercent, o.r.limiterMeanDb, o.r.limiterMaxDb, o.r.verdict));
        return b.toString();
    }

    static void sessionNotes(Engineer.Session s) {
        System.out.println("            session: mastered=" + (s.mastered == null ? "?" : s.mastered.level() + String.format(" %.2f", s.mastered.confidence)) + " protect=" + s.protect);
        for (String n : s.notes) if (n.startsWith("Harshness") || n.startsWith("Resonance") || n.startsWith("EQ") || n.startsWith("Applied") || n.startsWith("Sections")
                || n.contains("hiss") || n.contains("hum") || n.contains("whine") || n.startsWith("Repairs") || n.startsWith("Kick") || n.startsWith("Low end"))
            System.out.println("            note: " + n);
        if (!s.noise.isEmpty()) System.out.println("            noise: " + s.noise);
    }

    // ------------------------------------------------------------------ tests

    /** Linear-phase FIR (16384 taps) of the shared EQ path: pre-ringing ahead of the main peak. */
    static void firPreRinging() {
        System.out.println("\n[1] Linear-phase EQ pre-ringing (impulse through the 22 Hz subsonic curve and a +2 dB 60 Hz shelf-like boost)");
        for (int rate : new int[]{44100, 48000, 96000}) {
            for (int which = 0; which < 2; which++) {
                final int w = which;
                FirFilter f = new FirFilter(hz -> (hz <= 0 ? 0 : 1 / Math.sqrt(1 + Math.pow(22 / hz, 4))) * (w == 1 ? Math.pow(10, Eq.bell(hz, 60, 0.7, 2.0) / 20) : 1), 16384, rate);
                float[] x = new float[rate * 2]; x[rate] = 1;
                float[] y = f.apply(x);
                int pk = 0; for (int i = 0; i < y.length; i++) if (Math.abs(y[i]) > Math.abs(y[pk])) pk = i;
                double pre = 0, tot = 0; int first = pk;
                for (int i = 0; i < y.length; i++) { tot += y[i] * (double) y[i]; if (i < pk) pre += y[i] * (double) y[i]; }
                for (int i = 0; i < pk; i++) if (Math.abs(y[i]) > Math.abs(y[pk]) * 1e-3) { first = i; break; }
                System.out.printf("  %6d Hz %-26s pre-peak energy %6.1f dB of total, pre-ringing above -60 dB starts %.1f ms early%n",
                        rate, which == 0 ? "subsonic 22 Hz only" : "subsonic + 60 Hz +2 dB bell", 10 * Math.log10(Math.max(1e-30, pre / tot)), (pk - first) * 1000.0 / rate);
            }
        }
    }

    /** Steady tones and two-tone signals through every take at -14 and -9 LUFS. */
    static void tones() throws Exception {
        System.out.println("\n[2] Added distortion on controlled signals (THD = harmonics 2-9 re fundamental; IMD = SMPTE 60 Hz + 7 kHz 4:1 sidebands; "
                + "CCIF = 19 + 20 kHz, 1 kHz product; aliasing = 15 kHz tone, non-harmonic components below 20 kHz)");
        int rate = 48000;
        Target t = Target.builtIn(Target.Style.ROCK, false);
        String[] kinds = {"sine1k", "smpte", "ccif", "alias15k"};
        for (double ask : new double[]{-14, -9}) for (String k : kinds) {
            Audio a = tone(k, rate, 12);
            Engineer.Session s = Engineer.prepare(new Audio[]{a.copy()}, t, ask, opts(true, false), QUIET);
            System.out.printf("  %-8s ask %5.1f: source  %s%n", k, ask, distortion(k, a));
            for (Engineer.Recipe r : new Engineer.Recipe[]{Engineer.Take.CLEAN.recipe(), Engineer.Take.WARM.recipe(), Engineer.Take.PUNCH.recipe(), Engineer.preserve()}) {
                Engineer.Result res = Engineer.master(s, r, ask, QUIET);
                System.out.printf("  %-8s ask %5.1f: %-8s %s  (%.2f LUFS, %.2f dBTP, clip %.1f dB, limiter %.2f dB avg)%n", k, ask, r.label, distortion(k, res.master),
                        res.after.loudness.integrated, res.after.truePeakDb, res.clipMaxDb, res.limiterMeanDb);
            }
        }
    }

    static Audio tone(String k, int rate, int secs) {
        Audio a = new Audio(rate * secs, rate);
        Random rnd = new Random(1);
        for (int i = 0; i < a.frames(); i++) {
            double t = i / (double) rate, x;
            switch (k) {
                case "sine1k": x = 0.25 * Math.sin(2 * Math.PI * 1000 * t); break;
                case "smpte": x = 0.32 * Math.sin(2 * Math.PI * 60 * t) + 0.08 * Math.sin(2 * Math.PI * 7000 * t); break;
                case "ccif": x = 0.18 * Math.sin(2 * Math.PI * 19000 * t) + 0.18 * Math.sin(2 * Math.PI * 20000 * t); break;
                default: x = 0.3 * Math.sin(2 * Math.PI * 15000 * t);
            }
            x += 1e-5 * rnd.nextGaussian();
            a.l[i] = a.r[i] = (float) x;
        }
        return a;
    }

    /** Spectrum of the middle 65536 samples (Blackman-Harris), levels in dB relative to the reference tone. */
    static String distortion(String k, Audio a) {
        int n = 65536, st = a.frames() / 2 - n / 2;
        double[] re = new double[n], im = new double[n];
        for (int i = 0; i < n; i++) {
            double w = 0.35875 - 0.48829 * Math.cos(2 * Math.PI * i / (n - 1)) + 0.14128 * Math.cos(4 * Math.PI * i / (n - 1)) - 0.01168 * Math.cos(6 * Math.PI * i / (n - 1));
            re[i] = (a.l[st + i] + a.r[st + i]) * 0.5 * w;
        }
        fft(re, im);
        double[] p = new double[n / 2];
        for (int i = 0; i < n / 2; i++) p[i] = re[i] * re[i] + im[i] * im[i];
        java.util.function.DoubleUnaryOperator at = f -> { int c = (int) Math.round(f * n / a.rate); double s = 0;
            for (int j = Math.max(1, c - 4); j <= Math.min(n / 2 - 1, c + 4); j++) s += p[j]; return s; };
        switch (k) {
            case "sine1k": {
                double f0 = at.applyAsDouble(1000), h = 0;
                for (int m = 2; m <= 9; m++) h += at.applyAsDouble(1000 * m);
                return String.format("THD %7.1f dB (%.4f%%)", 10 * Math.log10(h / f0), 100 * Math.sqrt(h / f0));
            }
            case "smpte": {
                double c = at.applyAsDouble(7000), s = 0;
                for (int m = 1; m <= 3; m++) s += at.applyAsDouble(7000 + 60 * m) + at.applyAsDouble(7000 - 60 * m);
                return String.format("IMD %7.1f dB (%.4f%%)", 10 * Math.log10(s / c), 100 * Math.sqrt(s / c));
            }
            case "ccif": {
                double c = at.applyAsDouble(19000) + at.applyAsDouble(20000), d2 = at.applyAsDouble(1000), d3 = at.applyAsDouble(18000) + at.applyAsDouble(21000);
                return String.format("d2 (1 kHz) %7.1f dB, d3 (18/21 kHz) %7.1f dB", 10 * Math.log10(d2 / c), 10 * Math.log10(d3 / c));
            }
            default: {
                double f0 = at.applyAsDouble(15000), spur = 0, worst = 0; int wf = 0;
                for (int i = (int) (200.0 * n / a.rate); i < (int) (20000.0 * n / a.rate); i++) {
                    double f = i * (double) a.rate / n;
                    if (Math.abs(f - 15000) < 60) continue;
                    spur += p[i];
                    if (p[i] > worst) { worst = p[i]; wf = (int) f; }
                }
                return String.format("non-harmonic below 20 kHz %7.1f dB total, largest %7.1f dB at %d Hz", 10 * Math.log10(spur / f0), 10 * Math.log10(worst / f0), wf);
            }
        }
    }

    /** Synthetic material: a dynamic mix, a drum-heavy mix, a wide stereo mix, an already-mastered (limited) mix. */
    static void synthetic() throws Exception {
        System.out.println("\n[3] Synthetic material (48 kHz) through Clean, Warm, Punch and Preserve");
        Target t = Target.builtIn(Target.Style.ROCK, false);
        Audio dyn = AudioIntegrity.song(48000, 30, 11);
        Audio wide = widen(AudioIntegrity.song(48000, 30, 12));
        Audio loud = alreadyMastered(AudioIntegrity.song(48000, 30, 13));
        Object[][] cases = {{"dynamic", dyn}, {"wide", wide}, {"mastered", loud}};
        for (Object[] c : cases) {
            Audio src = (Audio) c[1];
            int[] on = onsets(src);
            for (boolean protect : c[0].equals("mastered") ? new boolean[]{false, true} : new boolean[]{false}) {
                List<Out> outs = master(src, t, ASK, opts(true, protect), true);
                System.out.printf(" %s (%d onsets)%s%n", c[0], on.length, protect ? " [already-mastered protection ON]" : "");
                sessionNotes(lastSession);
                for (Out o : outs) System.out.print(row((String) c[0], src, o, on));
                lastSession.release();
            }
        }
    }

    static Audio widen(Audio a) {
        Random r = new Random(5); double l = 0, rr = 0;
        for (int i = 0; i < a.frames(); i++) { l += 0.2 * (r.nextGaussian() - l); rr += 0.2 * (r.nextGaussian() - rr);
            a.l[i] += (float) (0.04 * l); a.r[i] += (float) (0.04 * rr); }
        return a;
    }

    /** A loud, already-limited version: Punch at -8 LUFS, as a commercial master would arrive. */
    static Audio alreadyMastered(Audio a) {
        Engineer.Session s = Engineer.prepare(new Audio[]{a}, Target.builtIn(Target.Style.ROCK, false), -8, new Engineer.Options(), QUIET);
        Audio m = Engineer.master(s, Engineer.Take.PUNCH, -8, QUIET).master;
        s.release();
        return m;
    }

    /** Repeated mastering: Clean on its own output three times (cumulative degradation). */
    static void repeated() throws Exception {
        System.out.println("\n[4] Repeated mastering (Clean applied to its own output; protection off, then on)");
        Target t = Target.builtIn(Target.Style.ROCK, false);
        Audio src = AudioIntegrity.song(48000, 30, 21);
        int[] on = onsets(src);
        for (boolean protect : new boolean[]{false, true}) {
            Audio cur = src.copy();
            for (int pass = 1; pass <= 3; pass++) {
                Engineer.Session s = Engineer.prepare(new Audio[]{cur.copy()}, t, ASK, opts(false, protect), QUIET);
                Out o = new Out(); o.take = "Clean#" + pass; long t0 = System.nanoTime();
                o.r = Engineer.master(s, Engineer.Take.CLEAN, ASK, QUIET); o.secs = (System.nanoTime() - t0) / 1e9;
                System.out.print(row(protect ? "repeat+P" : "repeat", src, o, on));
                if (pass == 1 || pass == 3) System.out.println("            protect=" + s.protect + " mastered=" + s.mastered.level());
                cur = o.r.master;
                s.release();
            }
        }
    }

    /** Real recordings, as found. */
    static void real(File dir) throws Exception {
        System.out.println("\n[5] Real recordings (freely licensed, Ogg Vorbis decoded to 24-bit WAV: lossy sources)");
        File[] fs = dir.listFiles((d, n) -> n.endsWith(".wav"));
        if (fs == null) return;
        java.util.Arrays.sort(fs);
        for (File f : fs) {
            Audio src = Wav.read(f);
            int[] on = onsets(src);
            Target t = Target.builtIn(styleFor(f.getName()), false);
            List<Out> outs = master(src, t, ASK, opts(true, false), false);
            System.out.printf(" %s  (%.0f s, %d Hz, %d onsets, target %s; source %.1f LUFS %.1f dBTP)%n", f.getName(), src.seconds(), src.rate, on.length, t.name,
                    lufs(src), Oversample.truePeakDb(src));
            sessionNotes(lastSession);
            String nm = f.getName().length() > 9 ? f.getName().substring(0, 9) : f.getName();
            for (Out o : outs) System.out.print(row(nm, src, o, on));
            lastSession.release();
        }
    }

    static Target.Style styleFor(String n) {
        String s = n.toLowerCase(Locale.ROOT);
        if (s.contains("fishin")) return Target.Style.COUNTRY;
        if (s.contains("vibe") || s.contains("drum")) return Target.Style.ELECTRONIC;
        if (s.contains("hungarian") || s.contains("tchaikovsk")) return Target.Style.CLASSICAL;
        return Target.Style.POP;
    }

    // ------------------------------------------------------------------ FFT

    static void fft(double[] re, double[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) { int bit = n >> 1; for (; (j & bit) != 0; bit >>= 1) j ^= bit; j ^= bit;
            if (i < j) { double t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; } }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -2 * Math.PI / len, wr = Math.cos(ang), wi = Math.sin(ang);
            for (int i = 0; i < n; i += len) { double cr = 1, ci = 0;
                for (int j = 0; j < len / 2; j++) {
                    int a = i + j, b = i + j + len / 2;
                    double ur = re[a], ui = im[a], vr = re[b] * cr - im[b] * ci, vi = re[b] * ci + im[b] * cr;
                    re[a] = ur + vr; im[a] = ui + vi; re[b] = ur - vr; im[b] = ui - vi;
                    double nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr;
                } }
        }
    }
}
