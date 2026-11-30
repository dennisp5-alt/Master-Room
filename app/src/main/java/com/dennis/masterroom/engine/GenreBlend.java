package com.dennis.masterroom.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * One, two or three genres with weights, made into one tonal target for the existing EQ.
 *
 * What a genre is here: a starting curve on the 31 measurement bands (Target.curve): the shared
 * base shape plus four offsets (bass shelf 90 Hz, low-mid bell 280 Hz, presence bell 3.2 kHz, air
 * shelf 9 kHz) and where the curve leans away below 35-55 Hz. Every genre's curve is on the same
 * bands, from the same base, with no separate reference level (the EQ lines curves up on
 * 150 Hz-3 kHz itself), so curves can be blended band by band in dB. The low lean is part of the
 * curve, not a protective filter: the 22 Hz subsonic filter, mono below 100 Hz and the low-end
 * dynamics are separate, fixed, and untouched by genre.
 *
 * The blend is one curve, given to Eq.decide exactly as one genre's would be: the same four EQ
 * moves, the same strength and the same maximum correction (Target.strength/reach, set only by
 * Commercial). Weights move the tonal target only; never intensity, dynamics or loudness.
 *
 * One genre (or one genre with any weight, the rest at 0) is Target.builtIn itself: the same
 * object contents, so the master is sample-identical to before.
 */
public final class GenreBlend {
    public static final int MOST = 3;

    private final Target.Style[] styles;
    private final double[] weights;
    /** Filled when forSong checks the low end against a song. */
    private String lowEndNote = "";

    /** @param weights any non-negative numbers (at least one above 0); they are normalised to sum to 1 */
    public GenreBlend(List<Target.Style> styles, double[] weights) {
        if (styles == null || styles.isEmpty() || styles.size() > MOST) throw new IllegalArgumentException("Choose one to three genres");
        if (weights == null || weights.length != styles.size()) throw new IllegalArgumentException("One weight per genre");
        for (int i = 0; i < styles.size(); i++)
            for (int j = i + 1; j < styles.size(); j++)
                if (styles.get(i) == styles.get(j)) throw new IllegalArgumentException(styles.get(i).label + " is chosen twice");
        double sum = 0;
        for (double w : weights) {
            if (Double.isNaN(w) || Double.isInfinite(w) || w < 0) throw new IllegalArgumentException("Weights must be 0 or more");
            sum += w;
        }
        if (sum <= 0) throw new IllegalArgumentException("At least one genre needs a weight above 0");
        this.styles = styles.toArray(new Target.Style[0]);
        this.weights = new double[weights.length];
        // Weights that already add up (a saved blend) are kept exactly, so a reloaded blend is the same blend.
        boolean whole = Math.abs(sum - 1) < 1e-12;
        for (int i = 0; i < weights.length; i++) this.weights[i] = whole ? weights[i] : weights[i] / sum;
    }

    public static GenreBlend single(Target.Style s) { return new GenreBlend(java.util.Collections.singletonList(s), new double[]{1}); }

    public int size() { return styles.length; }
    public Target.Style style(int i) { return styles[i]; }
    public double weight(int i) { return weights[i]; }
    public Target.Style primary() { return styles[0]; }
    public List<Target.Style> styles() { return Arrays.asList(styles.clone()); }
    public double[] weights() { return weights.clone(); }

    /** The genres that actually count (weight above 0), in order. */
    private int[] active() {
        int n = 0;
        int[] a = new int[styles.length];
        for (int i = 0; i < styles.length; i++) if (weights[i] > 0) a[n++] = i;
        return Arrays.copyOf(a, n);
    }

    public boolean isBlend() { return active().length > 1; }

    // The target ----------------------------------------------------------------------------------

