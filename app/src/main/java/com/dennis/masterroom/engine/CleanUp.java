package com.dennis.masterroom.engine;

import java.util.Arrays;

/**
 * Fixes two things an EQ cannot, because they move: narrow resonances that ring for a
 * moment, and the fizzy swirl generated music often has in the top end.
 *
 * Each short frame is compared with its neighbours in pitch and in time. A band that
 * jumps well above what is normal for this song, and stays there, is turned down only
 * while it rings. A top-end speck that stands alone in time is eased back to its
 * surroundings. Anything sudden in the whole top end is a hit, and is left alone.
 */
final class CleanUp {
    static final class Outcome {
        /** resonancePercent: share of the song's duration (all analysis frames) with a cut deeper than 0.5 dB in any band.
         *  Before v0.9.4 the numerator counted every frame but the denominator only loud ones, so it could pass 100%.
         *  resonanceBandFramePercent: share of band-frames cut (how much of the spectrum-time area was touched). */
        double resonanceMaxDb, resonancePercent, resonanceBandFramePercent, swirlMaxDb, swirlPercent;
        /** v0.9.4: share of would-be resonance frames left alone because the peak belonged to a harmonic series, and bands
         *  dropped because the behaviour did not recur often enough to be a fixed resonance. */
        double resonanceHarmonicPercent; int resonanceBandsDropped, resonanceBandsKept;
        /** v0.9.3: how strongly the song shows isolated top-end specks (0 = like natural music, 1 = clear swirl). */
        double swirlEvidence, swirlConfidence;
    }

    /** v0.9.3 regression switch: -Dmasterroom.legacyRestoration=true restores the v0.9.2 behaviour exactly. */
    static final boolean LEGACY = Boolean.getBoolean("masterroom.legacyRestoration");
    /** Comparison switches for tests: reproduce one earlier stage while keeping the rest current. */
    static final boolean LEGACY_NOISE = LEGACY || Boolean.getBoolean("masterroom.legacyNoise");
    static final boolean LEGACY_RESONANCE = LEGACY || Boolean.getBoolean("masterroom.legacyResonance");
    /**
     * v0.9.4: the resonance-control restoration stage is off by default. It has been shown to alter legitimate musical
     * content and has not been shown to remove genuine ringing reliably (see ResonanceChecks). The implementation is kept
     * for development and optional use: -Dmasterroom.resonanceControl=true or Engineer.Options.resonanceControl. Legacy
     * comparison modes keep it on so they reproduce their releases exactly.
     */
    static final boolean RESONANCE_DEFAULT = LEGACY_RESONANCE || Boolean.getBoolean("masterroom.resonanceControl");

    // v0.9.3 swirl restraint. Specks are judged only where they could be heard, only when the song as a whole shows
    // far more of them than natural recordings do, and cuts move smoothly so a steady sound is never modulated.
    static final double SPECK_ON = 6.3, SPECK_HOLD = 3.2;          // 8 dB to start a cut, 5 dB to keep it (hysteresis)
    static final double AUDIBLE_DB = -25;                           // ignore bins further below the frame's top-end level
    static final double ATTACK_DB_PER_FRAME = 2.0, RELEASE_S = 0.05; // smooth gain: limited attack, 50 ms release
    // Gate set above every natural recording measured (highest 0.0148, a lossy-decoded file); see RestorationChecks.
    // No test material has yet shown the swirl stage removing a defined artefact, so it stays out of natural music.
    static final double EVIDENCE_NATURAL = 0.02, EVIDENCE_CLEAR = 0.05;
    // A natural transient (cymbal, breath, pick) lifts many neighbouring bins at once; a speck lifts one or two.
    static final int NARROW_BINS = 8;                                // look +-8 bins (about +-190 Hz at 48 kHz)
    static final double NARROW_SHARE = 0.25;                         // at most a quarter of them may also stand out

    private static final double LOW_HZ = 250, HIGH_HZ = 14000, BANDS_PER_OCTAVE = 6;
    private static final double SWIRL_FROM_HZ = 7000, SWIRL_TO_HZ = 16000;
    private static final int SPAN = 7;

    private CleanUp() {}

    /** Works in place, so a long song needs no second copy of itself. */
    static Audio apply(Audio in, Outcome out) { return apply(in, out, true); }

