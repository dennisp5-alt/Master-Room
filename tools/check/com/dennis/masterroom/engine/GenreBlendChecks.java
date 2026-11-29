package com.dennis.masterroom.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import static com.dennis.masterroom.engine.Target.Style.*;

/**
 * Multi-genre checks: one genre is exactly the old target for all 48 genres and both modes; the
 * blend arithmetic; the documented compatibility thresholds against the real curves; the
 * representative blends through the EQ and a full master; the low-end check against the song.
 *   java -cp build/host com.dennis.masterroom.engine.GenreBlendChecks
 */
public final class GenreBlendChecks {
    private static int failed;

    public static void main(String[] a) throws Exception {
        // 1. One genre is the old target, exactly: same curve, name, kind, strength and reach.
        int same = 0;
        for (Target.Style s : Target.Style.values()) {
            for (boolean com : new boolean[]{false, true}) {
                Target old = Target.builtIn(s, com), now = GenreBlend.single(s).target(com);
                boolean ok = Arrays.equals(old.midDb, now.midDb) && old.name.equals(now.name) && old.commercial == now.commercial
                        && old.measured == now.measured && old.strength() == now.strength() && old.reach() == now.reach()
                        && now.sideRelDb == null && now.forSong(null) == now;
                if (ok) same++; else System.out.println("       differs: " + s + " commercial=" + com);
            }
        }
        check("one genre gives exactly the old target, all " + Target.Style.values().length + " genres, both modes (" + same + " of " + 2 * Target.Style.values().length + ")",
                same == 2 * Target.Style.values().length);
        // 100/0 and 0/100 are the one genre itself.
        Target c100 = new GenreBlend(Arrays.asList(COUNTRY, ROCK), new double[]{1, 0}).target(false);
        Target r100 = new GenreBlend(Arrays.asList(COUNTRY, ROCK), new double[]{0, 1}).target(false);
        check("100/0 is the primary's own target exactly", Arrays.equals(c100.midDb, Target.builtIn(COUNTRY, false).midDb) && c100.blend == null);
        check("0/100 is the secondary's own target exactly", Arrays.equals(r100.midDb, Target.builtIn(ROCK, false).midDb) && r100.blend == null);

        // 2. Blend arithmetic.
        double[] cc = Target.curve(COUNTRY, false), rc = Target.curve(ROCK, false), pc = Target.curve(POP, false);
        double[] mid = new GenreBlend(Arrays.asList(COUNTRY, ROCK), new double[]{1, 1}).blendCurve(false);
        double[] w73 = new GenreBlend(Arrays.asList(COUNTRY, ROCK), GenreBlend.defaults(2)).blendCurve(false);
        double e50 = 0, e73 = 0;
        for (int b = 0; b < 31; b++) { e50 = Math.max(e50, Math.abs(mid[b] - (cc[b] + rc[b]) / 2)); e73 = Math.max(e73, Math.abs(w73[b] - (0.7 * cc[b] + 0.3 * rc[b]))); }
        check("50/50 is the midpoint (worst band off by " + e50 + " dB)", e50 < 1e-12);
        check("70/30 is the weighted result (worst band off by " + e73 + " dB)", e73 < 1e-12);
        GenreBlend three = new GenreBlend(Arrays.asList(COUNTRY, ROCK, POP), new double[]{3, 2, 1});
        check("three weights normalise (3:2:1 -> 50/33/17)", near(three.weight(0), 0.5) && near(three.weight(1), 1 / 3.0) && near(three.weight(2), 1 / 6.0)
                && Arrays.equals(three.percents(), new int[]{50, 33, 17}));
        double[] t3 = three.blendCurve(false);
        double e3 = 0;
        for (int b = 0; b < 31; b++) e3 = Math.max(e3, Math.abs(t3[b] - (cc[b] / 2 + rc[b] / 3 + pc[b] / 6)));
        check("three-genre blend is the weighted sum", e3 < 1e-12);
        double[] ab = new GenreBlend(Arrays.asList(COUNTRY, ROCK, POP), new double[]{1, 1, 1}).blendCurve(false);
        double[] ba = new GenreBlend(Arrays.asList(POP, COUNTRY, ROCK), new double[]{1, 1, 1}).blendCurve(false);
        double eo = 0;
        for (int b = 0; b < 31; b++) eo = Math.max(eo, Math.abs(ab[b] - ba[b]));
        check("order does not matter for equal weights (" + eo + " dB)", eo < 1e-12);
        check("NaN weight refused", refused(() -> new GenreBlend(Arrays.asList(COUNTRY, ROCK), new double[]{Double.NaN, 1})));
        check("negative weight refused", refused(() -> new GenreBlend(Arrays.asList(COUNTRY, ROCK), new double[]{-0.1, 1})));
        check("infinite weight refused", refused(() -> new GenreBlend(Arrays.asList(COUNTRY, ROCK), new double[]{Double.POSITIVE_INFINITY, 1})));
        check("all-zero weights refused", refused(() -> new GenreBlend(Arrays.asList(COUNTRY, ROCK), new double[]{0, 0})));
        check("the same genre twice refused", refused(() -> new GenreBlend(Arrays.asList(COUNTRY, COUNTRY), new double[]{1, 1})));
        check("four genres refused", refused(() -> new GenreBlend(Arrays.asList(COUNTRY, ROCK, POP, BLUES), new double[]{1, 1, 1, 1})));
        check("no genres refused", refused(() -> new GenreBlend(Collections.<Target.Style>emptyList(), new double[0])));
        // Every pair and a spread of weights: finite, and inside the range of the curves blended.
        boolean finite = true, inside = true;
        Target.Style[] all = Target.Style.values();
        for (Target.Style x : all) for (Target.Style y : all) {
            if (x == y) continue;
            for (double w : new double[]{0.1, 0.3, 0.5, 0.7, 0.9}) {
                double[] c = new GenreBlend(Arrays.asList(x, y), new double[]{w, 1 - w}).blendCurve(true);
                double[] cx = Target.curve(x, true), cy = Target.curve(y, true);
                for (int b = 0; b < 31; b++) {
                    finite &= !Double.isNaN(c[b]) && !Double.isInfinite(c[b]);
                    inside &= c[b] >= Math.min(cx[b], cy[b]) - 1e-9 && c[b] <= Math.max(cx[b], cy[b]) + 1e-9;
                }
            }
        }
        check("every pair at every weight: finite, and never beyond the curves it blends", finite && inside);
        // Weight controls.
        double[] adj = GenreBlend.adjust(new double[]{0.6, 0.25, 0.15}, 1, 0.5);
        check("adjusting one weight keeps the total at 100% and the others in proportion",
                near(adj[0] + adj[1] + adj[2], 1) && near(adj[1], 0.5) && near(adj[0] / adj[2], 0.6 / 0.15));
        double[] adj0 = GenreBlend.adjust(new double[]{1, 0, 0}, 0, 0.4);
        check("weights of 0 share the rest equally when the only other weight drops", near(adj0[1], 0.3) && near(adj0[2], 0.3));
        boolean presetsOk = true;
        for (int n = 2; n <= 3; n++) for (GenreBlend.Preset p : GenreBlend.Preset.values()) {
            double[] w = GenreBlend.preset(p, n, GenreBlend.defaults(n));
            double sum = 0;
            for (double x : w) sum += x;
            presetsOk &= near(sum, 1) && (p == GenreBlend.Preset.CUSTOM || GenreBlend.presetOf(w) == p);
        }
        check("every preset sums to 100% and is recognised", presetsOk);
        check("defaults: 70/30 and 60/25/15", Arrays.equals(new GenreBlend(Arrays.asList(COUNTRY, ROCK), GenreBlend.defaults(2)).percents(), new int[]{70, 30})
                && Arrays.equals(new GenreBlend(Arrays.asList(COUNTRY, ROCK, POP), GenreBlend.defaults(3)).percents(), new int[]{60, 25, 15}));
        check("equal thirds show as 34/33/33 (adds to 100)", Arrays.stream(new GenreBlend(Arrays.asList(COUNTRY, ROCK, POP), new double[]{1, 1, 1}).percents()).sum() == 100);
        GenreBlend saved = GenreBlend.parse(three.store());
        check("saving and loading keeps genres, order and weights", saved != null && saved.styles().equals(three.styles()) && Arrays.equals(saved.weights(), three.weights()));
        check("a damaged saved blend is ignored, not trusted", GenreBlend.parse("COUNTRY=0.7;NOPE=0.3") == null && GenreBlend.parse("COUNTRY=abc") == null && GenreBlend.parse("") == null);

        // 3. The documented thresholds are the real percentiles of the existing curves.
        for (boolean com : new boolean[]{false, true}) {
            List<Double> d = new ArrayList<>();
            for (int i = 0; i < all.length; i++) for (int j = i + 1; j < all.length; j++) d.add(GenreBlend.distance(Target.curve(all[i], com), Target.curve(all[j], com)));
            Collections.sort(d);
            int n = d.size();
            double p33 = d.get(n / 3), p75 = d.get(3 * n / 4);
            System.out.printf(Locale.US, "       %s curves: %d pairs, 33rd percentile %.3f dB, 75th %.3f dB, widest %.2f dB%n", com ? "Commercial" : "standard", n, p33, p75, d.get(n - 1));
            check((com ? "Commercial" : "standard") + " thresholds match the measured percentiles",
                    Math.abs(p33 - (com ? GenreBlend.COMMERCIAL_COMPATIBLE_DB : GenreBlend.COMPATIBLE_DB)) < 0.006
                            && Math.abs(p75 - (com ? GenreBlend.COMMERCIAL_MODERATE_DB : GenreBlend.MODERATE_DB)) < 0.006);
        }

        // 4. Representative blends: compatibility words, EQ moves inside the existing limits.
        Audio song = AudioIntegrity.song(48000, 30, 5);
        Listen heard = Listen.to(song);
        Object[][] blends = {
                {Arrays.asList(COUNTRY, ROCK), null}, {Arrays.asList(COUNTRY, POP), null}, {Arrays.asList(BLUES, ROCK), null},
                {Arrays.asList(BLUES, RNB_SOUL), null}, {Arrays.asList(ELECTRONIC, ROCK), null}, {Arrays.asList(COUNTRY, RNB_SOUL, BLUES), null},
                {Arrays.asList(FOLK, HIP_HOP), null}, {Arrays.asList(ELECTRONIC, ACOUSTIC), null}};
        boolean movesOk = true;
        for (Object[] b : blends) {
            @SuppressWarnings("unchecked") List<Target.Style> st = (List<Target.Style>) b[0];
            GenreBlend g = new GenreBlend(st, GenreBlend.defaults(st.size()));
            for (boolean com : new boolean[]{false, true}) {
                Target t = g.target(com).forSong(heard);
                Eq.Moves m = Eq.decide(heard, t, t.strength());
                double reach = t.reach();
                boolean ok = Math.abs(m.lowDb) <= reach + 1e-9 && Math.abs(m.lowMidDb) <= reach + 1e-9 && Math.abs(m.presenceDb) <= reach + 1e-9 && Math.abs(m.airDb) <= reach + 1e-9
                        && !Double.isNaN(m.lowDb + m.lowMidDb + m.presenceDb + m.airDb) && t.strength() == Target.builtIn(st.get(0), com).strength() && reach == Target.builtIn(st.get(0), com).reach();
                movesOk &= ok;
                if (!com) {
                    GenreBlend.Compatibility c = g.compatibility(com);
                    System.out.printf(Locale.US, "       %-36s %-42s EQ %+.1f / %+.1f / %+.1f / %+.1f dB%n", g.label(), c.words + String.format(Locale.US, " (%.2f dB)", c.distanceDb),
                            m.lowDb, m.lowMidDb, m.presenceDb, m.airDb);
                }
            }
        }
        check("all eight blends, both modes: EQ moves inside the existing limits, same strength and reach as one genre", movesOk);
        double crPreset = GenreBlend.distance(Target.curve(COUNTRY_ROCK, false), new GenreBlend(Arrays.asList(COUNTRY, ROCK), new double[]{1, 1}).blendCurve(false));
        System.out.printf(Locale.US, "       Country + Rock 50/50 against the Country Rock preset: %.2f dB apart%n", crPreset);
        check("Country + Rock lands near the existing Country Rock preset", crPreset < 0.2);
        GenreBlend.Compatibility far = new GenreBlend(Arrays.asList(FOLK, HIP_HOP), new double[]{1, 1}).compatibility(false);
        GenreBlend.Compatibility close = new GenreBlend(Arrays.asList(COUNTRY, ROCK), new double[]{1, 1}).compatibility(false);
        check("Folk + Hip-Hop flagged for review; Country + Rock compatible", far.words.startsWith("Significant") && close.words.startsWith("Compatible"));
        GenreBlend withZero = new GenreBlend(Arrays.asList(COUNTRY, HIP_HOP), new double[]{1, 0});
        check("a genre at 0% has no influence (target, compatibility)", withZero.compatibility(false) == null && Arrays.equals(withZero.target(false).midDb, Target.builtIn(COUNTRY, false).midDb));

        // Target sources in the report.
        check("source: weighted standard curves", new GenreBlend(Arrays.asList(COUNTRY, ROCK), new double[]{1, 1}).source(false).equals("Weighted standard genre curves"));
        check("source: mixed-source Commercial blend names which is which",
                new GenreBlend(Arrays.asList(COUNTRY, HIP_HOP), new double[]{1, 1}).source(true).startsWith("Mixed-source Commercial blend: research-backed curves for Hip-Hop; standard curves for Country"));
        check("source: all research-backed", new GenreBlend(Arrays.asList(FOLK, JAZZ), new double[]{1, 1}).source(true).equals("Commercial blend of research-backed curves"));
        check("references override: the report says the blend is not used", new GenreBlend(Arrays.asList(COUNTRY, ROCK), new double[]{1, 1}).report(false, true).contains("reference records"));

        // 5. Low end against the song.
        double[] acoustic = Target.curve(ACOUSTIC, false), electronic = Target.curve(ELECTRONIC, false);
        // An acoustic recording with no real sub-bass: a 15% Electronic influence makes no bass up.
        Listen thin = Listen.to(shaped(acoustic, -18, 48000));
        System.out.printf(Locale.US, "       test songs measure like their curves: Acoustic low end %.1f dB off (asked -18), ", GenreBlend.lowLean(thin.midDb) - GenreBlend.lowLean(acoustic));
        GenreBlend minorElectronic = new GenreBlend(Arrays.asList(ACOUSTIC, ELECTRONIC), new double[]{0.85, 0.15});
        Target onThin = minorElectronic.target(false).forSong(thin);
        check("acoustic song without sub-bass + 15% Electronic: low end stays Acoustic's (no bass made up)", lowEqual(onThin.midDb, acoustic) && minorElectronic.notes().toString().contains("protection: active"));
        // The same blend on an acoustic recording that does have real low end: the influence is used.
        Listen full = Listen.to(shaped(acoustic, 0, 48000));
        System.out.printf(Locale.US, "%.1f dB (asked 0)%n", GenreBlend.lowLean(full.midDb) - GenreBlend.lowLean(acoustic));
        Target onFull = minorElectronic.target(false).forSong(full);
        check("acoustic song with real low end + 15% Electronic: the blend's low end is used in full", lowEqual(onFull.midDb, minorElectronic.blendCurve(false)));
        // An electronic record with legitimate sub-bass + 30% Acoustic: its sub-bass is not thinned.
        Listen sub = Listen.to(shaped(electronic, 0, 48000));
        GenreBlend minorAcoustic = new GenreBlend(Arrays.asList(ELECTRONIC, ACOUSTIC), new double[]{0.7, 0.3});
        check("electronic song with real sub-bass + 30% Acoustic: low end stays Electronic's", lowEqual(minorAcoustic.target(false).forSong(sub).midDb, electronic));
        // An electronic record with real build-up: the leaner low end is allowed to help.
        Listen boomy = Listen.to(shaped(electronic, +10, 48000));
        check("electronic song with low build-up + 30% Acoustic: the leaner blend is used", lowEqual(minorAcoustic.target(false).forSong(boomy).midDb, minorAcoustic.blendCurve(false)));
        // Above 160 Hz the blend is always the plain weighted blend.
        boolean upper = true;
        double[] plain = minorElectronic.blendCurve(false);
        for (int b = 0; b < 31; b++) if (Listen.BANDS[b] >= 160) upper &= onThin.midDb[b] == plain[b];
        check("above 160 Hz the low-end check changes nothing", upper);
        // A reference target goes through untouched.
        Target ref = Target.fromReferences("refs", Arrays.asList(heard, Listen.to(AudioIntegrity.song(48000, 20, 6))));
        check("reference targets are used as they are (no blend applied)", ref.forSong(heard) == ref && ref.blend == null);

        // 6. Through the whole engine: a blended master meets the same targets as a single-genre one.
        Engineer.Progress quiet = (s, p) -> {};
        for (Object[] b : new Object[][]{{Arrays.asList(COUNTRY, ROCK), -14.0}, {Arrays.asList(FOLK, HIP_HOP), -10.0}, {Arrays.asList(ELECTRONIC, ACOUSTIC), -14.0}}) {
            @SuppressWarnings("unchecked") List<Target.Style> st = (List<Target.Style>) b[0];
            double lufs = (Double) b[1];
            GenreBlend g = new GenreBlend(st, GenreBlend.defaults(st.size()));
            Engineer.Session sb = Engineer.prepare(new Audio[]{song.copy()}, g.target(false), lufs, new Engineer.Options(), quiet);
            Engineer.Session s1 = Engineer.prepare(new Audio[]{song.copy()}, Target.builtIn(st.get(0), false), lufs, new Engineer.Options(), quiet);
            for (Engineer.Take take : new Engineer.Take[]{Engineer.Take.CLEAN, Engineer.Take.PUNCH}) {
                Engineer.Result rb = Engineer.master(sb, take, lufs, quiet), r1 = Engineer.master(s1, take, lufs, quiet);
                double ceiling = rb.ceilingDb;
                boolean ok = rb.master.frames() == song.frames() && rb.after.truePeakDb <= ceiling + 0.05 && !Double.isNaN(rb.after.loudness.integrated)
                        && Math.abs(rb.after.loudness.integrated - r1.after.loudness.integrated) < 0.6 && rb.ceilingDb == r1.ceilingDb
                        && Math.abs(rb.after.loudness.lra - r1.after.loudness.lra) < 1.0
                        && Math.abs(AudioIntegrity.correlation(rb.master) - AudioIntegrity.correlation(r1.master)) < 0.02;
                System.out.printf(Locale.US, "       %-30s %-5s %5.1f LUFS: blend %.2f LUFS %.2f dBTP LRA %.1f | %s alone %.2f LUFS %.2f dBTP LRA %.1f%n",
                        g.label(), take.label, lufs, rb.after.loudness.integrated, rb.after.truePeakDb, rb.after.loudness.lra,
                        st.get(0).label, r1.after.loudness.integrated, r1.after.truePeakDb, r1.after.loudness.lra);
                check(g.label() + " " + take.label + ": same ceiling, true peak within it, loudness/range/stereo as the single genre's", ok);
            }
            sb.release(); s1.release();
            check(g.label() + ": session notes name the blend", sb.notes.toString().contains("Genre blend: " + g.label()));
        }

        // 7. Cost: building a blended target.
        long t0 = System.nanoTime();
        for (int i = 0; i < 10000; i++) new GenreBlend(Arrays.asList(COUNTRY, ROCK, POP), GenreBlend.defaults(3)).target(true).forSong(heard);
        System.out.printf(Locale.US, "       a three-genre target with its low-end check takes %.1f microseconds%n", (System.nanoTime() - t0) / 1e3 / 10000);

        System.out.println(failed == 0 ? "GENRE BLEND CHECKS PASSED" : "GENRE BLEND CHECKS FAILED: " + failed);
        if (failed > 0) System.exit(1);
    }