    /** The tonal target for the EQ: one genre's own, or the weighted blend of their curves. */
    public Target target(boolean commercial) {
        int[] a = active();
        if (a.length == 1) return Target.builtIn(styles[a[0]], commercial);
        double[] curve = blendCurve(commercial);
        return Target.blended(label() + (commercial ? " (starting curves, Commercial)" : " (starting curves)"), curve, commercial, this);
    }

    /** Weighted dB interpolation, band by band, of the active genres' curves. */
    double[] blendCurve(boolean commercial) {
        double[] out = new double[31];
        for (int i : active()) {
            double[] c = Target.curve(styles[i], commercial);
            for (int b = 0; b < 31; b++) out[b] += weights[i] * c[b];
        }
        return out;
    }

    // Low end, against the song ---------------------------------------------------------------------

    private static final double LOW_FROM = 40, LOW_TO = 63, BODY_FROM = 125, BODY_TO = 250, LOW_EDGE = 160;
    /** How far below the primary genre's own low-end expectation the song may sit and still count as having real low end. */
    static final double REAL_LOW_DB = 3, NO_LOW_DB = 9;
    /**
     * Above the primary genre's expectation, the first MEASURE_DB is measurement spread, not build-up;
     * a secondary genre's leaner low end is used in full only BUILD_UP_DB above it.
     */
    static final double MEASURE_DB = 2, BUILD_UP_DB = 8;

    /** Low end (40-63 Hz) against the body (125-250 Hz), in dB, on a curve or a measured spectrum. */
    static double lowLean(double[] bands) {
        double low = 0, body = 0;
        int nl = 0, nb = 0;
        for (int b = 0; b < 31; b++) {
            double f = Listen.BANDS[b];
            if (f >= LOW_FROM && f <= LOW_TO) { low += bands[b]; nl++; }
            if (f >= BODY_FROM && f <= BODY_TO) { body += bands[b]; nb++; }
        }
        return low / nl - body / nb;
    }

    /**
     * The blend's low end, checked against the song. Below 160 Hz, where the blend differs from the
     * primary genre's curve, that difference is used in full only if the song supports it:
     *  - asking for more low end than the primary: only as far as the song really has low end to
     *    lift (no bass made up to fit a genre). Full when the song's 40-63 Hz sits within 3 dB of
     *    what the primary genre expects, none when it is 9 dB or more short, in between linearly.
     *  - asking for less: only where the song has build-up. None when the song sits within 2 dB of
     *    what the primary genre expects or below (its bass is legitimate), full at 8 dB above it.
     * Everything above 160 Hz is the plain weighted blend. The primary genre is the first active one.
     */
    Target forSong(Target blended, Listen song) {
        int[] a = active();
        double[] primary = Target.curve(styles[a[0]], blended.commercial);
        double[] curve = blended.midDb.clone();
        double want = lowLean(curve) - lowLean(primary);
        double songLean = lowLean(song.midDb), expected = lowLean(primary);
        double k;
        if (Math.abs(want) < 0.05) {
            k = 1;
            lowEndNote = "Low end: the blend asks for the same low end as " + styles[a[0]].label + " alone";
        } else if (want > 0) {
            k = clamp((songLean - (expected - NO_LOW_DB)) / (NO_LOW_DB - REAL_LOW_DB));
            lowEndNote = k >= 0.999 ? String.format(Locale.US, "Low end: the blend asks for %.1f dB more low end than %s alone, and the song has real low end there, so it is used in full", want, styles[a[0]].label)
                    : String.format(Locale.US, "Low-frequency protection: active. The blend asks for %.1f dB more low end than %s alone, but the song has little real low end below 63 Hz (%.1f dB under what %s expects), so %.0f%% of it is used rather than making bass up",
                    want, styles[a[0]].label, expected - songLean, styles[a[0]].label, 100 * k);
        } else {
            k = clamp((songLean - expected - MEASURE_DB) / (BUILD_UP_DB - MEASURE_DB));
            lowEndNote = k >= 0.999 ? String.format(Locale.US, "Low end: the blend asks for %.1f dB less low end than %s alone, and the song has build-up there, so it is used in full", -want, styles[a[0]].label)
                    : String.format(Locale.US, "Low-frequency protection: active. The blend asks for %.1f dB less low end than %s alone, but the song's low end is not excessive for %s, so %.0f%% of it is used rather than thinning real bass",
                    -want, styles[a[0]].label, styles[a[0]].label, 100 * k);
        }
        if (k >= 0.999) return blended;
        for (int b = 0; b < 31; b++) {
            if (Listen.BANDS[b] < LOW_EDGE) curve[b] = primary[b] + k * (curve[b] - primary[b]);
        }
        return Target.blended(blended.name, curve, blended.commercial, this);
    }