    /** A voice on its own is all narrow peaks by nature, so its stem skips the resonance half. */
    static Audio apply(Audio in, Outcome out, boolean resonances) { return apply(in, out, resonances, true); }

    /** v0.9.4: either half can be left out (test controls). With both off the audio is returned untouched. */
    static Audio apply(Audio in, Outcome out, boolean resonances, boolean swirl) {
        if (!resonances && !swirl) return in;
        int n = in.frames(), rate = in.rate;
        float[] mid = in.l, side = in.r;
        for (int i = 0; i < n; i++) {
            float l = mid[i], r = side[i];
            mid[i] = (l + r) * 0.5f;
            side[i] = (l - r) * 0.5f;
        }
        int size = rate > 60000 ? 4096 : 2048, hop = size / 4, frames = (n + size) / hop + 1;
        double[] window = new double[size];
        for (int i = 0; i < size; i++) window[i] = Math.sin(Math.PI * (i + 0.5) / size);
        Fft fft = new Fft(size);
        double hz = (double) rate / size;

        int bandCount = (int) Math.floor(Target.log2(HIGH_HZ / LOW_HZ) * BANDS_PER_OCTAVE) + 1;
        double[] centre = new double[bandCount];
        int[] from = new int[bandCount], to = new int[bandCount];
        for (int b = 0; b < bandCount; b++) {
            centre[b] = LOW_HZ * Math.pow(2, b / BANDS_PER_OCTAVE);
            from[b] = Math.max(1, (int) Math.round(centre[b] / Math.pow(2, 1 / (2 * BANDS_PER_OCTAVE)) / hz));
            to[b] = Math.max(from[b], (int) Math.round(centre[b] * Math.pow(2, 1 / (2 * BANDS_PER_OCTAVE)) / hz));
        }

        float[][] cut = resonances ? resonance(mid, side, window, fft, frames, hop, rate, from, to, centre, out) : null;
        double[] gainDb = new double[size / 2 + 1];
        float[] outMid = new float[size], outSide = new float[size];

        int first = (int) Math.ceil(SWIRL_FROM_HZ / hz), last = Math.min(size / 2 - 2, (int) Math.floor(Math.min(SWIRL_TO_HZ, rate * 0.45) / hz));
        double confidence = 1;
        if (!LEGACY && swirl) {
            out.swirlEvidence = swirlEvidence(mid, side, window, fft, frames, hop, first, last);
            confidence = Math.max(0, Math.min(1, (out.swirlEvidence - EVIDENCE_NATURAL) / (EVIDENCE_CLEAR - EVIDENCE_NATURAL)));
            out.swirlConfidence = confidence;
        }
        boolean[] speck = new boolean[size / 2 + 1];
        double[] env = new double[size / 2 + 1];
        double release = Math.exp(-(double) hop / (RELEASE_S * rate));
        double[][] re = new double[SPAN][size], im = new double[SPAN][size];
        float[][] power = new float[SPAN][size / 2 + 1];
        double[] top = new double[SPAN];
        double[] line = new double[SPAN], cuts = new double[size / 2 + 1];
        int swirlFrames = 0, loudFrames = 0;
        double swirlMax = 0;
        for (int t = 0; t < frames + SPAN / 2; t++) {
            if (t % 256 == 0) Engineer.checkStop();
            int slot = t % SPAN;
            if (t < frames) {
                load(mid, side, window, t * hop - size, re[slot], im[slot]);
                fft.forward(re[slot], im[slot]);
                top[slot] = spread(re[slot], im[slot], power[slot], first, last, size);
            } else {
                Arrays.fill(re[slot], 0); Arrays.fill(im[slot], 0); Arrays.fill(power[slot], 0); top[slot] = 0;
            }
            int now = t - SPAN / 2;
            if (now < 0) continue;
            int at = now % SPAN;
            Arrays.fill(gainDb, 0);
            if (cut != null) shapeResonance(cut[now], centre, hz, gainDb);

            for (int i = 0; i < SPAN; i++) line[i] = top[i];
            Arrays.sort(line);
            boolean hit = top[at] > 2.5 * Math.max(1e-12, line[SPAN / 2]);
            Arrays.fill(cuts, 0);
            boolean any = false;
            if (!swirl) {
                // swirl half switched off for testing: resonance cuts only
            } else if (!LEGACY) {
                if (top[at] > 1e-9) loudFrames++;
                double peak = restrained(power, at, first, last, hit, confidence, speck, env, release, cuts, line, gainDb);
                if (peak > 0.5) swirlFrames++;
                swirlMax = Math.max(swirlMax, peak);
            } else if (!hit) {
                for (int k = first; k <= last; k++) {
                    for (int i = 0; i < SPAN; i++) line[i] = power[i][k];
                    Arrays.sort(line);
                    double ratio = power[at][k] / Math.max(1e-14, line[SPAN / 2]);
                    if (ratio > 4) {
                        cuts[k] = Math.min(4, 0.6 * (10 * Math.log10(ratio) - 6));
                        any = true;
                    }
                }
            }
            if (LEGACY && top[at] > 1e-9) loudFrames++;
            if (LEGACY && any) {
                swirlFrames++;
                for (int k = first; k <= last; k++) {
                    double c = Math.max(cuts[k], Math.max(cuts[k - 1], cuts[k + 1]) * 0.5);
                    gainDb[k] -= c;
                    swirlMax = Math.max(swirlMax, c);
                }
            }
            write(re[at], im[at], gainDb, window, fft, outMid, outSide);
            // These samples are finished, and no frame still to come will read them.
            int start = now * hop - size;
            for (int i = 0; i < hop; i++) {
                int p = start + i;
                if (p >= 0 && p < n) { mid[p] = outMid[i]; side[p] = outSide[i]; }
            }
            System.arraycopy(outMid, hop, outMid, 0, size - hop);
            System.arraycopy(outSide, hop, outSide, 0, size - hop);
            Arrays.fill(outMid, size - hop, size, 0);
            Arrays.fill(outSide, size - hop, size, 0);
        }
        out.swirlMaxDb = swirlMax;
        out.swirlPercent = 100.0 * swirlFrames / Math.max(1, loudFrames);
        for (int i = 0; i < n; i++) {
            float m = mid[i], d = side[i];
            mid[i] = m + d;
            side[i] = m - d;
        }
        return in;
    }