    /**
     * A song that measures (Listen.midDb, the EQ's own terms) like a curve, with the 40-63 Hz bands
     * moved by lowDb: one sine per band, levels corrected twice from the measurement.
     */
    private static Audio shaped(double[] curve, double lowDb, int rate) {
        double[] want = new double[31], gain = new double[31];
        for (int b = 0; b < 31; b++) want[b] = curve[b] + (Listen.BANDS[b] >= 40 && Listen.BANDS[b] <= 63 ? lowDb : 0);
        Audio x = sines(want, gain, rate);
        for (int pass = 0; pass < 2; pass++) {
            double[] got = Listen.to(x).midDb;
            double c = 0;
            int n = 0;
            for (int b = 0; b < 31; b++) if (Listen.BANDS[b] >= 150 && Listen.BANDS[b] <= 3000) { c += want[b] - got[b]; n++; }
            c /= n;
            for (int b = 0; b < 31; b++) gain[b] += want[b] - got[b] - c;
            x = sines(want, gain, rate);
        }
        return x;
    }

    private static Audio sines(double[] db, double[] gain, int rate) {
        int n = rate * 12;
        Audio x = new Audio(n, rate);
        java.util.Random r = new java.util.Random(4);
        for (int b = 0; b < 31; b++) {
            double f = Listen.BANDS[b];
            double ph = r.nextDouble() * 6.28;
            if (f >= rate / 2.0 * 0.9) continue;
            double amp = 0.05 * Math.pow(10, (db[b] + gain[b]) / 20);
            for (int i = 0; i < n; i++) {
                double v = amp * Math.sin(2 * Math.PI * f * i / rate + ph) * (0.75 + 0.25 * Math.sin(2 * Math.PI * 0.5 * i / rate));
                x.l[i] += (float) v; x.r[i] += (float) v;
            }
        }
        return x;
    }

    private static boolean lowEqual(double[] a, double[] b) {
        for (int i = 0; i < 31; i++) if (Listen.BANDS[i] < 160 && Math.abs(a[i] - b[i]) > 1e-9) return false;
        return true;
    }

    private static boolean refused(Runnable r) {
        try { r.run(); return false; } catch (IllegalArgumentException e) { return true; }
    }

    private static boolean near(double a, double b) { return Math.abs(a - b) < 1e-9; }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok) failed++;
    }
}
