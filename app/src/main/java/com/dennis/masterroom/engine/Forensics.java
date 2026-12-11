package com.dennis.masterroom.engine;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * v0.9.2 Audio Forensics Inspector. Diagnostic, read-only and non-destructive: it reads the audio and the tags its
 * file declares, and returns findings in sections, each with a plain-English meaning, a level (information, caution,
 * confirmed defect) and a measurement confidence. It never changes the audio, applies no correction (no EQ from
 * resonance findings), and is not used by the mastering chain, so mastered output is identical with or without it.
 *
 * It does NOT infer AI authorship, a generator, or the presence or absence of a watermark: audio measurements cannot
 * show any of those. It offers no way to remove, hide or alter provenance.
 *
 * Analysis is one bounded pass: a short-time Fourier transform of at most {@link #MAX_FRAMES} frames spread across
 * the song (both channels in one complex FFT), plus the existing level, hum/hiss and tone-behaviour measurements
 * ({@link Noise#find}, {@link Noise#behaviour}, {@link SourceInfo#usedBits}, {@link Distortion#flatPeaks}).
 */
public final class Forensics {
    public static final String LIMITS = "These measurements describe the audio and the tags the file declares. They cannot show who or what made the recording, "
            + "and no watermark can be confirmed or ruled out from them. Content credentials (C2PA) are detected if present but not cryptographically verified.";
    static final int MAX_FRAMES = 480;
    static final double[][] BANDS = {{20, 120}, {120, 500}, {500, 2000}, {2000, 6000}, {6000, Double.MAX_VALUE}};
    static final String[] BAND_NAMES = {"20–120 Hz", "120–500 Hz", "500 Hz–2 kHz", "2–6 kHz", "6 kHz–Nyquist"};

    public enum Level { INFO("Information"), CAUTION("Caution"), DEFECT("Confirmed defect");
        public final String label; Level(String l) { label = l; } }
    public enum Confidence { HIGH("high"), MEDIUM("medium"), LOW("low"), NONE("not applicable");
        public final String label; Confidence(String l) { label = l; } }

    /** One finding: a measurement, what it means, how sure, and whether it is a concern. */
    public static final class Item {
        public final String label, value, meaning; public final Level level; public final Confidence confidence;
        Item(String label, String value, String meaning, Level level, Confidence confidence) {
            this.label = label; this.value = value; this.meaning = meaning; this.level = level; this.confidence = confidence;
        }
    }
    public static final class Section {
        public final String title; public final List<Item> items = new ArrayList<>();
        Section(String t) { title = t; }
        Section add(String label, String value, String meaning, Level level, Confidence c) { items.add(new Item(label, value, meaning, level, c)); return this; }
        public Level worst() { Level w = Level.INFO; for (Item i : items) if (i.level.ordinal() > w.ordinal()) w = i.level; return w; }
    }
    /** A prominent narrow peak in the long-term spectrum, judged on several independent indicators. */
    public static final class Resonance {
        public double hz, prominenceDb, q, persistence, movementCents, f0;
        public boolean qLimited; public int sections, harmonicN;
        public String kind; public Confidence confidence; public final List<String> evidence = new ArrayList<>();
        public String line() {
            return String.format(Locale.US, "%.0f Hz +%.1f dB — %s (%s confidence)", hz, prominenceDb, kind.toLowerCase(Locale.US), confidence.label);
        }
    }
    /** Content Credentials: what the inspector could establish, never a verification. */
    public enum C2pa { NONE("No manifest detected"), UNSUPPORTED("Inspection not supported"), DETECTED("Manifest detected, not verified");
        public final String label; C2pa(String l) { label = l; } }
    public static final String MUSICAL = "Likely musical harmonic", RESONANCE = "Possible unwanted resonance",
            ANOMALY = "Persistent narrowband anomaly", INCONCLUSIVE = "Inconclusive";

    public static final class Report {
        public int rate, flatPeaks, usedBits, declaredBits = -1, declaredRate = -1, sectionsCount;
        /** Flat-topped runs at full scale (clipping) and at one level below full scale (possible earlier clipping). */
        public int fullScaleRuns, belowFullScaleRuns; public double flatLevelDb = Double.NaN;
        public String declaredFormat = "", declaredFrom = "";
        /** Highest frequency carrying meaningful musical content, and the highest at which any energy is detectable. */
        public double extentHz, extentBelowMusicDb = Double.NaN;
        public C2pa c2paState = C2pa.UNSUPPORTED; public String c2paDetail = "the original file was not available to inspect";
        public long nearFullScale, frames;
        public double seconds, peakDb, dcLeft, dcRight;
        /** Quiet-passage RMS: quietest 10 % of 50 ms blocks that are not digital silence. Not a noise floor. */
        public double quietPassageDb, silencePercent;
        /** Estimated background noise floor, NaN when the evidence is insufficient (see noiseFloorReason). */
        public double noiseFloorDb = Double.NaN; public String noiseFloorReason = "";
        public double cutoffHz; public String cutoffKind = ""; public Confidence cutoffConfidence = Confidence.LOW;
        public double ultrasonicDb = Double.NaN, ultrasonicRmsDb = Double.NaN, ultrasonicBandwidthHz, ultrasonicPersistence = Double.NaN;
        public String ultrasonicKind = "";
        public double correlation, msRatioDb, balanceDb, widthP10, widthP50, widthP90;
        public final double[] bandCorrelation = new double[5], bandMonoDb = new double[5], bandShareDb = new double[5];
        public double effectiveBits = Double.NaN; public String codesNote = "";
        public boolean mono, suno;
        public final List<Resonance> resonanceFindings = new ArrayList<>();
        /** Compact lines, one per resonance finding ("586 Hz +10.3 dB — likely musical harmonic (high confidence)"). */
        public final List<String> resonances = new ArrayList<>();
        public final Map<String, String> metadata = new LinkedHashMap<>();
        public String metadataNote = "", source = "";
        public final List<Section> sections = new ArrayList<>();
        /** The full report as text (Copy full report). */
        public String describe() {
            StringBuilder b = new StringBuilder("AUDIO FORENSICS INSPECTOR").append(source.isEmpty() ? "" : " — " + source).append('\n');
            b.append("Diagnostic and read-only: nothing here changes the audio or the master.\n");
            for (Section s : sections) {
                b.append('\n').append(s.title.toUpperCase(Locale.US)).append('\n');
                for (Item i : s.items) {
                    b.append("• ").append(i.label).append(": ").append(i.value);
                    b.append(" [").append(i.level.label).append(i.confidence == Confidence.NONE ? "" : ", " + i.confidence.label + " confidence").append("]\n");
                    if (!i.meaning.isEmpty()) b.append("  ").append(i.meaning).append('\n');
                }
            }
            b.append('\n').append(LIMITS).append('\n');
            return b.toString();
        }
    }

    private Forensics() {}

    public static Report inspect(Audio a, File source) { return inspect(a, source, null); }
    public static Report inspect(Audio a, File source, SourceInfo info) {
        Container c = null;
        if (source != null) try { c = Container.of(source); } catch (IOException e) { c = null; }
        return inspect(a, c, info);
    }

    /**
     * @param source the original file, for its tags; may be null
     * @param info what the decoder found in the container (declared bit depth, codec); may be null
     */
    public static Report inspect(Audio a, Container source, SourceInfo info) {
        Report r = new Report();
        r.rate = a.rate; r.frames = a.frames(); r.seconds = a.frames() / (double) a.rate;
        if (info != null && info.bits > 0) { r.declaredBits = info.bits; r.declaredFrom = "decoder"; r.declaredFormat = info.floating ? "float" : info.codec; }
        integrity(a, r);
        quiet(a, r);
        Stft s = Stft.of(a);
        Noise.Finding nf = a.frames() > a.rate ? Noise.find(a) : new Noise.Finding();
        if (s != null) {
            stereo(a, s, r);
            cutoff(s, r);
            ultrasonic(s, r);
            resonances(a, s, r);
            noiseFloor(a, s, r, nf);
        }
        resolution(a, r, info);
        if (source != null) readTags(source, r);
        build(r, nf, info);
        return r;
    }

    // ---- Short-time spectra (bounded) -------------------------------------------------------------------------

    static final class Stft {
        int size, bins, frames; double hz;
        float[][] mid;          // mid power per frame and bin
        double[] ltasMid, ltasL, ltasR, ltasCross, ltasSide, frameTotal, frameUltra, frameMid, frameSide;
        double[] bL = new double[5], bR = new double[5], bX = new double[5], bM = new double[5], bS = new double[5];
        int[] frameStart;
        double norm; // converts a one-sided bin power sum to mean square: 2 / (N * sum(w^2))

        static Stft of(Audio a) {
            Stft s = new Stft();
            s.size = a.rate > 60000 ? 8192 : 4096;
            if (a.frames() < s.size * 4) return null;
            s.bins = s.size / 2 + 1; s.hz = (double) a.rate / s.size;
            int avail = (a.frames() - s.size) / (s.size / 2) + 1;
            s.frames = Math.min(MAX_FRAMES, avail);
            double step = (double) (a.frames() - s.size) / Math.max(1, s.frames - 1);
            s.mid = new float[s.frames][s.bins];
            s.ltasMid = new double[s.bins]; s.ltasL = new double[s.bins]; s.ltasR = new double[s.bins]; s.ltasCross = new double[s.bins]; s.ltasSide = new double[s.bins];
            s.frameTotal = new double[s.frames]; s.frameUltra = new double[s.frames]; s.frameMid = new double[s.frames]; s.frameSide = new double[s.frames];
            s.frameStart = new int[s.frames];
            double[] w = new double[s.size], re = new double[s.size], im = new double[s.size]; double w2 = 0;
            for (int i = 0; i < s.size; i++) { w[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / s.size); w2 += w[i] * w[i]; }
            s.norm = 2.0 / (s.size * w2);
            Fft fft = new Fft(s.size);
            int[] band = new int[s.bins]; int ultraFrom = (int) Math.ceil(20000 / s.hz);
            for (int k = 0; k < s.bins; k++) { double f = k * s.hz; band[k] = -1; for (int b = 0; b < 5; b++) if (f >= BANDS[b][0] && f < BANDS[b][1]) band[k] = b; }
            for (int j = 0; j < s.frames; j++) {
                int st = (int) Math.round(j * step); s.frameStart[j] = st;
                for (int i = 0; i < s.size; i++) { re[i] = a.l[st + i] * w[i]; im[i] = a.r[st + i] * w[i]; }
                fft.forward(re, im);
                for (int k = 0; k < s.bins; k++) {
                    int m = (s.size - k) % s.size;
                    // Separate the two real channels from one complex FFT.
                    double lr = (re[k] + re[m]) / 2, li = (im[k] - im[m]) / 2, rr = (im[k] + im[m]) / 2, ri = -(re[k] - re[m]) / 2;
                    double pl = lr * lr + li * li, pr = rr * rr + ri * ri, x = lr * rr + li * ri;
                    double mr = (lr + rr) / 2, mi = (li + ri) / 2, sr = (lr - rr) / 2, si = (li - ri) / 2;
                    double pm = mr * mr + mi * mi, ps = sr * sr + si * si;
                    s.mid[j][k] = (float) pm;
                    s.ltasMid[k] += pm; s.ltasL[k] += pl; s.ltasR[k] += pr; s.ltasCross[k] += x; s.ltasSide[k] += ps;
                    if (k > 0) { s.frameTotal[j] += (pl + pr) / 2; s.frameMid[j] += pm; s.frameSide[j] += ps; if (k >= ultraFrom) s.frameUltra[j] += (pl + pr) / 2; }
                    int b = band[k]; if (b >= 0) { s.bL[b] += pl; s.bR[b] += pr; s.bX[b] += x; s.bM[b] += pm; s.bS[b] += ps; }
                }
            }
            return s;
        }
        double db(double pow) { return 10 * Math.log10(Math.max(1e-30, pow * norm)); }
    }

    // ---- Signal integrity ---------------------------------------------------------------------------------------

    private static void integrity(Audio a, Report r) {
        float top = 0; for (int i = 0; i < a.frames(); i++) top = Math.max(top, Math.max(Math.abs(a.l[i]), Math.abs(a.r[i])));
        r.fullScaleRuns = flatRuns(a.l, FULL_SCALE, 2f) + flatRuns(a.r, FULL_SCALE, 2f);
        if (top < FULL_SCALE && top >= 0.1f) {
            r.belowFullScaleRuns = flatRuns(a.l, top * 0.999f, top * 1.001f) + flatRuns(a.r, top * 0.999f, top * 1.001f);
            if (r.belowFullScaleRuns > 0) r.flatLevelDb = 20 * Math.log10(top);
        }
        r.flatPeaks = r.fullScaleRuns + r.belowFullScaleRuns;
        float near = (float) Math.pow(10, -0.1 / 20), peak = 0;
        double dl = 0, dr = 0;
        for (int i = 0; i < a.frames(); i++) {
            float x = Math.abs(a.l[i]), y = Math.abs(a.r[i]);
            if (x >= near) r.nearFullScale++;
            if (y >= near) r.nearFullScale++;
            peak = Math.max(peak, Math.max(x, y)); dl += a.l[i]; dr += a.r[i];
        }
        r.peakDb = 20 * Math.log10(Math.max(1e-9, peak));
        r.dcLeft = dl / Math.max(1, a.frames()); r.dcRight = dr / Math.max(1, a.frames());
    }

    /** −0.01 dBFS: a sample at or above this is at full scale. */
    static final float FULL_SCALE = 0.99885f;
    /**
     * Runs of three or more consecutive samples held at one value whose magnitude lies in [lo, hi]: the shape clipping
     * and hard clippers leave. Stricter than {@link Distortion#flatPeaks}, which also counts the rounded top of a tone.
     */
    static int flatRuns(float[] x, float lo, float hi) {
        int runs = 0, n = 1;
        for (int i = 1; i < x.length; i++) {
            float v = Math.abs(x[i]);
            if (v >= lo && v <= hi && Math.abs(x[i] - x[i - 1]) <= 1e-6f) n++;
            else { if (n >= 3) runs++; n = 1; }
        }
        return n >= 3 ? runs + 1 : runs;
    }

    // ---- Quiet passages and silence -----------------------------------------------------------------------------

    private static void quiet(Audio a, Report r) {
        int block = Math.max(1, a.rate / 20), n = a.frames() / block, silent = 0, k = 0;
        double[] lv = new double[Math.max(1, n)];
        for (int b = 0; b < n; b++) {
            double e = 0; boolean zero = true;
            for (int i = b * block; i < (b + 1) * block; i++) { e += a.l[i] * (double) a.l[i] + a.r[i] * (double) a.r[i]; if (a.l[i] != 0 || a.r[i] != 0) zero = false; }
            if (zero) { silent++; continue; }
            lv[k++] = 10 * Math.log10(Math.max(1e-20, e / (2.0 * block)));
        }
        r.silencePercent = n == 0 ? 0 : 100.0 * silent / n;
        r.quietPassageDb = k == 0 ? Double.NEGATIVE_INFINITY : sorted(lv, k)[Math.max(0, (int) (k * 0.1) - 1)];
    }
    private static double[] sorted(double[] x, int n) { double[] s = Arrays.copyOf(x, n); Arrays.sort(s); return s; }
    private static double pct(double[] sortedX, double p) { return sortedX.length == 0 ? Double.NaN : sortedX[Math.min(sortedX.length - 1, Math.max(0, (int) Math.round(p * (sortedX.length - 1))))]; }

    // ---- Stereo and phase ---------------------------------------------------------------------------------------

    private static void stereo(Audio a, Stft s, Report r) {
        double sl = 0, sr = 0, slr = 0, sm = 0, ss = 0;
        for (int i = 0; i < a.frames(); i++) {
            double x = a.l[i], y = a.r[i];
            sl += x * x; sr += y * y; slr += x * y; sm += (x + y) * (x + y) / 4; ss += (x - y) * (x - y) / 4;
        }
        r.correlation = sl > 0 && sr > 0 ? slr / Math.sqrt(sl * sr) : 1;
        r.msRatioDb = 10 * Math.log10(Math.max(1e-30, ss) / Math.max(1e-30, sm));
        r.balanceDb = 10 * Math.log10(Math.max(1e-30, sl) / Math.max(1e-30, sr));
        r.mono = ss <= 1e-9 * Math.max(1e-30, sm);
        double strongest = 0; for (int b = 0; b < 5; b++) strongest = Math.max(strongest, s.bL[b] + s.bR[b]);
        for (int b = 0; b < 5; b++) {
            r.bandCorrelation[b] = s.bL[b] > 0 && s.bR[b] > 0 ? s.bX[b] / Math.sqrt(s.bL[b] * s.bR[b]) : Double.NaN;
            double avg = (s.bL[b] + s.bR[b]) / 2;
            r.bandMonoDb[b] = avg > 0 ? 10 * Math.log10(Math.max(1e-30, s.bM[b]) / avg) : Double.NaN;
            r.bandShareDb[b] = strongest > 0 ? 10 * Math.log10(Math.max(1e-30, s.bL[b] + s.bR[b]) / strongest) : Double.NaN;
        }
        double[] wd = new double[s.frames]; int n = 0;
        double loud = pct(sorted(s.frameTotal, s.frames), 0.9);
        for (int j = 0; j < s.frames; j++) if (s.frameTotal[j] > loud * 1e-4 && s.frameMid[j] > 0) wd[n++] = 10 * Math.log10(Math.max(1e-30, s.frameSide[j]) / s.frameMid[j]);
        double[] w = sorted(wd, n);
        r.widthP10 = pct(w, 0.1); r.widthP50 = pct(w, 0.5); r.widthP90 = pct(w, 0.9);
    }

    // ---- Bandwidth and cutoff ----------------------------------------------------------------------------------

    /** Power density (dB) in 250 Hz bands of the average channel spectrum. */
    private static double[] bandsDb(double[] pl, double[] pr, Stft s, int nb, double width) {
        double[] d = new double[nb];
        for (int b = 0; b < nb; b++) {
            int k0 = (int) Math.ceil(b * width / s.hz), k1 = (int) Math.floor((b + 1) * width / s.hz); double e = 0; int c = 0;
            for (int k = Math.max(1, k0); k <= Math.min(s.bins - 1, k1); k++) { e += (pl[k] + pr[k]) / 2; c++; }
            d[b] = c == 0 ? -300 : 10 * Math.log10(Math.max(1e-30, e / c));
        }
        return d;
    }
    /**
     * Meaningful musical bandwidth versus the highest detectable energy. A wall (a drop of 25 dB or more within about
     * 1 kHz, to at least 45 dB below the music) is a cutoff even when faint energy (dither, noise, low-level
     * ultrasonic content) continues above it: that energy is reported as the detectable extent, separately.
     */
    private static void cutoff(Stft s, Report r) {
        double width = 250, nyq = r.rate / 2.0; int nb = (int) (nyq / width);
        double[] d = bandsDb(s.ltasL, s.ltasR, s, nb, width);
        double ref = 0; int c = 0; for (int b = (int) (1000 / width); b < (int) (4000 / width) && b < nb; b++) { ref += d[b]; c++; }
        ref = c == 0 ? -300 : ref / c;
        int extent = -1; for (int b = nb - 1; b >= 0; b--) if (d[b] > ref - 100) { extent = b; break; }
        r.extentHz = extent < 0 ? 0 : Math.min(nyq, (extent + 1) * width);
        int edge = -1; for (int b = nb - 1; b >= (int) (2000 / width); b--) if (d[b] > ref - 50) { edge = b; break; }
        // The steepest wall above 8 kHz.
        int wall = -1; double wallDrop = 0, after = 0;
        for (int b = (int) (8000 / width); b <= nb - 3; b++) {
            double x = 0, y = 0; int nx = 0, ny = 0;
            for (int i = Math.max(0, b - 4); i < b; i++) { x += d[i]; nx++; }
            for (int i = b + 1; i <= Math.min(nb - 1, b + 4); i++) { y += d[i]; ny++; }
            x /= nx; y /= ny;
            if (x - y > wallDrop && x >= ref - 55) { wallDrop = x - y; wall = b; after = y; }
        }
        double hf = -300; for (int b = (int) (10000 / width); b < nb; b++) hf = Math.max(hf, d[b]);
        if (wall >= 0 && wallDrop >= 25 && after <= ref - 45) {
            r.cutoffHz = wall * width + width / 2; r.cutoffKind = "Clearly defined bandwidth cutoff";
            double consistent = wallConsistency(s, r.cutoffHz);
            r.cutoffConfidence = consistent >= 0.7 && wallDrop >= 35 ? Confidence.HIGH : consistent >= 0.4 ? Confidence.MEDIUM : Confidence.LOW;
        } else if (edge < 0 || hf < ref - 50) {
            r.cutoffHz = edge < 0 ? 0 : (edge + 1) * width; r.cutoffKind = "Insufficient high-frequency musical content"; r.cutoffConfidence = Confidence.LOW;
        } else if ((edge + 1) * width >= nyq - 750) {
            r.cutoffHz = nyq; r.cutoffKind = "Content extends to the Nyquist limit"; r.cutoffConfidence = Confidence.HIGH;
        } else {
            r.cutoffHz = (edge + 1) * width;
            double fall = d[Math.max(0, edge - 16)] - d[edge];
            if (fall >= 12) { r.cutoffKind = "Gradual high-frequency roll-off"; r.cutoffConfidence = Confidence.MEDIUM; }
            else { r.cutoffKind = "Uncertain cutoff"; r.cutoffConfidence = Confidence.LOW; }
        }
        double above = -300; for (int b = (int) Math.ceil(r.cutoffHz / width) + 2; b < nb; b++) above = Math.max(above, d[b]);
        r.extentBelowMusicDb = above <= -300 ? Double.NaN : ref - above;
    }
    /** Share of signal frames that show the same wall (≥ 20 dB from 1 kHz below to 1 kHz above it). */
    private static double wallConsistency(Stft s, double hz) {
        int k = (int) Math.round(hz / s.hz), w = (int) Math.max(2, 1000 / s.hz), yes = 0, n = 0;
        if (k - w < 1 || k + w >= s.bins) return 0;
        double loud = pct(sorted(s.frameTotal, s.frames), 0.9);
        for (int j = 0; j < s.frames; j++) {
            if (s.frameTotal[j] <= loud * 1e-3) continue; n++;
            double below = 0, abv = 0; for (int i = 1; i <= w; i++) { below += s.mid[j][k - i]; abv += s.mid[j][k + i]; }
            if (10 * Math.log10(Math.max(1e-30, below) / Math.max(1e-30, abv)) >= 20) yes++;
        }
        return n == 0 ? 0 : yes / (double) n;
    }

    // ---- Ultrasonic --------------------------------------------------------------------------------------------

    private static void ultrasonic(Stft s, Report r) {
        double nyq = r.rate / 2.0;
        r.ultrasonicBandwidthHz = Math.max(0, nyq - 20000);
        if (r.ultrasonicBandwidthHz < 500) { r.ultrasonicKind = "Unavailable: the " + r.rate + " Hz sample rate leaves no usable band above 20 kHz"; return; }
        double tot = 0, ul = 0; for (int j = 0; j < s.frames; j++) { tot += s.frameTotal[j]; ul += s.frameUltra[j]; }
        r.ultrasonicDb = 10 * Math.log10(Math.max(1e-30, ul) / Math.max(1e-30, tot));
        r.ultrasonicRmsDb = 10 * Math.log10(Math.max(1e-30, ul / s.frames * s.norm));
        int sig = 0, on = 0; double[] u = new double[s.frames];
        for (int j = 0; j < s.frames; j++) { if (s.frameTotal[j] <= 0) continue; sig++; u[j] = s.frameUltra[j];
            if (s.frameUltra[j] * s.norm > 1e-11 && s.frameUltra[j] > s.frameTotal[j] * 1e-7) on++; }
        r.ultrasonicPersistence = sig == 0 ? 0 : on / (double) sig;
        double[] us = sorted(u, s.frames); double top = 0; for (int j = (int) (s.frames * 0.95); j < s.frames; j++) top += us[j];
        String band = r.ultrasonicBandwidthHz < 4000 ? String.format(Locale.US, " (bandwidth-limited: only 20–%.1f kHz exists at %d Hz)", nyq / 1000, r.rate) : "";
        if (ul * s.norm / s.frames < 1e-12) r.ultrasonicKind = "None measurable" + band;
        else if (r.ultrasonicPersistence >= 0.7) r.ultrasonicKind = "Persistent" + band;
        else if (ul > 0 && top / ul >= 0.5) r.ultrasonicKind = "Transient (concentrated in a few moments)" + band;
        else r.ultrasonicKind = "Intermittent" + band;
    }

    // ---- Resonance analysis -------------------------------------------------------------------------------------

    private static void resonances(Audio a, Stft s, Report r) {
        double[] p = s.ltasMid; List<double[]> cand = new ArrayList<>();
        int kHi = Math.min(s.bins - 2, (int) (12000 / s.hz));
        for (int k = Math.max(2, (int) (60 / s.hz)); k <= kHi; k++) {
            if (p[k] < p[k - 1] || p[k] < p[k + 1]) continue;
            double prom = prominence(p, k, s.bins);
            if (!Double.isNaN(prom) && prom >= 6) cand.add(new double[]{k, prom});
        }
        cand.sort((x, y) -> Double.compare(y[1], x[1]));
        List<Resonance> out = new ArrayList<>();
        for (double[] c : cand) {
            int k = (int) c[0]; boolean apart = true;
            for (Resonance o : out) if (Math.abs(Math.log(k * s.hz / o.hz)) < 0.06) apart = false; // ~1 semitone
            if (!apart) continue;
            Resonance x = new Resonance();
            double a1 = db(p[k - 1]), a2 = db(p[k]), a3 = db(p[k + 1]), den = a1 - 2 * a2 + a3, off = den == 0 ? 0 : 0.5 * (a1 - a3) / den;
            x.hz = (k + Math.max(-0.5, Math.min(0.5, off))) * s.hz; x.prominenceDb = c[1];
            qFactor(p, k, s, x);
            out.add(x);
            if (out.size() == 8) break;
        }
        if (out.isEmpty()) return;
        // Per-frame behaviour.
        double[] floorDb = new double[s.frames];
        double loud = pct(sorted(s.frameTotal, s.frames), 0.9);
        boolean[] signal = new boolean[s.frames]; int sig = 0;
        for (int j = 0; j < s.frames; j++) { signal[j] = s.frameTotal[j] > loud * 1e-4; if (signal[j]) sig++; floorDb[j] = 10 * Math.log10(Math.max(1e-30, s.frameMid[j])); }
        double[][] level = new double[out.size()][s.frames];
        combShare = new double[out.size()]; restPresence = new double[out.size()]; restComb = new double[out.size()];
        double[] sigTot = new double[s.frames]; int ns = 0; for (int j = 0; j < s.frames; j++) if (signal[j]) sigTot[ns++] = s.frameTotal[j];
        double quietTop = pct(sorted(sigTot, ns), 0.2);
        for (int c = 0; c < out.size(); c++) {
            Resonance x = out.get(c); int k = (int) Math.round(x.hz / s.hz), present = 0; int[] perQ = new int[4], sigQ = new int[4];
            List<Double> freqs = new ArrayList<>(); List<Integer> presentFrames = new ArrayList<>(), quietPresent = new ArrayList<>(); int quiet = 0;
            for (int j = 0; j < s.frames; j++) {
                float[] m = s.mid[j]; int kk = k; for (int d = -1; d <= 1; d++) if (m[k + d] > m[kk]) kk = k + d;
                level[c][j] = 10 * Math.log10(Math.max(1e-30, m[kk]));
                if (!signal[j]) continue;
                int q = Math.min(3, j * 4 / s.frames); sigQ[q]++;
                boolean rest = s.frameTotal[j] <= quietTop; if (rest) quiet++;
                double pr = prominence(m, kk, s.bins);
                if (!Double.isNaN(pr) && pr >= Math.min(6, x.prominenceDb / 2) && kk > 0 && kk < s.bins - 1 && m[kk] >= m[kk - 1] && m[kk] >= m[kk + 1]) {
                    present++; perQ[q]++; presentFrames.add(j); if (rest) quietPresent.add(j);
                    double b1 = Math.log(Math.max(1e-30, m[kk - 1])), b2 = Math.log(Math.max(1e-30, m[kk])), b3 = Math.log(Math.max(1e-30, m[kk + 1])), dd = b1 - 2 * b2 + b3;
                    freqs.add((kk + (dd == 0 ? 0 : Math.max(-0.5, Math.min(0.5, 0.5 * (b1 - b3) / dd)))) * s.hz);
                }
            }
            x.persistence = sig == 0 ? 0 : present / (double) sig;
            combShare[c] = combShare(s, x.hz, presentFrames);
            restPresence[c] = quiet == 0 ? 0 : quietPresent.size() / (double) quiet;
            restComb[c] = combShare(s, x.hz, quietPresent);
            for (int q = 0; q < 4; q++) if (sigQ[q] > 0 && perQ[q] >= 0.25 * sigQ[q]) x.sections++;
            if (freqs.size() >= 5) {
                double[] cents = new double[freqs.size()]; for (int i = 0; i < cents.length; i++) cents[i] = 1200 * Math.log(freqs.get(i) / x.hz) / Math.log(2);
                double[] cs = sorted(cents, cents.length); x.movementCents = (pct(cs, 0.9) - pct(cs, 0.1)) / 2;
            } else x.movementCents = Double.NaN;
        }
        harmonics(out);
        for (int c = 0; c < out.size(); c++) classify(a, out, c, level, floorDb, signal);
        r.resonanceFindings.addAll(out);
        for (Resonance x : out) r.resonances.add(x.line());
    }
    private static double[] combShare, restPresence, restComb;
    /**
     * Time-frequency harmonic test: in the frames where the peak sounds, is it one partial of a harmonic note? For a
     * fundamental f/n, the spectrum at the multiples k·f0 must stand well above the spectrum half-way between them
     * (comb contrast of 8 dB or more over at least five multiples). Broadband noise and fixed resonances show no comb.
     */
    private static double combShare(Stft s, double hz, List<Integer> frames) {
        if (frames.isEmpty()) return Double.NaN;
        int step = Math.max(1, frames.size() / 40), tested = 0, comb = 0;
        for (int fi = 0; fi < frames.size(); fi += step) {
            float[] m = s.mid[frames.get(fi)]; tested++;
            for (int n = 1; n <= 16; n++) {
                double f0 = hz / n; if (f0 < 55) break;
                if (f0 < 3 * s.hz) continue; // multiples and midpoints must be resolvable
                double on = 0, off = 0; int used = 0;
                for (int k = 1; k <= 12; k++) {
                    int b = (int) Math.round(k * f0 / s.hz), h = (int) Math.round((k + 0.5) * f0 / s.hz);
                    if (h >= s.bins - 2) break;
                    on += db(Math.max(m[b - 1], Math.max(m[b], m[b + 1]))); off += db(Math.max(m[h - 1], Math.max(m[h], m[h + 1]))); used++;
                }
                if (used >= 5 && (on - off) / used >= 8) { comb++; break; }
            }
        }
        return tested == 0 ? Double.NaN : comb / (double) tested;
    }
    private static double db(double v) { return 10 * Math.log10(Math.max(1e-30, v)); }
    /** dB of bin k above the median of the surrounding third-octave (NaN if the neighbourhood is too small). */
    private static double prominence(double[] p, int k, int bins) {
        int lo = Math.max(1, (int) (k / 1.12)), hi = Math.min(bins - 1, (int) (k * 1.12) + 1);
        if (hi - lo < 6) return Double.NaN;
        double[] around = Arrays.copyOfRange(p, lo, hi + 1); Arrays.sort(around);
        return db(p[k]) - db(around[around.length / 2]);
    }
    private static double prominence(float[] p, int k, int bins) {
        int lo = Math.max(1, (int) (k / 1.12)), hi = Math.min(bins - 1, (int) (k * 1.12) + 1);
        if (hi - lo < 6) return Double.NaN;
        float[] around = Arrays.copyOfRange(p, lo, hi + 1); Arrays.sort(around);
        return db(p[k]) - db(around[around.length / 2]);
    }
    /** −3 dB bandwidth of the long-term peak; Q = f / bandwidth. Limited by the analysis resolution when very narrow. */
    private static void qFactor(double[] p, int k, Stft s, Resonance x) {
        double half = p[k] / 2; double left = k, right = k;
        for (int i = k; i > 1; i--) if (p[i - 1] < half) { left = i - 1 + (p[i - 1] < p[i] ? (half - p[i - 1]) / (p[i] - p[i - 1]) : 0); break; }
        for (int i = k; i < s.bins - 2; i++) if (p[i + 1] < half) { right = i + (p[i] > p[i + 1] ? (p[i] - half) / (p[i] - p[i + 1]) : 0); break; }
        double bw = Math.max(right - left, 0) * s.hz, res = 1.44 * s.hz; // Hann main lobe at −3 dB
        x.qLimited = bw <= 1.6 * res;
        x.q = x.hz / Math.max(bw, res);
    }
    /** Harmonic relationships: a candidate fundamental that places at least three peaks on whole-number multiples (1.5 %). */
    private static void harmonics(List<Resonance> out) {
        double bestF0 = 0; int bestCount = 0;
        for (Resonance base : out) for (int n = 1; n <= 16; n++) {
            double f0 = base.hz / n; if (f0 < 40) break;
            int count = 0; for (Resonance o : out) if (onSeries(o.hz, f0)) count++;
            // Prefer the highest fundamental explaining the most peaks (avoids sub-harmonic coincidences).
            if (count > bestCount || (count == bestCount && f0 > bestF0)) { bestCount = count; bestF0 = f0; }
        }
        if (bestCount < 3) return;
        for (Resonance o : out) if (onSeries(o.hz, bestF0)) { o.f0 = bestF0; o.harmonicN = (int) Math.rint(o.hz / bestF0); }
    }
    /** On a whole-number multiple of f0 (up to 24): within 1.5 % and within a tenth of the harmonic spacing. */
    private static boolean onSeries(double hz, double f0) {
        double m = hz / f0, h = Math.rint(m);
        return h >= 1 && h <= 24 && Math.abs(m - h) <= 0.1 && Math.abs(m - h) / h <= 0.015;
    }
    private static double corr(double[] a, double[] b, boolean[] use) {
        double ma = 0, mb = 0; int n = 0; for (int i = 0; i < a.length; i++) if (use[i]) { ma += a[i]; mb += b[i]; n++; }
        if (n < 8) return Double.NaN; ma /= n; mb /= n;
        double sab = 0, saa = 0, sbb = 0; for (int i = 0; i < a.length; i++) if (use[i]) { double x = a[i] - ma, y = b[i] - mb; sab += x * y; saa += x * x; sbb += y * y; }
        return saa > 0 && sbb > 0 ? sab / Math.sqrt(saa * sbb) : Double.NaN;
    }
    private static void classify(Audio a, List<Resonance> out, int c, double[][] level, double[] floorDb, boolean[] signal) {
        Resonance x = out.get(c); double musical = 0, anomaly = 0, fixedRes = 0; List<String> ev = x.evidence;
        // 1. Harmonic membership, and whether the series members rise and fall together (same notes).
        if (x.f0 > 0) {
            musical += 2; ev.add(String.format(Locale.US, "harmonic %d of %.1f Hz (%d related peaks)", x.harmonicN, x.f0, (int) out.stream().filter(o -> o.f0 == x.f0).count()));
            double co = 0; int n = 0; for (int d = 0; d < out.size(); d++) if (d != c && out.get(d).f0 == x.f0) { double v = corr(level[c], level[d], signal); if (!Double.isNaN(v)) { co += v; n++; } }
            if (n > 0 && co / n >= 0.4) { musical += 1; ev.add(String.format(Locale.US, "rises and falls with the related peaks (r = %.2f)", co / n)); }
            if (Noise.cents(x.f0) <= 20) { musical += 0.5; ev.add("its fundamental lies near a musical pitch"); }
        } else if (!Double.isNaN(combShare[c]) && combShare[c] >= 0.5) {
            musical += 2; ev.add(String.format(Locale.US, "where it sounds, it is one partial of a harmonic note (%.0f%% of those moments)", 100 * combShare[c]));
        } else { anomaly += 0.5; fixedRes += 1; ev.add("not part of a harmonic series"); }
        if (x.f0 > 0 && !Double.isNaN(combShare[c]) && combShare[c] >= 0.5) musical += 0.5;
        // 2. Behaviour over time (existing tone-behaviour measurement): gaps, level following the music, pitch spread.
        Noise.Behaviour b = Noise.behaviour(x.hz, a);
        if (b.presentInGaps()) { anomaly += 2; ev.add(String.format(Locale.US, "continues when the music drops away (%.0f dB in the quiet moments)", b.gapShareDb)); }
        else if (b.absentInGaps()) { musical += 1; fixedRes += 0.5; ev.add("stops when the music stops"); }
        if (!Double.isNaN(b.followsMusic) && b.followsMusic >= 0.5) { musical += 0.5; fixedRes += 0.5; ev.add(String.format(Locale.US, "level follows the music (r = %.2f)", b.followsMusic)); }
        else if (!Double.isNaN(b.followsMusic) && b.followsMusic < 0.1) { anomaly += 1; ev.add("level does not follow the music"); }
        // 3. Frequency movement (notes and vibrato move; interference and fixed resonances do not).
        if (!Double.isNaN(x.movementCents)) {
            if (x.movementCents >= 12) { musical += 1; ev.add(String.format(Locale.US, "frequency moves (±%.0f cents), as notes and vibrato do", x.movementCents)); }
            else if (x.movementCents <= 3) { anomaly += 0.5; fixedRes += 0.5; ev.add(String.format(Locale.US, "frequency fixed (±%.1f cents)", x.movementCents)); }
        }
        // 4. Persistence across the song's sections.
        if (x.persistence >= 0.8 && x.sections == 4) { anomaly += 1; fixedRes += 1; ev.add(String.format(Locale.US, "present in %.0f%% of the song, in all four quarters", 100 * x.persistence)); }
        else if (x.sections <= 2) { musical += 0.5; ev.add(String.format(Locale.US, "present in only %d of 4 quarters (%.0f%% of the song)", x.sections, 100 * x.persistence)); }
        else ev.add(String.format(Locale.US, "present in %.0f%% of the song, %d of 4 quarters", 100 * x.persistence, x.sections));
        // 5. Bandwidth (Q) and local prominence.
        if (x.qLimited) { anomaly += 0.5; ev.add(String.format(Locale.US, "very narrow (Q ≥ %.0f, at the analysis resolution)", x.q)); }
        else if (x.q >= 3 && x.q <= 40) { fixedRes += 0.5; ev.add(String.format(Locale.US, "Q about %.0f", x.q)); }
        else ev.add(String.format(Locale.US, "Q about %.0f", x.q));
        if (Noise.mains(x.hz)) { anomaly += 1; ev.add("at a mains-hum frequency"); }
        // 6. A fixed resonance can sit on a harmonic: a series member far more persistent than the rest of its series,
        //    present in every quarter at a fixed frequency, or sounding mostly outside notes, is not cleared as music.
        boolean coincide = false;
        if (x.f0 > 0 || (!Double.isNaN(combShare[c]) && combShare[c] >= 0.5)) {
            // Present in the quietest moments of the song without a harmonic note around it: the peak sounds on its own.
            boolean alone = restPresence[c] >= 0.5 && !Double.isNaN(restComb[c]) && restComb[c] < 0.3;
            List<Double> ps = new ArrayList<>(); for (Resonance o : out) if (o != x && x.f0 > 0 && o.f0 == x.f0) ps.add(o.persistence);
            ps.sort(null); double med = ps.isEmpty() ? x.persistence : ps.get(ps.size() / 2);
            boolean fixed = Double.isNaN(x.movementCents) || x.movementCents <= 6;
            boolean outlier = x.persistence - med >= 0.3 && x.sections == 4 && fixed;
            if (alone || outlier) {
                coincide = true; musical -= 2; fixedRes += 2;
                ev.add(alone ? String.format(Locale.US, "it also sounds in %.0f%% of the quietest moments with no harmonic note around it: may be a fixed resonance coinciding with a harmonic", 100 * restPresence[c])
                        : String.format(Locale.US, "more persistent than the rest of its series (%.0f%% against %.0f%%): may be a fixed resonance coinciding with a harmonic", 100 * x.persistence, 100 * med));
            }
        }
        // Decide. Confidence needs both a clear margin and no indicator pointing the other way.
        if (anomaly >= 3 && b.presentInGaps()) {
            x.kind = ANOMALY;
            int against = (x.f0 > 0 ? 1 : 0) + (!Double.isNaN(x.movementCents) && x.movementCents >= 12 ? 1 : 0) + (!Double.isNaN(b.followsMusic) && b.followsMusic >= 0.5 ? 1 : 0);
            x.confidence = confidence(anomaly - musical, against);
        } else if (musical >= 3 && anomaly <= 1.5 && !coincide) {
            x.kind = MUSICAL;
            int against = (x.persistence >= 0.8 && x.sections == 4 ? 1 : 0) + (Noise.mains(x.hz) ? 1 : 0)
                    + (Double.isNaN(combShare[c]) || combShare[c] < 0.5 ? 1 : 0) // a series in the long-term spectrum alone is not enough for high
                    + (x.hz > 8000 ? 1 : 0); // above 8 kHz, percussion and cymbal peaks make comb evidence weaker
            x.confidence = confidence(musical - Math.max(anomaly, fixedRes), against);
        } else if ((x.f0 == 0 || coincide) && fixedRes >= 2 && musical < 2 && !b.presentInGaps()) {
            x.kind = RESONANCE;
            int against = (coincide ? 1 : 0) + (x.sections < 4 ? 1 : 0) + (x.prominenceDb < 8 ? 1 : 0);
            x.confidence = confidence(fixedRes - musical - 0.5, against) == Confidence.HIGH ? Confidence.MEDIUM : confidence(fixedRes - musical - 0.5, against);
        } else if (anomaly >= 3) { x.kind = ANOMALY; x.confidence = Confidence.LOW; }
        else { x.kind = INCONCLUSIVE; x.confidence = Confidence.LOW; }
        if (coincide && !x.kind.equals(RESONANCE)) ev.add("a coinciding resonance cannot be ruled out");
        if (System.getenv("FORENSICS_DEBUG") != null) ev.add(String.format(Locale.US, "[comb %.2f, rest %.2f/%.2f, persistence %.2f, quarters %d]", combShare[c], restPresence[c], restComb[c], x.persistence, x.sections));
    }
    /** High needs a margin of 2.5 and nothing against; medium a margin of 1.5 and at most one indicator against. */
    private static Confidence confidence(double margin, int against) {
        if (margin >= 2.5 && against == 0) return Confidence.HIGH;
        if (margin >= 1.5 && against <= 1) return Confidence.MEDIUM;
        return Confidence.LOW;
    }

    // ---- Noise -------------------------------------------------------------------------------------------------

    private static void noiseFloor(Audio a, Stft s, Report r, Noise.Finding nf) {
        // Quiet frames of the analysis: their consistency and spectral flatness decide whether a floor can be named.
        double[] t = new double[s.frames]; int n = 0; for (int j = 0; j < s.frames; j++) if (s.frameTotal[j] > 0) t[n++] = 10 * Math.log10(s.frameTotal[j] * s.norm);
        if (n < 20) { r.noiseFloorReason = "too little audio"; return; }
        double[] st = sorted(t, n), loudDb = {pct(st, 0.5)};
        double q10 = pct(st, 0.10), q02 = pct(st, 0.02);
        if (loudDb[0] - q10 < 20) { r.noiseFloorReason = "no passages quiet enough (the quietest moments are within 20 dB of the typical level)"; return; }
        int k = 0; double flat = 0, lvl = 0; double[] ql = new double[n];
        for (int j = 0; j < s.frames; j++) {
            if (s.frameTotal[j] <= 0) continue; double d = 10 * Math.log10(s.frameTotal[j] * s.norm); if (d > q10) continue;
            flat += flatness(s.mid[j], (int) (200 / s.hz), Math.min(s.bins - 1, (int) (16000 / s.hz))); ql[k++] = d;
        }
        flat /= Math.max(1, k); double[] qs = sorted(ql, k);
        double spread = pct(qs, 0.9) - pct(qs, 0.1);
        boolean measured = nf.measured && nf.quietSeconds >= 1.0;
        if (!measured) { r.noiseFloorReason = "not enough quiet moments to separate noise from music"; return; }
        if (spread > 6) { r.noiseFloorReason = String.format(Locale.US, "the quiet moments differ by %.0f dB, so they are music, fades or tails rather than one steady background", spread); return; }
        if (flat < 0.25) { r.noiseFloorReason = String.format(Locale.US, "the quiet moments are tonal (spectral flatness %.2f), so they are quiet music rather than noise", flat); return; }
        r.noiseFloorDb = pct(qs, 0.5);
        r.noiseFloorReason = String.format(Locale.US, "steady broadband background: %d quiet moments within %.0f dB of each other, flatness %.2f", k, spread, flat);
    }
    private static double flatness(float[] p, int k0, int k1) {
        double lg = 0, ar = 0; int n = 0; for (int k = Math.max(1, k0); k <= k1; k++) { double v = Math.max(1e-30, p[k]); lg += Math.log(v); ar += v; n++; }
        return n == 0 || ar <= 0 ? 0 : Math.exp(lg / n) / (ar / n);
    }

    // ---- Resolution --------------------------------------------------------------------------------------------

    private static void resolution(Audio a, Report r, SourceInfo info) {
        r.usedBits = SourceInfo.usedBits(a);
        if (r.usedBits == 16 || r.usedBits == 24) {
            double scale = r.usedBits == 16 ? 32768.0 : 8388608.0; int range = 512; int[] h = new int[2 * range]; long used = 0;
            for (int i = 0; i < a.frames(); i++) {
                long c = Math.round(a.l[i] * scale), d = Math.round(a.r[i] * scale);
                if (c > -range && c < range) { h[(int) c + range]++; used++; }
                if (d > -range && d < range) { h[(int) d + range]++; used++; }
            }
            if (used >= 20000) {
                int g = 0; int codes = 0, nz = 0; for (int c = 0; c < 2 * range; c++) if (h[c] > 0) { codes++; g = gcd(g, Math.abs(c - range)); if (c != range) nz++; }
                int span = 0; for (int c = 0; c < 2 * range; c++) if (h[c] > 0) span = Math.max(span, Math.abs(c - range));
                if (g > 1 && nz > 20) r.codesNote = "Small samples use only every " + g + "th code: consistent with a gain change or a lower resolution padded into this format.";
                else if (span > 64 && codes < 0.5 * (2 * Math.min(span, range))) r.codesNote = String.format(Locale.US, "Only %d of the %d small codes are used: consistent with a gain change after quantisation, or sparse quiet content.", codes, 2 * Math.min(span, range));
            }
        }
        if (!Double.isNaN(r.noiseFloorDb)) {
            double dr = -3.01 - r.noiseFloorDb; // full-scale sine (RMS −3 dB) to the background
            r.effectiveBits = Math.min(r.usedBits >= 32 ? 32 : r.usedBits, Math.max(1, (dr - 1.76) / 6.02));
        }
    }
    private static int gcd(int a, int b) { while (b != 0) { int t = a % b; a = b; b = t; } return a; }

    // ---- Presentation -------------------------------------------------------------------------------------------

    private static String f1(double v) { return String.format(Locale.US, "%.1f", v); }
    private static void build(Report r, Noise.Finding nf, SourceInfo info) {
        r.sections.clear();
        // Signal integrity.
        Section si = new Section("Signal integrity");
        double fsSec = r.fullScaleRuns / Math.max(1e-9, r.seconds), belowSec = r.belowFullScaleRuns / Math.max(1e-9, r.seconds);
        Level clipL; String clipM; Confidence clipC = Confidence.HIGH;
        if (r.fullScaleRuns == 0) { clipL = Level.INFO; clipM = "No flat-topped runs at full scale: no sign of clipping at 0 dBFS."; }
        else if (fsSec >= 2) { clipL = Level.DEFECT; clipM = "Repeated flat tops at full scale: this file is clipped."; }
        else if (fsSec >= 0.2) { clipL = Level.CAUTION; clipM = "Some flat tops at full scale: clipping in places."; clipC = Confidence.MEDIUM; }
        else { clipL = Level.INFO; clipM = "A few flat tops at full scale: too few to call clipping."; clipC = Confidence.MEDIUM; }
        si.add("Full-scale clipping", String.format(Locale.US, "%d flat-topped runs at 0 dBFS (%.2f per second); %d samples within 0.1 dB of full scale; peak %s dBFS",
                r.fullScaleRuns, fsSec, r.nearFullScale, f1(r.peakDb)), clipM, clipL, clipC);
        if (r.belowFullScaleRuns > 0) {
            boolean many = belowSec >= 0.2;
            si.add("Flattened peaks below full scale", String.format(Locale.US, "%d flat-topped runs held at %.2f dBFS (%.2f per second)", r.belowFullScaleRuns, r.flatLevelDb, belowSec),
                    many ? "The peaks are cut flat at one level below 0 dBFS. This can be earlier clipping followed by a gain reduction, or a hard clipper or limiter; it cannot be confirmed as clipping from the file alone."
                         : "A few flat tops below full scale; not evidence of clipping.",
                    many ? Level.CAUTION : Level.INFO, many ? Confidence.MEDIUM : Confidence.LOW);
        }
        double dc = Math.max(Math.abs(r.dcLeft), Math.abs(r.dcRight));
        si.add("DC offset", String.format(Locale.US, "left %.5f, right %.5f", r.dcLeft, r.dcRight), dc > 0.002 ? "A measurable DC offset: harmless for listening, but it reduces headroom slightly." : "Negligible.",
                dc > 0.002 ? Level.CAUTION : Level.INFO, Confidence.HIGH);
        si.add("Length and format", String.format(Locale.US, "%.1f s at %d Hz", r.seconds, r.rate), "", Level.INFO, Confidence.NONE);
        r.sections.add(si);
        // Frequency and bandwidth.
        Section fb = new Section("Frequency and bandwidth");
        String cm = r.cutoffKind.startsWith("Clearly") ? "A sharp upper limit. It is common after lossy encoding, low-pass filtering or resampling, and in some production chains; on its own it does not prove any of these, or how the audio was made."
                : r.cutoffKind.startsWith("Gradual") ? "The top end fades out gradually, as in many recordings and mixes. Not a defect."
                : r.cutoffKind.startsWith("Content extends") ? "High-frequency content reaches the top of what this sample rate can hold."
                : r.cutoffKind.startsWith("Insufficient") ? "There is too little high-frequency music to tell whether the bandwidth was limited."
                : "The upper limit could not be judged reliably.";
        fb.add("Musical bandwidth", r.cutoffKind + (r.cutoffHz > 0 ? String.format(Locale.US, " at about %.1f kHz (Nyquist %.1f kHz)", r.cutoffHz / 1000, r.rate / 2000.0) : ""), cm, Level.INFO, r.cutoffConfidence);
        fb.add("Maximum detectable extent", String.format(Locale.US, "energy detectable to %.1f kHz", r.extentHz / 1000)
                        + (!Double.isNaN(r.extentBelowMusicDb) && r.extentHz > r.cutoffHz + 500 ? String.format(Locale.US, "; above the musical bandwidth it is about %.0f dB below the music", r.extentBelowMusicDb) : ""),
                r.extentHz > r.cutoffHz + 500 ? "Faint energy above the musical bandwidth (noise, dither or low-level ultrasonic content) is reported here and does not change the bandwidth above." : "",
                Level.INFO, Confidence.MEDIUM);
        fb.add("Ultrasonic (above 20 kHz)", Double.isNaN(r.ultrasonicDb) ? r.ultrasonicKind
                        : String.format(Locale.US, "%s; %.1f dB of the total energy, %.1f dBFS RMS; available band %.1f kHz", r.ultrasonicKind, r.ultrasonicDb, r.ultrasonicRmsDb, r.ultrasonicBandwidthHz / 1000),
                "Ultrasonic energy is not a defect, is not removed, and is not evidence of watermarking or of how the audio was made.", Level.INFO,
                Double.isNaN(r.ultrasonicDb) ? Confidence.NONE : r.ultrasonicBandwidthHz < 4000 ? Confidence.LOW : Confidence.MEDIUM);
        r.sections.add(fb);
        // Resonance analysis.
        Section ra = new Section("Resonance analysis");
        if (r.resonanceFindings.isEmpty()) ra.add("Narrow peaks", "none 6 dB above their surroundings (60 Hz–12 kHz)", "", Level.INFO, Confidence.MEDIUM);
        for (Resonance x : r.resonanceFindings) {
            Level l = x.kind.equals(ANOMALY) && x.confidence != Confidence.LOW ? Level.CAUTION : x.kind.equals(RESONANCE) && x.confidence != Confidence.LOW ? Level.CAUTION : Level.INFO;
            String m = x.kind.equals(MUSICAL) ? "Part of the music's own harmonic structure; not a fault." : x.kind.equals(ANOMALY) ? "A steady narrow tone that does not behave like the music (interference, whine or hum); worth listening for."
                    : x.kind.equals(RESONANCE) ? "A fixed peak excited by the music; it may be a room, instrument or processing resonance, or simply the arrangement. Listen before treating."
                    : "The indicators disagree; no conclusion.";
            ra.add(String.format(Locale.US, "%.0f Hz, +%.1f dB", x.hz, x.prominenceDb), x.kind + ": " + String.join("; ", x.evidence), m, l, x.confidence);
        }
        ra.add("Correction", "none applied", "These are diagnostic findings only; Master Room applies no EQ because of them.", Level.INFO, Confidence.NONE);
        r.sections.add(ra);
        // Noise.
        Section na = new Section("Noise analysis");
        na.add("Quiet-passage RMS level", Double.isInfinite(r.quietPassageDb) ? "no audio" : f1(r.quietPassageDb) + " dBFS (quietest 10% of 50 ms blocks with signal)",
                "The level of the quietest moments. They may be quiet music, so this is not a noise floor.", Level.INFO, Confidence.HIGH);
        na.add("Digital silence", String.format(Locale.US, "%.1f%% of the file", r.silencePercent), r.silencePercent > 0 ? "Exact zeros, e.g. a clean start or end." : "", Level.INFO, Confidence.HIGH);
        na.add("Estimated background noise floor", Double.isNaN(r.noiseFloorDb) ? "Insufficient evidence" : f1(r.noiseFloorDb) + " dBFS RMS",
                Double.isNaN(r.noiseFloorDb) ? "No reliable value: " + r.noiseFloorReason + "." : "Measured from " + r.noiseFloorReason + ".", Level.INFO, Double.isNaN(r.noiseFloorDb) ? Confidence.NONE : Confidence.MEDIUM);
        if (nf.measured || nf.found()) {
            na.add("Hiss", nf.hiss ? String.format(Locale.US, "present, %.0f dBFS", nf.hissDb) : "none found", nf.hiss ? "Broadband high-frequency noise that continues through the quiet moments." : "",
                    nf.hiss ? Level.CAUTION : Level.INFO, nf.measured ? Confidence.MEDIUM : Confidence.LOW);
            List<String> hum = new ArrayList<>(), whine = new ArrayList<>();
            for (double t : nf.tonesHz) (Noise.mains(t) ? hum : whine).add(String.format(Locale.US, "%.0f Hz", t));
            // "None found" is only as good as the quietest moments: in a dense mix, low-level hum can hide under the music.
            boolean quietEnough = r.quietPassageDb <= -60;
            String hidden = quietEnough ? "" : String.format(Locale.US, "None found, but the quietest moments are at %.0f dBFS, so steady tones more than about 10 dB below that could be hidden by the music.", r.quietPassageDb);
            na.add("Electrical hum", hum.isEmpty() ? "none found" : String.join(", ", hum), hum.isEmpty() ? hidden : "Steady mains-related tones present in the quiet moments.",
                    hum.isEmpty() ? Level.INFO : Level.DEFECT, hum.isEmpty() && !quietEnough ? Confidence.LOW : Confidence.MEDIUM);
            na.add("Tonal whine", whine.isEmpty() ? "none found" : String.join(", ", whine), whine.isEmpty() ? hidden : "Steady tones present when the music stops.",
                    whine.isEmpty() ? Level.INFO : Level.CAUTION, whine.isEmpty() && !quietEnough ? Confidence.LOW : Confidence.MEDIUM);
        } else na.add("Hiss, hum and whine", "cannot be judged", "Too few quiet moments to separate steady noise from the music.", Level.INFO, Confidence.NONE);
        r.sections.add(na);
        // Stereo and phase.
        Section sp = new Section("Stereo and phase");
        if (r.mono) sp.add("Image", "mono (both channels identical)", "A mono presentation. Not a defect: common for vintage, acoustic and traditional recordings.", Level.INFO, Confidence.HIGH);
        Level corrL = r.correlation < -0.3 ? Level.DEFECT : r.correlation < 0 ? Level.CAUTION : Level.INFO;
        sp.add("Left/right correlation", String.format(Locale.US, "%.2f", r.correlation), r.correlation < 0 ? "Negative: much of the signal is out of phase between the channels and will cancel in mono." : "Positive: the channels sum safely.", corrL, Confidence.HIGH);
        sp.add("Mid/side energy", r.mono ? "no side signal" : String.format(Locale.US, "side %.1f dB relative to mid", r.msRatioDb), "How wide the mix is overall. Narrow imaging is a choice, not a defect.", Level.INFO, Confidence.HIGH);
        sp.add("Left/right balance", String.format(Locale.US, "%+.1f dB (left minus right)", r.balanceDb), Math.abs(r.balanceDb) > 3 ? "One side is noticeably louder." : "Balanced.", Math.abs(r.balanceDb) > 6 ? Level.CAUTION : Level.INFO, Confidence.HIGH);
        StringBuilder bands = new StringBuilder(); Level bandL = Level.INFO; String bandM = "The channels agree in every band.";
        for (int b = 0; b < 5; b++) {
            if (Double.isNaN(r.bandCorrelation[b])) continue;
            bands.append(b == 0 ? "" : "; ").append(BAND_NAMES[b]).append(String.format(Locale.US, " r %.2f, mono %+.1f dB", r.bandCorrelation[b], r.bandMonoDb[b]));
            boolean matters = r.bandShareDb[b] > -40;
            if (matters && r.bandMonoDb[b] < -10) { bandL = Level.DEFECT; bandM = BAND_NAMES[b] + " cancels heavily when summed to mono."; }
            else if (matters && r.bandMonoDb[b] < -6 && bandL == Level.INFO) { bandL = Level.CAUTION; bandM = BAND_NAMES[b] + " loses level when summed to mono (possible phase cancellation)."; }
        }
        sp.add("By frequency", bands.toString(), bandM + " 'mono' is the level change when both channels are summed: 0 dB identical, about −3 dB unrelated, far below that cancelling.", bandL, Confidence.MEDIUM);
        double lf = r.bandMonoDb[0];
        sp.add("Low-frequency mono compatibility", Double.isNaN(lf) ? "no low-frequency content" : String.format(Locale.US, "20–120 Hz correlation %.2f, mono %+.1f dB", r.bandCorrelation[0], lf),
                Double.isNaN(lf) ? "" : lf >= -1.5 ? "Bass is essentially mono: safe on mono and club systems." : lf >= -4 ? "Some stereo bass; it holds up in mono." : "Wide or out-of-phase bass: it may thin out in mono.",
                !Double.isNaN(lf) && lf < -6 && r.bandShareDb[0] > -40 ? Level.CAUTION : Level.INFO, Confidence.MEDIUM);
        sp.add("Width over time", Double.isNaN(r.widthP50) ? "not measured" : String.format(Locale.US, "side/mid median %.1f dB, range %.1f to %.1f dB (10th–90th percentile)", r.widthP50, r.widthP10, r.widthP90),
                "How much the stereo width changes through the song.", Level.INFO, Confidence.MEDIUM);
        r.sections.add(sp);
        // Resolution and format.
        Section rf = new Section("Resolution and format");
        rf.add("Declared container bit depth", r.declaredBits > 0 ? r.declaredBits + "-bit" + (r.declaredFormat.isEmpty() ? "" : " " + r.declaredFormat)
                        + (r.declaredRate > 0 ? String.format(Locale.US, ", %d Hz", r.declaredRate) : "") + " (from the " + r.declaredFrom + ")"
                        : r.declaredFormat.isEmpty() ? "not known (the original file's header was not available)" : r.declaredFormat,
                "What the original file says it holds.", Level.INFO, Confidence.NONE);
        rf.add("Observed sample quantisation", r.usedBits >= 32 ? "not on a 16- or 24-bit grid (float or processed)" : "every sample on the " + r.usedBits + "-bit grid",
                r.declaredBits > 16 && r.usedBits == 16 ? "The extra container bits are empty: the audio is 16-bit." : r.codesNote, r.declaredBits > 16 && r.usedBits == 16 ? Level.CAUTION : Level.INFO, Confidence.HIGH);
        rf.add("Estimated effective resolution", Double.isNaN(r.effectiveBits) ? "cannot be estimated" : String.format(Locale.US, "about %.0f bits (background %.0f dB below full scale)", r.effectiveBits, -3.01 - r.noiseFloorDb),
                (Double.isNaN(r.effectiveBits) ? "No reliable noise floor to measure against. " : "") + "Dither, gain changes, resampling and earlier processing all affect this; a 24-bit container does not by itself mean 24-bit source detail.",
                Level.INFO, Double.isNaN(r.effectiveBits) ? Confidence.NONE : Confidence.LOW);
        r.sections.add(rf);
        // Metadata and provenance.
        Section mp = new Section("Metadata and provenance");
        mp.add("Declared metadata (as found, not verified)", r.metadata.isEmpty() ? "none found" + r.metadataNote : r.metadata.toString(),
                r.suno ? "Includes Suno metadata. Declared tags are what the file says; they are not checked." : "Declared tags are what the file says; they are not checked.", Level.INFO, Confidence.NONE);
        mp.add("Independently measured", String.format(Locale.US, "%d Hz, %s; peak %s dBFS; %s", r.rate, r.usedBits >= 32 ? "float or processed samples" : r.usedBits + "-bit samples", f1(r.peakDb), r.cutoffKind.toLowerCase(Locale.US)),
                (r.declaredBits > 0 && r.usedBits < 32 && r.usedBits != r.declaredBits ? "The measured resolution differs from the declared bit depth. " : "")
                        + (r.declaredRate > 0 && r.declaredRate != r.rate ? String.format(Locale.US, "The file declares %d Hz; this audio is %d Hz. ", r.declaredRate, r.rate) : "")
                        + "These come from the audio itself.", Level.INFO, Confidence.HIGH);
        mp.add("Cryptographic provenance (C2PA)", r.c2paState.label + ": " + r.c2paDetail,
                r.c2paState == C2pa.DETECTED ? "Content Credentials appear to be embedded. Master Room does not verify them, so neither their signer nor their claims are confirmed."
                        : r.c2paState == C2pa.NONE ? "No Content Credentials were found where this format carries them. Their absence says nothing about how the audio was made."
                        : "Master Room could not check this file for Content Credentials. Not needed for mastering.", Level.INFO, Confidence.NONE);
        r.sections.add(mp);
        r.sectionsCount = r.sections.size();
    }

    /** Source versus takes (e.g. Clean, Preserve), side by side on the measurements that can differ. */
    public static Section compare(Map<String, Report> reports) {
        Section s = new Section("Comparison");
        StringBuilder names = new StringBuilder(); for (String n : reports.keySet()) names.append(names.length() == 0 ? "" : " | ").append(n);
        String[] labels = {"Peak (dBFS)", "Flat-topped runs", "Quiet-passage RMS (dBFS)", "Bandwidth (kHz)", "Correlation", "Side/mid (dB)", "Bass mono (dB)", "Ultrasonic share (dB)", "Narrow anomalies"};
        for (int i = 0; i < labels.length; i++) {
            StringBuilder v = new StringBuilder();
            for (Report r : reports.values()) {
                String x;
                switch (i) {
                    case 0: x = f1(r.peakDb); break; case 1: x = String.valueOf(r.flatPeaks); break; case 2: x = f1(r.quietPassageDb); break;
                    case 3: x = f1(r.cutoffHz / 1000); break; case 4: x = String.format(Locale.US, "%.2f", r.correlation); break; case 5: x = r.mono ? "mono" : f1(r.msRatioDb); break;
                    case 6: x = Double.isNaN(r.bandMonoDb[0]) ? "–" : f1(r.bandMonoDb[0]); break; case 7: x = Double.isNaN(r.ultrasonicDb) ? "–" : f1(r.ultrasonicDb); break;
                    default: x = String.valueOf(r.resonanceFindings.stream().filter(z -> z.kind.equals(ANOMALY)).count());
                }
                v.append(v.length() == 0 ? "" : " | ").append(x);
            }
            s.add(labels[i], v.toString(), i == 0 ? "Columns: " + names : "", Level.INFO, Confidence.NONE);
        }
        return s;
    }

    // ---- Declared tags (read-only) -------------------------------------------------------------------------------

    /**
     * The original file's bytes that tag and header reading need: the first 4 MB and the last 2 MB, plus the total
     * length. WAV chunks and FLAC/ID3 metadata that fall in those regions are read; anything in between is unknown.
     */
    public static final class Container {
        public static final int HEAD = 4 << 20, TAIL = 2 << 20;
        final byte[] head, tail; final long length; final String kind;
        public Container(byte[] head, byte[] tail, long length, String name) {
            this.head = head; this.tail = tail == null ? new byte[0] : tail; this.length = length;
            String n = name == null ? "" : name.toLowerCase(Locale.US);
            boolean riff = head.length >= 12 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F' && head[8] == 'W' && head[9] == 'A' && head[10] == 'V' && head[11] == 'E';
            boolean flac = head.length >= 4 && head[0] == 'f' && head[1] == 'L' && head[2] == 'a' && head[3] == 'C';
            boolean id3 = head.length >= 10 && head[0] == 'I' && head[1] == 'D' && head[2] == '3';
            kind = riff ? "wav" : flac ? "flac" : id3 || n.endsWith(".mp3") ? "mp3" : "other";
        }
        public static Container of(File f) throws IOException {
            long len = f.length();
            byte[] head = new byte[(int) Math.min(len, HEAD)], tail = new byte[(int) Math.max(0, Math.min(TAIL, len - head.length))];
            try (java.io.RandomAccessFile in = new java.io.RandomAccessFile(f, "r")) {
                in.readFully(head);
                if (tail.length > 0) { in.seek(len - tail.length); in.readFully(tail); }
            }
            return new Container(head, tail, len, f.getName());
        }
        /** Byte at an absolute position, or −1 when it lies outside the head and tail. */
        int at(long p) {
            if (p >= 0 && p < head.length) return head[(int) p] & 255;
            long t = p - (length - tail.length);
            return t >= 0 && t < tail.length && p < length ? tail[(int) t] & 255 : -1;
        }
        boolean has(long p, int n) { for (long i = p; i < p + n; i++) if (at(i) < 0) return false; return true; }
        byte[] bytes(long p, int n) { byte[] b = new byte[n]; for (int i = 0; i < n; i++) b[i] = (byte) at(p + i); return b; }
        long le32(long p) { return at(p) | (long) at(p + 1) << 8 | (long) at(p + 2) << 16 | (long) at(p + 3) << 24; }
        int le16(long p) { return at(p) | at(p + 1) << 8; }
    }

    static void readTags(File f, Report r) {
        try { readTags(Container.of(f), r); } catch (IOException e) { r.metadataNote = " (tags could not be read: " + e.getMessage() + ")"; }
    }

    /** Header facts, declared tags and Content Credentials presence from the original file. Read-only. */
    static void readTags(Container c, Report r) {
        try {
            switch (c.kind) {
                case "wav": wav(c, r); break;
                case "flac": flac(c, r); break;
                case "mp3": mp3(c, r); break;
                default:
                    r.metadataNote = " (tags in this format are not read)";
                    r.c2paState = C2pa.UNSUPPORTED; r.c2paDetail = "Content Credentials inspection is not supported for this file type";
            }
        } catch (RuntimeException e) {
            r.metadataNote = " (tags could not be read: " + e.getMessage() + ")";
            r.c2paState = C2pa.UNSUPPORTED; r.c2paDetail = "the file's structure could not be read";
        }
        for (Map.Entry<String, String> e : r.metadata.entrySet())
            if ((e.getKey() + " " + e.getValue()).toLowerCase(Locale.US).contains("suno")) r.suno = true;
    }

    private static void wav(Container c, Report r) {
        boolean complete = true, found = false;
        for (long p = 12; p + 8 <= c.length; ) {
            if (!c.has(p, 8)) { complete = false; break; }
            String id = new String(c.bytes(p, 4), StandardCharsets.US_ASCII);
            long size = c.le32(p + 4);
            if (id.equals("fmt ") && c.has(p + 8, 16)) {
                int tag = c.le16(p + 8), bits = c.le16(p + 22);
                r.declaredRate = (int) c.le32(p + 12);
                if (tag == 0xFFFE && size >= 26 && c.has(p + 8, 26)) { int valid = c.le16(p + 26); tag = c.le16(p + 32); if (valid > 0) bits = valid; }
                r.declaredBits = bits; r.declaredFormat = tag == 3 ? "IEEE float" : tag == 1 ? "PCM integer" : "format " + tag; r.declaredFrom = "WAV header";
            } else if (id.equals("LIST") && c.has(p + 8, 4) && new String(c.bytes(p + 8, 4), StandardCharsets.US_ASCII).equals("INFO") && size < (1 << 20)) {
                for (long q = p + 12; q + 8 <= p + 8 + size; ) {
                    if (!c.has(q, 8)) break;
                    String key = new String(c.bytes(q, 4), StandardCharsets.US_ASCII); int len = (int) c.le32(q + 4);
                    if (len < 0 || !c.has(q + 8, len)) break;
                    r.metadata.put(key, new String(c.bytes(q + 8, len), StandardCharsets.UTF_8).replace("\u0000", "").trim());
                    q += 8 + len + (len & 1);
                }
            } else if (id.equalsIgnoreCase("C2PA")) found = true;
            p += 8 + size + (size & 1);
        }
        c2paResult(r, found, complete, "WAV chunks");
    }

    private static void flac(Container c, Report r) {
        boolean complete = false, found = false;
        for (long p = 4; c.has(p, 4); ) {
            int h = c.at(p), type = h & 127; long len = (long) c.at(p + 1) << 16 | c.at(p + 2) << 8 | c.at(p + 3);
            if (!c.has(p + 4, (int) Math.min(len, 1 << 20))) break;
            if (type == 0 && len >= 18) {
                long sr = (long) c.at(p + 14) << 12 | c.at(p + 15) << 4 | c.at(p + 16) >> 4;
                int bps = ((c.at(p + 16) & 1) << 4 | c.at(p + 17) >> 4) + 1;
                r.declaredRate = (int) sr; r.declaredBits = bps; r.declaredFormat = "FLAC"; r.declaredFrom = "FLAC STREAMINFO";
            } else if (type == 4) {
                long q = p + 4, vl = c.le32(q); String vendor = new String(c.bytes(q + 4, (int) vl), StandardCharsets.UTF_8);
                if (!vendor.isEmpty()) r.metadata.put("encoder (vendor)", vendor);
                q += 4 + vl; long n = c.le32(q); q += 4;
                for (long i = 0; i < n && q + 4 <= p + 4 + len; i++) {
                    int l = (int) c.le32(q); String kv = new String(c.bytes(q + 4, l), StandardCharsets.UTF_8); q += 4 + l;
                    int eq = kv.indexOf('='); if (eq > 0) r.metadata.put(kv.substring(0, eq).toUpperCase(Locale.US), kv.substring(eq + 1));
                }
            } else if (type == 2 && len >= 4) {
                String app = new String(c.bytes(p + 4, 4), StandardCharsets.US_ASCII).toLowerCase(Locale.US);
                byte[] body = c.bytes(p + 4, (int) Math.min(len, 1 << 16));
                if (app.contains("c2pa") || contains(body, "c2pa") || contains(body, "jumb")) found = true;
            }
            p += 4 + len;
            if ((h & 128) != 0) { complete = true; break; }
        }
        c2paResult(r, found, complete, "FLAC metadata blocks");
    }

    private static void mp3(Container c, Report r) {
        r.declaredFormat = "MP3 (lossy: no fixed bit depth)"; r.declaredFrom = "file type";
        if (!(c.at(0) == 'I' && c.at(1) == 'D' && c.at(2) == '3')) { c2paResult(r, false, true, "ID3 tag (none present)"); return; }
        int size = (c.at(6) & 127) << 21 | (c.at(7) & 127) << 14 | (c.at(8) & 127) << 7 | (c.at(9) & 127), major = c.at(3);
        if (!c.has(0, 10 + size)) { c2paResult(r, false, false, "ID3 tag"); return; }
        byte[] b = c.bytes(0, 10 + size); boolean found = false;
        for (int p = 10; p + 10 <= b.length; ) {
            String id = new String(b, p, 4, StandardCharsets.US_ASCII);
            if (id.charAt(0) == 0) break;
            int len = major >= 4 ? (b[p + 4] & 127) << 21 | (b[p + 5] & 127) << 14 | (b[p + 6] & 127) << 7 | (b[p + 7] & 127) : (int) be32(b, p + 4);
            if (len <= 0 || p + 10 + len > b.length) break;
            if (id.startsWith("T") || id.equals("COMM")) {
                int enc = b[p + 10];
                java.nio.charset.Charset cs = enc == 1 ? StandardCharsets.UTF_16 : enc == 2 ? StandardCharsets.UTF_16BE : enc == 3 ? StandardCharsets.UTF_8 : StandardCharsets.ISO_8859_1;
                int from = p + 11 + (id.equals("COMM") ? 3 : 0);
                r.metadata.put(id, new String(b, from, p + 10 + len - from, cs).replace("\u0000", " ").trim());
            } else if (id.equals("GEOB") && contains(Arrays.copyOfRange(b, p + 10, Math.min(b.length, p + 10 + Math.min(len, 256))), "application/x-c2pa-manifest-store")) found = true;
            p += 10 + len;
        }
        c2paResult(r, found, true, "ID3 frames");
    }

    private static void c2paResult(Report r, boolean found, boolean complete, String where) {
        if (found) { r.c2paState = C2pa.DETECTED; r.c2paDetail = "a manifest is present in the " + where + "; Master Room cannot verify it"; }
        else if (complete) { r.c2paState = C2pa.NONE; r.c2paDetail = "none in the " + where; }
        else { r.c2paState = C2pa.UNSUPPORTED; r.c2paDetail = "the " + where + " could not all be read (part of the file lies outside what was inspected)"; }
    }

    private static boolean contains(byte[] b, String s) {
        byte[] n = s.getBytes(StandardCharsets.US_ASCII);
        outer: for (int i = 0; i + n.length <= b.length; i++) { for (int j = 0; j < n.length; j++) if (b[i + j] != n[j]) continue outer; return true; }
        return false;
    }
    private static long be32(byte[] b, int p) { return (b[p] & 255L) << 24 | (b[p + 1] & 255L) << 16 | (b[p + 2] & 255L) << 8 | (b[p + 3] & 255L); }
}