    /** One frame of the v0.9.3 swirl decision. Returns the largest cut applied in this frame (dB). */
    private static double restrained(float[][] power, int at, int first, int last, boolean hit, double confidence,
                                     boolean[] speck, double[] env, double release, double[] wanted, double[] line, double[] gainDb) {
        double mean = 0;
        for (int k = first; k <= last; k++) mean += power[at][k];
        mean /= (last - first + 1);
        double audible = mean * Math.pow(10, AUDIBLE_DB / 10);
        for (int k = first; k <= last; k++) {
            wanted[k] = 0;
            if (hit || confidence <= 0 || power[at][k] < audible) { speck[k] = false; continue; }
            for (int i = 0; i < SPAN; i++) line[i] = power[i][k];
            Arrays.sort(line);
            double med = Math.max(1e-14, line[SPAN / 2]);
            double ratio = power[at][k] / med;
            speck[k] = speck[k] ? ratio > SPECK_HOLD : ratio > SPECK_ON;
            wanted[k] = speck[k] ? Math.min(4, 0.6 * (10 * Math.log10(ratio) - 6)) * confidence : 0;
        }
        for (int k = first; k <= last; k++) {
            if (wanted[k] <= 0) continue;
            int c = 0, m = 0;
            for (int j = Math.max(first, k - NARROW_BINS); j <= Math.min(last, k + NARROW_BINS); j++) { if (j == k) continue; m++; if (speck[j]) c++; }
            if (c > NARROW_SHARE * m) line[0] = -1; else line[0] = 0;   // marker: wide
            if (line[0] < 0) wanted[k] = -wanted[k];                     // keep the sign to undo after the scan
        }
        for (int k = first; k <= last; k++) if (wanted[k] < 0) wanted[k] = 0;
        // A steady peak (a held note, a tone) and the bins around it are never cut: cutting beside it modulates it.
        for (int k = first; k <= last; k++) {
            if (power[at][k] > 2 * power[at][k - 1] && power[at][k] > 2 * power[at][k + 1]) {
                for (int i = 0; i < SPAN; i++) line[i] = power[i][k];
                Arrays.sort(line);
                if (line[0] > 0.5 * line[SPAN - 1]) for (int j = Math.max(first, k - 2); j <= Math.min(last, k + 2); j++) wanted[j] = 0;
            }
        }
        double peak = 0;
        for (int k = first; k <= last; k++) {
            double w = Math.max(wanted[k], Math.max(wanted[k - 1], wanted[k + 1]) * 0.5);
            double e = env[k];
            e = w > e ? Math.min(w, e + ATTACK_DB_PER_FRAME) : Math.max(w, e * release);
            env[k] = e < 0.02 ? 0 : e;
            gainDb[k] -= env[k];
            peak = Math.max(peak, env[k]);
        }
        return peak;
    }