    private static double clamp(double x) { return Math.max(0, Math.min(1, x)); }

    // Compatibility -----------------------------------------------------------------------------------

    /**
     * How far apart two genre curves are as the EQ sees them: both lined up on 150 Hz-3 kHz (as
     * Eq.decide does), then the RMS difference over 40 Hz-16 kHz (the bands the EQ fits).
     */
    static double distance(double[] a, double[] b) {
        double ca = 0, cb = 0;
        int n = 0;
        for (int i = 0; i < 31; i++) { double f = Listen.BANDS[i]; if (f >= 150 && f <= 3000) { ca += a[i]; cb += b[i]; n++; } }
        ca /= n; cb /= n;
        double sum = 0;
        int m = 0;
        for (int i = 0; i < 31; i++) {
            double f = Listen.BANDS[i];
            if (f < 40 || f > 16000) continue;
            double d = (a[i] - ca) - (b[i] - cb);
            sum += d * d; m++;
        }
        return Math.sqrt(sum / m);
    }

    /**
     * Thresholds for the compatibility words, taken from the existing genres themselves: the
     * distances between all 1,128 pairs of the 48 genre curves, in each mode (GenreBlendChecks
     * recomputes them and fails if these drift). Up to the closest third of those pairs is
     * "Compatible tonal targets"; up to the closest three quarters is "Moderate tonal differences";
     * beyond is "Significant tonal differences". Measured (33rd / 75th percentile):
     *   standard curves 0.52 / 1.14 dB; Commercial curves 0.54 / 1.25 dB (min 0.05, max 2.39 / 3.37).
     * For scale, the EQ's largest single move on a starting curve is 2 dB (3 dB in Commercial).
     */
    static final double COMPATIBLE_DB = 0.52, MODERATE_DB = 1.14, COMMERCIAL_COMPATIBLE_DB = 0.54, COMMERCIAL_MODERATE_DB = 1.25;

    public static final class Compatibility {
        public String words;
        public double distanceDb;
        public Target.Style a, b;
        /** Which part of the curve differs most between that pair: bass, low mids, presence or air. */
        public String mostDifferent = "";
        public double mostDifferentDb;
        /** How far apart the two genres start leaning away in the low end (Hz). */
        public double rollOffApartHz;
    }

    /** The widest-apart pair of active genres, in words. Null for a single genre. */
    public Compatibility compatibility(boolean commercial) {
        int[] a = active();
        if (a.length < 2) return null;
        Compatibility worst = null;
        for (int i = 0; i < a.length; i++) {
            for (int j = i + 1; j < a.length; j++) {
                Target.Style x = styles[a[i]], y = styles[a[j]];
                double d = distance(Target.curve(x, commercial), Target.curve(y, commercial));
                if (worst == null || d > worst.distanceDb) {
                    worst = new Compatibility();
                    worst.distanceDb = d; worst.a = x; worst.b = y;
                    double[] parts = {Math.abs(x.low - y.low), Math.abs(x.lowMid - y.lowMid), Math.abs(x.presence - y.presence), Math.abs(x.air - y.air)};
                    String[] names = {"bass", "low mids", "presence", "air"};
                    int k = 0;
                    for (int p = 1; p < 4; p++) if (parts[p] > parts[k]) k = p;
                    worst.mostDifferent = names[k];
                    worst.mostDifferentDb = parts[k];
                    worst.rollOffApartHz = Math.abs(x.subHz - y.subHz);
                }
            }
        }
        double ok = commercial ? COMMERCIAL_COMPATIBLE_DB : COMPATIBLE_DB, moderate = commercial ? COMMERCIAL_MODERATE_DB : MODERATE_DB;
        worst.words = worst.distanceDb <= ok ? "Compatible tonal targets"
                : worst.distanceDb <= moderate ? "Moderate tonal differences" : "Significant tonal differences: review blend";
        return worst;
    }