    /** Share of audible top-end cells (outside hits) standing well above their own 7-frame median: the statistic
     *  the clean-up acts on, measured over the whole song before anything is changed. */
    private static double swirlEvidence(float[] mid, float[] side, double[] window, Fft fft, int frames, int hop, int first, int last) {
        int size = window.length;
        double[] re = new double[size], im = new double[size], line = new double[SPAN], tl = new double[SPAN];
        float[][] p = new float[SPAN][size / 2 + 1];
        double[] tot = new double[SPAN];
        boolean[] out = new boolean[size / 2 + 1];
        long cells = 0, specks = 0;
        for (int t = 0; t < frames; t++) {
            if (t % 256 == 0) Engineer.checkStop();
            int s = t % SPAN;
            load(mid, side, window, t * hop - size, re, im);
            fft.forward(re, im);
            tot[s] = spread(re, im, p[s], first, last, size);
            if (t < SPAN - 1) continue;
            int at = (t - SPAN / 2) % SPAN;
            System.arraycopy(tot, 0, tl, 0, SPAN);
            Arrays.sort(tl);
            if (tot[at] < 1e-9 || tot[at] > 2.5 * Math.max(1e-12, tl[SPAN / 2])) continue;   // silent, or a hit
            double audible = tot[at] / (last - first + 1) * Math.pow(10, AUDIBLE_DB / 10);
            for (int k = first; k <= last; k++) {
                out[k] = false;
                if (p[at][k] < audible) continue;
                cells++;
                for (int i = 0; i < SPAN; i++) line[i] = p[i][k];
                Arrays.sort(line);
                out[k] = p[at][k] > SPECK_ON * Math.max(1e-14, line[SPAN / 2]);
            }
            for (int k = first; k <= last; k++) {
                if (!out[k]) continue;
                int c = 0, m = 0;
                for (int j = Math.max(first, k - NARROW_BINS); j <= Math.min(last, k + NARROW_BINS); j++) { if (j == k) continue; m++; if (out[j]) c++; }
                if (c <= NARROW_SHARE * m) specks++;
            }
        }
        return cells == 0 ? 0 : (double) specks / cells;
    }

    private static void load(float[] mid, float[] side, double[] window, int start, double[] re, double[] im) {
        int n = mid.length;
        for (int i = 0; i < window.length; i++) {
            int p = start + i;
            boolean in = p >= 0 && p < n;
            re[i] = in ? mid[p] * window[i] : 0;
            im[i] = in ? side[p] * window[i] : 0;
        }
    }

    /** Power of mid and side at each bin, slightly smoothed. Returns the top-end total. */
    private static double spread(double[] re, double[] im, float[] power, int first, int last, int size) {
        for (int k = first - 2; k <= last + 2; k++) {
            int m = size - k;
            power[k] = (float) ((re[k] * re[k] + im[k] * im[k] + re[m] * re[m] + im[m] * im[m]) * 0.5);
        }
        double total = 0, before = power[first - 1];
        for (int k = first; k <= last; k++) {
            double p = power[k];
            power[k] = (float) ((before + p + power[k + 1]) / 3);
            before = p;
            total += p;
        }
        return total;
    }

    /** How far to turn each band down in each frame. */
    private static float[][] resonance(float[] mid, float[] side, double[] window, Fft fft, int frames, int hop, int rate,
                                       int[] from, int[] to, double[] centre, Outcome out) {
        int bands = from.length, size = window.length;
        float[][] level = new float[frames][bands];
        double[] re = new double[size], im = new double[size], total = new double[frames];
        boolean restrained = !LEGACY_RESONANCE;
        boolean[][] harmonic = restrained ? new boolean[frames][bands] : null;
        double[] pw = restrained ? new double[size / 2 + 1] : null;
        double hzBin = (double) rate / size;
        for (int t = 0; t < frames; t++) {
            if (t % 256 == 0) Engineer.checkStop();
            load(mid, side, window, t * hop - size, re, im);
            fft.forward(re, im);
            double all = 0;
            for (int b = 0; b < bands; b++) {
                double p = 0;
                for (int k = from[b]; k <= to[b]; k++) {
                    int m = size - k;
                    p += re[k] * re[k] + im[k] * im[k] + re[m] * re[m] + im[m] * im[m];
                }
                all += p;
                level[t][b] = (float) (10 * Math.log10(Math.max(1e-14, p / (to[b] - from[b] + 1))));
            }
            total[t] = 10 * Math.log10(Math.max(1e-14, all));
        }
        double[] sorted = total.clone();
        Arrays.sort(sorted);
        double gate = sorted[sorted.length / 2] - 15;

        // How far each band stands above the bands around it, at each moment.
        float[][] excess = new float[frames][bands];
        for (int t = 0; t < frames; t++) {
            for (int b = 0; b < bands; b++) {
                double sum = 0; int c = 0;
                for (int j = 3; j <= 6; j++) {
                    if (b - j >= 0) { sum += level[t][b - j]; c++; }
                    if (b + j < bands) { sum += level[t][b + j]; c++; }
                }
                excess[t][b] = (float) (level[t][b] - sum / Math.max(1, c));
            }
        }
        // What is ordinary for this song is its tone, not a resonance.
        double[] normal = new double[bands];
        double[] line = new double[frames / 4 + 1];
        for (int b = 0; b < bands; b++) {
            int c = 0;
            for (int t = 0; t < frames; t += 4) if (total[t] > gate) line[c++] = excess[t][b];
            if (c == 0) continue;
            Arrays.sort(line, 0, c);
            normal[b] = line[(int) (c * 0.5)];
        }
        if (restrained) {
            // Harmonic test for every frame and band that could become a candidate (second pass, candidates only).
            for (int t = 1; t < frames - 1; t++) {
                if (t % 256 == 0) Engineer.checkStop();
                if (total[t] <= gate) continue;
                boolean loaded = false;
                for (int b = 0; b < bands; b++) {
                    double x = Math.min(excess[t - 1][b], Math.min(excess[t][b], excess[t + 1][b])) - normal[b];
                    if (x <= (centre[b] < 1000 ? 18 : 16) - RES_HOLD_DB) continue;
                    if (!loaded) {
                        load(mid, side, window, t * hop - size, re, im);
                        fft.forward(re, im);
                        for (int k = 0; k <= size / 2; k++) { int m = (size - k) % size; pw[k] = re[k] * re[k] + im[k] * im[k] + re[m] * re[m] + im[m] * im[m]; }
                        loaded = true;
                    }
                    harmonic[t][b] = harmonicPeak(pw, from[b], to[b], hzBin, rate);
                }
            }
            return restrainedResonance(level, excess, normal, total, gate, harmonic, centre, frames, bands, hop, rate, out);
        }
        // It has to hold for three frames, about 30 ms. A drum hit does not ring.
        float[][] cut = new float[frames][bands];
        double fall = Math.exp(-(double) hop / (0.15 * rate));
        double[] held = new double[bands];
        int active = 0, loud = 0;
        double max = 0;
        for (int t = 1; t < frames - 1; t++) {
            boolean any = false;
            if (total[t] > gate) loud++;
            for (int b = 0; b < bands; b++) {
                double x = Math.min(excess[t - 1][b], Math.min(excess[t][b], excess[t + 1][b])) - normal[b];
                boolean low = centre[b] < 1000;
                double wanted = total[t] > gate ? Math.min(low ? 2.5 : 4.0, 0.6 * (x - (low ? 18 : 16))) : 0;
                held[b] = Math.max(wanted, held[b] * fall);
                cut[t][b] = (float) held[b];
                if (held[b] > 0.5) any = true;
                max = Math.max(max, held[b]);
            }
            if (any) active++;
        }
        out.resonanceMaxDb = max;
        out.resonancePercent = 100.0 * active / Math.max(1, frames);
        out.resonanceBandFramePercent = bandFramePercent(cut);
        return cut;
    }