    // Words, presets and storage ------------------------------------------------------------------------

    /** "Country 70% + Rock 30%", with percentages that add up to 100. */
    public String label() {
        int[] pct = percents();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < styles.length; i++) {
            if (pct[i] == 0 && weights[i] == 0) continue;
            if (b.length() > 0) b.append(" + ");
            b.append(styles[i].label).append(' ').append(pct[i]).append('%');
        }
        return b.toString();
    }

    /** Whole percentages summing to 100 (largest remainder), for display only. */
    public int[] percents() {
        int[] p = new int[weights.length];
        double[] rest = new double[weights.length];
        int sum = 0;
        for (int i = 0; i < weights.length; i++) { double x = weights[i] * 100; p[i] = (int) Math.floor(x + 1e-9); rest[i] = x - p[i]; sum += p[i]; }
        while (sum < 100) {
            int best = 0;
            for (int i = 1; i < rest.length; i++) if (rest[i] > rest[best]) best = i;
            p[best]++; rest[best] = -1; sum++;
        }
        return p;
    }

    /** Where the target comes from, for the report. */
    public String source(boolean commercial) {
        int[] a = active();
        if (!commercial) return a.length == 1 ? "Standard genre curve" : "Weighted standard genre curves";
        List<String> backed = new ArrayList<>(), standard = new ArrayList<>();
        for (int i : a) (styles[i].surveyed() ? backed : standard).add(styles[i].label);
        if (a.length == 1) return backed.isEmpty() ? "Commercial mode, standard curve (no research-backed curve for this genre)" : "Commercial genre target (research-backed curve)";
        if (standard.isEmpty()) return "Commercial blend of research-backed curves";
        if (backed.isEmpty()) return "Commercial mode, weighted standard curves (none of these genres has a research-backed curve)";
        return "Mixed-source Commercial blend: research-backed curves for " + String.join(", ", backed) + "; standard curves for " + String.join(", ", standard);
    }

    /** Lines for the session notes. */
    public List<String> notes() {
        List<String> n = new ArrayList<>();
        n.add("Genre blend: " + label());
        if (!lowEndNote.isEmpty()) n.add(lowEndNote);
        return n;
    }

    /** The report block: blend, source, compatibility, low end, and whether references take over. */
    public String report(boolean commercial, boolean referencesOverride) {
        StringBuilder b = new StringBuilder("Genre blend: ").append(label()).append('\n');
        b.append("Primary genre: ").append(primary().label).append('\n');
        if (referencesOverride) {
            b.append("Target source: reference records (they replace the genre curves; the blend is not used for tone)\n");
            return b.toString();
        }
        b.append("Target source: ").append(source(commercial)).append('\n');
        Compatibility c = compatibility(commercial);
        if (c != null) b.append(String.format(Locale.US, "Compatibility: %s (%s and %s are %.2f dB apart; most in the %s, %.1f dB; bass roll-off %s)%n",
                c.words, c.a.label, c.b.label, c.distanceDb, c.mostDifferent, c.mostDifferentDb, c.rollOffApartHz < 1 ? "the same" : String.format(Locale.US, "%.0f Hz apart", c.rollOffApartHz)));
        if (isBlend()) b.append(effective(commercial)).append('\n');
        if (!lowEndNote.isEmpty()) b.append(lowEndNote).append('\n');
        return b.toString();
    }

    /** The blended target as the four offsets it amounts to, and its weighted low lean. */
    public String effective(boolean commercial) {
        double low = 0, lowMid = 0, presence = 0, air = 0, sub = 0;
        for (int i : active()) {
            Target.Style st = styles[i];
            double size = commercial && st.surveyed() ? 1.5 : 1, w = weights[i];
            low += w * size * st.low; lowMid += w * size * st.lowMid; presence += w * size * st.presence; air += w * size * st.air; sub += w * st.subHz;
        }
        return String.format(Locale.US, "Effective target: bass %+.2f, low mids %+.2f, presence %+.2f, air %+.2f dB on the shared base curve, leaning away below about %.0f Hz (one curve, one EQ pass)",
                low, lowMid, presence, air, sub);
    }

    /** Default weights: 100; 70/30; 60/25/15. */
    public static double[] defaults(int n) {
        switch (n) {
            case 1: return new double[]{1};
            case 2: return new double[]{0.7, 0.3};
            default: return new double[]{0.6, 0.25, 0.15};
        }
    }

    public enum Preset {
        EQUAL("Equal"), CROSSOVER("Crossover"), PRIMARY("Primary"), CUSTOM("Custom");
        public final String label;
        Preset(String label) { this.label = label; }
    }

    /** Weights for a quick preset. Custom keeps the given ones. */
    public static double[] preset(Preset p, int n, double[] current) {
        if (n == 1) return new double[]{1};
        switch (p) {
            case EQUAL: { double[] w = new double[n]; Arrays.fill(w, 1.0 / n); return w; }
            case CROSSOVER: return n == 2 ? new double[]{0.6, 0.4} : new double[]{0.45, 0.35, 0.2};
            case PRIMARY: return n == 2 ? new double[]{0.85, 0.15} : new double[]{0.75, 0.15, 0.1};
            default: return current.clone();
        }
    }

    /** Which preset these weights are, or CUSTOM. */
    public static Preset presetOf(double[] w) {
        for (Preset p : new Preset[]{Preset.EQUAL, Preset.CROSSOVER, Preset.PRIMARY}) {
            double[] q = preset(p, w.length, w);
            boolean same = true;
            for (int i = 0; i < w.length; i++) same &= Math.abs(q[i] - w[i]) < 0.005;
            if (same) return p;
        }
        return Preset.CUSTOM;
    }

    /**
     * Sets one weight and scales the others to fill the rest in their current proportions, so the
     * total stays 100%. If the others are all 0, they share the rest equally.
     */
    public static double[] adjust(double[] w, int index, double value) {
        if (Double.isNaN(value)) value = w[index];
        value = Math.max(0, Math.min(1, value));
        double[] out = w.clone();
        double others = 0;
        for (int i = 0; i < w.length; i++) if (i != index) others += w[i];
        out[index] = value;
        for (int i = 0; i < w.length; i++) {
            if (i == index) continue;
            out[i] = others > 0 ? w[i] / others * (1 - value) : (1 - value) / (w.length - 1);
        }
        return out;
    }

    /** For saving: "COUNTRY=0.7;ROCK=0.3". */
    public String store() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < styles.length; i++) b.append(i == 0 ? "" : ";").append(styles[i].name()).append('=').append(weights[i]);
        return b.toString();
    }

    /** The saved form back, or null if it is missing or damaged. */
    public static GenreBlend parse(String s) {
        if (s == null || s.isEmpty()) return null;
        try {
            String[] parts = s.split(";");
            List<Target.Style> st = new ArrayList<>();
            double[] w = new double[parts.length];
            for (int i = 0; i < parts.length; i++) {
                String[] kv = parts[i].split("=");
                st.add(Target.Style.valueOf(kv[0]));
                w[i] = Double.parseDouble(kv[1]);
            }
            return new GenreBlend(st, w);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