    // v0.9.4 resonance restraint
    static final double RES_HOLD_DB = 3;            // a cut that has started continues until the excess falls 3 dB below the start line
    static final double RES_ATTACK_DB = 1.0;        // per frame (about 11 ms): a cut grows over several frames, never at once
    static final int RES_EPISODES = 3;              // a fixed resonance recurs; one musical moment does not
    static final double RES_EPISODE_GAP_S = 0.5;
    static final double PARTNER_TOL = 0.015, PARTNER_DB = 10;

    /**
     * True when the strongest peak in bins [lo, hi] belongs to a harmonic series: for some n (1..16) the frequency
     * f/n has at least two other members present as clear spectral peaks (neighbours n+-1, n+-2, or any of the first ten). A note's partial
     * is part of what an instrument is meant to sound like, so it is never treated as a resonance.
     */
    static boolean harmonicPeak(double[] pw, int lo, int hi, double hz, int rate) {
        int k0 = lo; for (int k = lo; k <= hi && k < pw.length; k++) if (pw[k] > pw[k0]) k0 = k;
        if (k0 <= 0 || k0 >= pw.length - 1) return false;
        double a = pw[k0 - 1], b = pw[k0], c = pw[k0 + 1], den = a - 2 * b + c;
        double f = (k0 + (den == 0 ? 0 : 0.5 * (a - c) / den)) * hz;
        for (int n = 1; n <= 16; n++) {
            double f0 = f / n;
            if (f0 < 50) break;
            int partners = 0;
            // neighbouring members of the series first (they carry the most weight for a high partial), then the lowest
            int[] ms = {n - 1, n + 1, n - 2, n + 2, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10};
            boolean[] seen = new boolean[Math.max(n + 3, 11)];
            for (int m : ms) {
                if (m < 1 || m == n || seen[m] || partners >= 2) continue;
                seen[m] = true;
                double g = f0 * m;
                if (g > rate * 0.45) continue;
                if (peakAt(pw, g, hz)) partners++;
            }
            if (partners >= 2) return true;
        }
        return false;
    }

    private static boolean peakAt(double[] pw, double g, double hz) {
        int lo = Math.max(1, (int) Math.floor(g * (1 - PARTNER_TOL) / hz)), hi = Math.min(pw.length - 2, (int) Math.ceil(g * (1 + PARTNER_TOL) / hz));
        int k0 = -1; for (int k = lo; k <= hi; k++) if (k0 < 0 || pw[k] > pw[k0]) k0 = k;
        if (k0 < 1 || pw[k0] < pw[k0 - 1] || pw[k0] < pw[k0 + 1]) return false;
        int wl = Math.max(1, (int) (g * 0.9 / hz)), wh = Math.min(pw.length - 1, (int) (g * 1.1 / hz));
        double[] w = Arrays.copyOfRange(pw, wl, wh + 1); Arrays.sort(w);
        return 10 * Math.log10(pw[k0] / Math.max(1e-30, w[w.length / 2])) >= PARTNER_DB;
    }

    private static float[][] restrainedResonance(float[][] level, float[][] excess, double[] normal, double[] total, double gate,
                                                 boolean[][] harmonic, double[] centre, int frames, int bands, int hop, int rate, Outcome out) {
        // 1. Raw evidence: the excess holds for three frames and stands well above this song's normal (with hysteresis).
        float[][] want = new float[frames][bands];
        boolean[] on = new boolean[bands];
        long candidate = 0, harmonicSkips = 0;
        for (int b = 0; b < bands; b++) {
            boolean low = centre[b] < 1000;
            double line = low ? 18 : 16;
            int start = -1, harm = 0;
            for (int t = 1; t <= frames - 1; t++) {
                boolean is = false;
                if (t < frames - 1 && total[t] > gate) {
                    double x = Math.min(excess[t - 1][b], Math.min(excess[t][b], excess[t + 1][b])) - normal[b];
                    if (x > line || (start >= 0 && x > line - RES_HOLD_DB)) {
                        is = true;
                        want[t][b] = (float) Math.max(0.25, Math.min(low ? 2.5 : 4.0, 0.6 * (x - (line - RES_HOLD_DB))));
                        if (harmonic[t][b]) harm++;
                    }
                }
                if (is && start < 0) start = t;
                if (!is && start >= 0) {
                    // 2. A ringing episode in which the peak is part of a harmonic series for even a quarter of its
                    //    frames is a note, not a resonance: leave the whole episode alone.
                    int len = t - start; candidate += len;
                    if (harm >= 0.25 * len) { harmonicSkips += len; for (int u = start; u < t; u++) want[u][b] = 0; }
                    start = -1; harm = 0;
                }
            }
        }
        // 3. Recurrence: a band is treated only if the behaviour shows up in several separate episodes.
        int gap = (int) (RES_EPISODE_GAP_S * rate / hop), kept = 0, dropped = 0;
        for (int b = 0; b < bands; b++) {
            int episodes = 0, lastOn = -gap - 1; boolean any = false;
            for (int t = 0; t < frames; t++) if (want[t][b] > 0) { any = true; if (t - lastOn > gap) episodes++; lastOn = t; }
            if (!any) continue;
            if (episodes < RES_EPISODES) { dropped++; for (int t = 0; t < frames; t++) want[t][b] = 0; } else kept++;
        }
        // 4. Stable envelope: limited attack, 150 ms release.
        float[][] cut = new float[frames][bands];
        double fall = Math.exp(-(double) hop / (0.15 * rate));
        double[] held = new double[bands];
        int active = 0, loudFrames = 0; double max = 0;
        for (int t = 0; t < frames; t++) {
            boolean any = false;
            if (total[t] > gate) loudFrames++;
            for (int b = 0; b < bands; b++) {
                double w = want[t][b];
                held[b] = w > held[b] ? Math.min(w, held[b] + RES_ATTACK_DB) : Math.max(w, held[b] * fall);
                cut[t][b] = (float) held[b];
                if (held[b] > 0.5) any = true;
                max = Math.max(max, held[b]);
            }
            if (any) active++;
        }
        out.resonanceMaxDb = max;
        out.resonancePercent = 100.0 * active / Math.max(1, frames);
        out.resonanceBandFramePercent = bandFramePercent(cut);
        out.resonanceHarmonicPercent = candidate == 0 ? 0 : 100.0 * harmonicSkips / candidate;
        out.resonanceBandsKept = kept; out.resonanceBandsDropped = dropped;
        return cut;
    }

    private static double bandFramePercent(float[][] cut) {
        long n = 0, on = 0;
        for (float[] row : cut) for (float c : row) { n++; if (c > 0.5f) on++; }
        return 100.0 * on / Math.max(1, n);
    }

    private static void shapeResonance(float[] cut, double[] centre, double hz, double[] gainDb) {
        double step = Target.log2(centre[1] / centre[0]);
        for (int b = 0; b < cut.length; b++) {
            double c = cut[b];
            if (c <= 0.02) continue;
            int lo = (int) (centre[b] * Math.pow(2, -step) / hz), hi = (int) (centre[b] * Math.pow(2, step) / hz) + 1;
            for (int k = Math.max(1, lo); k <= hi && k < gainDb.length; k++) {
                double o = Math.abs(Target.log2(k * hz / centre[b])) / step;
                if (o < 1) gainDb[k] = Math.min(gainDb[k], -c * (1 - o));
            }
        }
    }

    private static void write(double[] re, double[] im, double[] gainDb, double[] window, Fft fft, float[] mid, float[] side) {
        int size = window.length;
        double[] a = re.clone(), b = im.clone();
        for (int k = 1; k < size / 2; k++) {
            if (gainDb[k] == 0) continue;
            double g = Math.pow(10, gainDb[k] / 20);
            int m = size - k;
            a[k] *= g; b[k] *= g; a[m] *= g; b[m] *= g;
        }
        fft.inverse(a, b);
        for (int i = 0; i < size; i++) {
            mid[i] += (float) (a[i] * window[i] * 0.5);
            side[i] += (float) (b[i] * window[i] * 0.5);
        }
    }
}
