package com.dennis.masterroom.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Looks for noise that never stops: hiss, and steady whine, buzz or hum. It can only be
 * measured where the music drops away, so it listens to the song's quiet moments and
 * asks whether the same sound is there each time. A reverb tail or a fade changes from
 * moment to moment, so it is left alone.
 *
 * When noise is clearly there, each frequency is eased back only while the music at
 * that frequency is close to the noise. Anything well above it passes untouched, so the
 * top end of the loud parts keeps its life. With nothing found, the song is not touched.
 */
final class Noise {
    static final class Finding {
        /** False when the song has too few quiet moments to judge. */
        boolean measured;
        boolean hiss;
        double hissDb = Double.NEGATIVE_INFINITY;
        final List<Double> tonesHz = new ArrayList<>();
        double most, quietSeconds;
        private double[] floor;
        private boolean[] treat;
        private double[] maxCut;

        boolean found() { return hiss || !tonesHz.isEmpty(); }
        /** v0.9.1: findings judged too uncertain to treat, reported in words. */
        final List<String> uncertain = new ArrayList<>();
        /** v0.9.1: confidence per tone, same order as tonesHz (filled by judge). */
        final List<Double> toneConfidence = new ArrayList<>();

        String describe() {
            if (!found()) return measured ? "Hiss, whine and hum: none found"
                    : "Hiss and hum: no quiet moments to measure. Whine: none found";
            StringBuilder b = new StringBuilder();
            if (hiss) b.append(String.format(Locale.US, "Hiss at %.0f dBFS", hissDb));
            if (!tonesHz.isEmpty()) {
                b.append(b.length() == 0 ? "Steady tone at " : ". Steady tone at ");
                for (int i = 0; i < tonesHz.size(); i++) b.append(i == 0 ? "" : ", ").append(hz(tonesHz.get(i)));
            }
            if (!measured) b.append(". Hiss and hum: no quiet moments to measure");
            return b.toString();
        }

        private static String hz(double f) {
            return f >= 1000 ? String.format(Locale.US, "%.1f kHz", f / 1000) : String.format(Locale.US, "%.0f Hz", f);
        }
    }

    private static final double SILENT_DB = -96, QUIET_BELOW_LOUD_DB = 22;
    private static final double MIN_QUIET_SECONDS = 0.6, MIN_HISS_DB = -74;
    private static final double HISS_FROM_HZ = 3000, HISS_BAND_LOW = 6000, HISS_BAND_HIGH = 14000;
    private static final double MOST_HISS_DB = 6, MOST_TONE_DB = 10, RELEASE_SECONDS = 0.15;
    private static final double OPEN_ABOVE_DB = 12, TONE_ABOVE_DB = 12, WHINE_ABOVE_DB = 9, WHINE_FROM_HZ = 6000;

    private Noise() {}

    private static int sizeFor(int rate) { return rate > 60000 ? 8192 : 4096; }

    static Finding find(Audio a) {
        Finding out = new Finding();
        int size = sizeFor(a.rate), hop = size / 4, frames = (a.frames() - size) / hop;
        if (frames < 8) return out;
        double[] window = new double[size];
        double norm = 0;
        for (int i = 0; i < size; i++) { window[i] = Math.sin(Math.PI * (i + 0.5) / size); norm += window[i] * window[i]; }
        float[] mid = new float[size], side = new float[size];

        // Step one: the level of every frame, to find the quiet moments.
        double[] level = new double[frames];
        for (int t = 0; t < frames; t++) {
            double e = 0;
            int at = t * hop;
            for (int i = 0; i < size; i += 4) {
                double l = a.l[at + i], r = a.r[at + i];
                e += l * l + r * r;
            }
            level[t] = 10 * Math.log10(Math.max(1e-14, e / (size / 4.0 * 2)));
        }
        double[] sorted = level.clone();
        Arrays.sort(sorted);
        double loud = sorted[(int) (frames * 0.9)];
        boolean[] quiet = new boolean[frames];
        int count = 0;
        for (int t = 0; t < frames; t++) {
            if (level[t] > SILENT_DB && level[t] < loud - QUIET_BELOW_LOUD_DB) { quiet[t] = true; count++; }
        }
        double hopSeconds = (double) hop / a.rate;
        out.quietSeconds = count * hopSeconds;
        if (out.quietSeconds < MIN_QUIET_SECONDS) {
            whineUnderMusic(a, window, out);
            return out;
        }
        out.measured = true;

        // Step two: the spectrum in those moments, in overlapping thirds of them,
        // so sound that fades or changes can be told from sound that never moves.
        Fft fft = new Fft(size);
        int bins = size / 2 + 1;
        double[] re = new double[size], im = new double[size];
        double[][] parts = new double[3][bins];
        int[] used = new int[3];
        double[] power = new double[bins], hissFrames = new double[count];
        double hz = (double) a.rate / size;
        int hissFrom = (int) (HISS_BAND_LOW / hz), hissTo = Math.min(bins - 2, (int) (HISS_BAND_HIGH / hz));
        int seen = 0;
        for (int t = 0; t < frames; t++) {
            if (!quiet[t]) continue;
            int at = t * hop;
            for (int i = 0; i < size; i++) {
                double l = a.l[at + i], r = a.r[at + i];
                re[i] = (l + r) * 0.5 * window[i];
                im[i] = (l - r) * 0.5 * window[i];
            }
            fft.forward(re, im);
            int part = Math.min(2, seen * 3 / count);
            double band = 0;
            for (int k = 1; k < bins - 1; k++) {
                int m = size - k;
                double p = (re[k] * re[k] + im[k] * im[k] + re[m] * re[m] + im[m] * im[m]) * 0.5;
                parts[part][k] += p;
                power[k] += p;
                if (k >= hissFrom && k <= hissTo) band += p;
            }
            used[part]++;
            hissFrames[seen++] = 10 * Math.log10(Math.max(1e-14, band / Math.max(1, hissTo - hissFrom + 1)));
        }
        for (int k = 0; k < bins; k++) {
            power[k] /= Math.max(1, seen);
            for (int p = 0; p < 3; p++) parts[p][k] /= Math.max(1, used[p]);
        }
        out.floor = power;
        out.treat = new boolean[bins];
        out.maxCut = new double[bins];

        // Hiss: level high enough to matter, flat, and the same every time.
        double band = 0, logs = 0;
        for (int k = hissFrom; k <= hissTo; k++) { band += power[k]; logs += Math.log(Math.max(1e-20, power[k])); }
        int width = Math.max(1, hissTo - hissFrom + 1);
        band /= width;
        double flat = Math.exp(logs / width) / Math.max(1e-20, band);
        double[] partDb = new double[3];
        for (int p = 0; p < 3; p++) {
            double s = 0;
            for (int k = hissFrom; k <= hissTo; k++) s += parts[p][k];
            partDb[p] = 10 * Math.log10(Math.max(1e-20, s / width));
        }
        double spread = Math.max(partDb[0], Math.max(partDb[1], partDb[2])) - Math.min(partDb[0], Math.min(partDb[1], partDb[2]));
        double mean = 0, var = 0;
        for (int i = 0; i < seen; i++) mean += hissFrames[i] / seen;
        for (int i = 0; i < seen; i++) var += (hissFrames[i] - mean) * (hissFrames[i] - mean) / seen;
        double wobble = Math.sqrt(var);
        double scale = 2 / (norm * size);
        // Per-band level as a full-scale RMS figure across the 8 kHz wide band.
        out.hissDb = 10 * Math.log10(Math.max(1e-20, band * scale * (hissTo - hissFrom + 1) * 2));
        if (out.hissDb > MIN_HISS_DB && spread < 3 && wobble < 2.5 && flat > 0.75) {
            out.hiss = true;
            for (int k = (int) (HISS_FROM_HZ / hz); k < bins - 1; k++) { out.treat[k] = true; out.maxCut[k] = MOST_HISS_DB; }
        }

        // Tones: a narrow peak at the same place, at the same height, in every part.
        double hzFrom = 40;
        for (int k = Math.max(3, (int) (hzFrom / hz)); k < bins - 20; k++) {
            if (power[k] < power[k - 1] || power[k] < power[k + 1]) continue;
            double[] around = new double[32];
            int c = 0;
            for (int j = -18; j <= 18; j++) if (Math.abs(j) > 2 && k + j > 0 && c < around.length) around[c++] = power[k + j];
            Arrays.sort(around, 0, c);
            double base = Math.max(1e-20, around[c / 2]);
            double rise = 10 * Math.log10(power[k] / base);
            if (rise < TONE_ABOVE_DB) continue;
            double low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
            for (int p = 0; p < 3; p++) {
                double d = 10 * Math.log10(Math.max(1e-20, Math.max(parts[p][k - 1], Math.max(parts[p][k], parts[p][k + 1]))));
                low = Math.min(low, d);
                high = Math.max(high, d);
            }
            if (high - low > 2) continue;
            if (10 * Math.log10(Math.max(1e-20, power[k] * scale)) < -90) continue;
            mark(out, power, k, hz);
        }
        return out;
    }

    private static void mark(Finding out, double[] power, int k, double hz) {
        double a = Math.log(Math.max(1e-20, power[k - 1])), b = Math.log(Math.max(1e-20, power[k])), c = Math.log(Math.max(1e-20, power[k + 1]));
        double f = (k + 0.5 * (a - c) / Math.min(-1e-9, a - 2 * b + c)) * hz;
        if (out.tonesHz.isEmpty() || f - out.tonesHz.get(out.tonesHz.size() - 1) > 3 * hz) out.tonesHz.add(f);
        for (int j = -2; j <= 2; j++) { out.treat[k + j] = true; out.maxCut[k + j] = MOST_TONE_DB; }
    }

    /**
     * A song with no quiet moments can still carry a whine, because a tone that never
     * stops shows up in the music's quietest instants across the whole song.
     */
    private static void whineUnderMusic(Audio a, double[] window, Finding out) {
        int size = window.length, bins = size / 2 + 1, samples = 240, last = a.frames() - size;
        if (last <= 0) return;
        Fft fft = new Fft(size);
        double hz = (double) a.rate / size;
        double[] re = new double[size], im = new double[size];
        float[][] all = new float[samples][bins];
        for (int s = 0; s < samples; s++) {
            int at = (int) ((long) last * s / (samples - 1));
            for (int i = 0; i < size; i++) {
                re[i] = (a.l[at + i] + a.r[at + i]) * 0.5 * window[i];
                im[i] = (a.l[at + i] - a.r[at + i]) * 0.5 * window[i];
            }
            fft.forward(re, im);
            for (int k = 1; k < bins - 1; k++) {
                int m = size - k;
                all[s][k] = (float) ((re[k] * re[k] + im[k] * im[k] + re[m] * re[m] + im[m] * im[m]) * 0.5);
            }
        }
        double[][] low = new double[3][bins];
        double[] line = new double[samples / 3], power = new double[bins];
        for (int p = 0; p < 3; p++) {
            for (int k = 1; k < bins - 1; k++) {
                for (int s = 0; s < line.length; s++) line[s] = all[p * line.length + s][k];
                Arrays.sort(line);
                low[p][k] = line[line.length / 5];
                power[k] += low[p][k] / 3;
            }
        }
        out.floor = power;
        out.treat = new boolean[bins];
        out.maxCut = new double[bins];
        double scale = 2 / (Arrays.stream(window).map(w -> w * w).sum() * size);
        for (int k = (int) (WHINE_FROM_HZ / hz); k < bins - 20; k++) {
            if (power[k] < power[k - 1] || power[k] < power[k + 1]) continue;
            double[] around = new double[32];
            int c = 0;
            for (int j = -18; j <= 18; j++) if (Math.abs(j) > 2 && c < around.length) around[c++] = power[k + j];
            Arrays.sort(around, 0, c);
            if (10 * Math.log10(power[k] / Math.max(1e-20, around[c / 2])) < WHINE_ABOVE_DB) continue;
            double lowest = Double.MAX_VALUE, highest = -Double.MAX_VALUE;
            for (int p = 0; p < 3; p++) {
                double d = 10 * Math.log10(Math.max(1e-20, Math.max(low[p][k - 1], Math.max(low[p][k], low[p][k + 1]))));
                lowest = Math.min(lowest, d);
                highest = Math.max(highest, d);
            }
            if (highest - lowest > 2 || 10 * Math.log10(Math.max(1e-20, power[k] * scale)) < -90) continue;
            mark(out, power, k, hz);
        }
    }

    /**
     * v0.9.1 confidence for each finding, so a sustained musical note is not mistaken for interference.
     * Evidence for interference: mains frequency or harmonic (n x 50 or 60 Hz), a whine above 6 kHz (fundamentals
     * rarely sit there). Evidence for music: within 15 cents of an equal-tempered note (A = 440 Hz) below 2 kHz,
     * and harmonic partials of the same tone. Tones and hiss below the threshold are left in and reported;
     * treated ones are scaled by the strength.
     */
    static void judge(Finding f, int rate, double threshold, double strength) { judge(f, null, rate, threshold, strength); }

    static void judge(Finding f, Audio audio, int rate, double threshold, double strength) {
        if (f.treat == null) return;
        int size = (f.treat.length - 1) * 2;
        double hz = (double) rate / size;
        List<Double> keep = new ArrayList<>();
        for (double t : f.tonesHz) {
            double c = audio == null ? toneConfidence(t, f.tonesHz) : confidence(t, f.tonesHz, audio);
            f.toneConfidence.add(c);
            if (c >= threshold) { keep.add(t); continue; }
            int k = (int) Math.round(t / hz);
            for (int j = -2; j <= 2; j++) if (k + j > 0 && k + j < f.treat.length && !(f.hiss && (k + j) * hz >= HISS_FROM_HZ)) { f.treat[k + j] = false; f.maxCut[k + j] = 0; }
            f.uncertain.add(String.format(Locale.US, "tone at %s (confidence %.2f: %s)", Finding.hz(t), c, audio == null ? why(t, f.tonesHz) : evidence(t, f.tonesHz, audio)));
        }
        f.tonesHz.clear(); f.tonesHz.addAll(keep);
        if (f.hiss) {
            double c = Math.max(0, Math.min(1, (f.hissDb - MIN_HISS_DB) / 12)); // stronger, steadier hiss above the floor: more certain
            if (c < threshold) {
                f.hiss = false;
                for (int k = (int) (HISS_FROM_HZ / hz); k < f.treat.length; k++) if (!keep.contains(k * hz)) { f.treat[k] = false; f.maxCut[k] = 0; }
                f.uncertain.add(String.format(Locale.US, "hiss at %.0f dBFS (confidence %.2f: faint)", f.hissDb, c));
            }
        }
        for (int k = 0; k < f.maxCut.length; k++) f.maxCut[k] = Math.min(f.maxCut[k] * strength, MOST_TONE_DB * 1.25);
    }

    /** v0.9.1 how a tone behaves over time, measured by a Goertzel filter on 100 ms blocks of the mid signal. */
    static final class Behaviour {
        /** Pitch spread (Hz) where the tone dominates; NaN when it never does. */
        double freqSpreadHz = Double.NaN, followsMusic, quietSpreadDb = Double.NaN;
        /** In the quietest tenth of the song: the tone's level against everything else there (dB); NaN when unmeasurable. */
        double gapShareDb = Double.NaN, gapLevelDb = Double.NaN;
        /** v0.9.4: how far the quietest tenth sits below the median level (dB), and how much the music's level moves (dB). */
        double gapDepthDb = Double.NaN, wideSpreadDb = Double.NaN;
        int blocks;
        /** Present in the gaps (it carries on when the music stops), absent (it stops with the music), or neither. */
        boolean presentInGaps() { return !Double.isNaN(gapShareDb) && gapShareDb >= -10 && gapLevelDb > -100; }
        boolean absentInGaps() { return !Double.isNaN(gapShareDb) && (gapShareDb < -25 || gapLevelDb < -110); }
    }

    static Behaviour behaviour(double f, Audio a) {
        int n = Math.max(1, a.rate / 10), blocks = a.frames() / n;
        Behaviour b = new Behaviour(); b.blocks = blocks;
        if (blocks < 8) return b;
        double[] tone = new double[blocks], wide = new double[blocks], phase = new double[blocks];
        double w = 2 * Math.PI * f / a.rate, cw = 2 * Math.cos(w);
        for (int k = 0; k < blocks; k++) {
            double s1 = 0, s2 = 0, e = 0;
            for (int i = k * n; i < (k + 1) * n; i++) {
                double x = (a.l[i] + a.r[i]) * 0.5;
                double s0 = x + cw * s1 - s2; s2 = s1; s1 = s0; e += x * x;
            }
            double re = s1 - s2 * Math.cos(w), im = s2 * Math.sin(w);
            // Sine amplitude^2 / 2 = mean power of the tone: comparable with the block's mean power.
            tone[k] = 10 * Math.log10(Math.max(1e-30, 2 * (re * re + im * im) / ((double) n * n)));
            wide[k] = 10 * Math.log10(Math.max(1e-30, e / n));
            phase[k] = Math.atan2(im, re);
        }
        double[] order = wide.clone(); Arrays.sort(order);
        double quietLine = order[Math.max(0, blocks / 10)];
        b.gapDepthDb = order[blocks / 2] - quietLine;
        b.wideSpreadDb = spread(wide, blocks);
        // Pitch spread: phase advance between neighbouring blocks where the tone carries most of the energy.
        double[] dev = new double[blocks]; int d = 0;
        for (int k = 1; k < blocks; k++) {
            if (tone[k] < wide[k] - 6 || tone[k - 1] < wide[k - 1] - 6) continue;
            double dp = phase[k] - phase[k - 1] - w * n;
            dp = Math.atan2(Math.sin(dp), Math.cos(dp));
            dev[d++] = dp / (2 * Math.PI) * 10; // Hz, blocks are 0.1 s apart
        }
        if (d >= 4) b.freqSpreadHz = spread(dev, d);
        b.followsMusic = correlation(tone, wide, blocks);
        double share = 0, level = 0, qMin = Double.MAX_VALUE, qMax = -Double.MAX_VALUE; int q = 0;
        for (int k = 0; k < blocks; k++) if (wide[k] <= quietLine) { share += tone[k] - wide[k]; level += tone[k]; qMin = Math.min(qMin, tone[k]); qMax = Math.max(qMax, tone[k]); q++; }
        if (q >= 2) { b.gapShareDb = share / q; b.gapLevelDb = level / q; b.quietSpreadDb = qMax - qMin; }
        return b;
    }

    private static double spread(double[] x, int n) { double m = 0, v = 0; for (int i = 0; i < n; i++) m += x[i]; m /= n; for (int i = 0; i < n; i++) v += (x[i] - m) * (x[i] - m); return Math.sqrt(v / n); }

    private static double correlation(double[] a, double[] b, int n) {
        double ma = 0, mb = 0; for (int i = 0; i < n; i++) { ma += a[i]; mb += b[i]; } ma /= n; mb /= n;
        double sab = 0, saa = 0, sbb = 0;
        for (int i = 0; i < n; i++) { sab += (a[i] - ma) * (b[i] - mb); saa += (a[i] - ma) * (a[i] - ma); sbb += (b[i] - mb) * (b[i] - mb); }
        return saa <= 0 || sbb <= 0 ? 0 : sab / Math.sqrt(saa * sbb);
    }

    /**
     * v0.9.1 confidence that a tone is interference, from frequency AND behaviour. Frequency coincidence (a mains
     * harmonic, a musical note) only nudges it; what decides is how the tone behaves: interference keeps a fixed
     * pitch, ignores the music and stays in the gaps; a played note wavers in pitch, follows the music and stops.
     */
    static double confidence(double t, List<Double> all, Audio a) {
        double c = 0.5;
        if (mains(t)) c += 0.15;
        if (t >= WHINE_FROM_HZ) c += 0.10;
        if (!mains(t) && t < 2000 && cents(t) <= 15) c -= 0.10;
        if (!mains(t) && t < 2000) for (double o : all) if (Math.abs(o / t - Math.rint(o / t)) < 0.01 && Math.rint(o / t) >= 2) { c -= 0.05; break; }
        Behaviour b = behaviour(t, a);
        if (b.presentInGaps()) c += 0.25; else if (b.absentInGaps()) c -= 0.30;
        if (!Double.isNaN(b.freqSpreadHz)) c += b.freqSpreadHz < 0.15 ? 0.15 : b.freqSpreadHz > 0.5 ? -0.25 : 0;
        if (b.presentInGaps() && !Double.isNaN(b.quietSpreadDb)) c += b.quietSpreadDb < 3 ? 0.10 : b.quietSpreadDb > 8 ? -0.10 : 0;
        return Math.max(0, Math.min(1, c));
    }

    static String evidence(double t, List<Double> all, Audio a) {
        Behaviour b = behaviour(t, a);
        return String.format(Locale.US, "%s, pitch spread %s, follows the music %.2f%s%s",
                b.presentInGaps() ? "carries on when the music stops" : b.absentInGaps() ? "stops when the music stops" : "no clear gaps to judge by",
                Double.isNaN(b.freqSpreadHz) ? "unmeasured" : String.format(Locale.US, "%.2f Hz", b.freqSpreadHz), b.followsMusic,
                mains(t) ? ", at a mains frequency" : "",
                !mains(t) && t < 2000 && cents(t) <= 15 ? String.format(Locale.US, ", %.0f cents from a musical note", cents(t)) : "");
    }

    static double toneConfidence(double t, List<Double> all) {
        double c = 0.5;
        if (mains(t)) c += 0.35;
        if (t >= WHINE_FROM_HZ) c += 0.25;
        if (!mains(t) && t < 2000 && cents(t) <= 15) c -= 0.25;
        if (!mains(t) && t < 2000) for (double o : all) if (Math.abs(o / t - Math.rint(o / t)) < 0.01 && Math.rint(o / t) >= 2) { c -= 0.1; break; }
        return Math.max(0, Math.min(1, c));
    }

    static boolean mains(double t) {
        for (int base : new int[]{50, 60}) for (int n = 1; n <= 12; n++) if (Math.abs(t - n * base) <= 1.0) return true;
        return false;
    }

    /** Distance in cents to the nearest equal-tempered note (A4 = 440 Hz). */
    static double cents(double t) { double x = 1200 * Math.log(t / 440.0) / Math.log(2); return Math.abs(x - 100 * Math.rint(x / 100)); }

    private static String why(double t, List<Double> all) {
        List<String> w = new ArrayList<>();
        if (!mains(t) && t < 2000 && cents(t) <= 15) w.add(String.format(Locale.US, "%.0f cents from a musical note", cents(t)));
        if (!mains(t)) w.add("not a mains frequency");
        if (t < WHINE_FROM_HZ) w.add("in the musical range");
        return String.join(", ", w);
    }

    // v0.9.4 restraint (default path; -Dmasterroom.legacyRestoration=true keeps v0.9.2/v0.9.3 behaviour).
    static final double STRONG_TONE_DB = 10, MODERATE_TONE_DB = 6;          // cut with three or with two lines of evidence
    // Notch width: +-2 bins at full depth. Wider or tapered profiles were measured and give equal or stronger
    // hop-rate framing products (NoiseChecks / docs/RESTORATION_V094.md).
    static final double[] NOTCH = {1, 1, 1};
    static final double FLAT_DB = 3;   // within 3 dB of the floor: full cut, no movement (5 dB cut quiet music inside the notch harder)
    static final double DEADBAND_DB = 1.0;

    /**
     * Indicators that a tone is interference rather than music; each is null when it cannot be measured.
     * They are grouped into three independent lines of evidence, because two of them come from the same measurement:
     *   gaps  - present in the real gaps AND steady there (both read from the gaps, so they count once);
     *   pitch - its frequency does not move;
     *   music - its level ignores the music's loudness changes.
     * A tone is treated only when the gap line holds, at least one other line holds, and nothing speaks against it
     * (absent in the gaps, a moving pitch, a level that follows the music, or membership of a harmonic series that is
     * not the mains family). All three lines give the full cut; two give a moderate one.
     */
    static final class Indicators {
        Boolean inGaps, fixedPitch, ignoresMusic, steadyInGaps;
        boolean against; String series;
        Boolean gapLine() { return inGaps == null ? null : inGaps && Boolean.TRUE.equals(steadyInGaps); }
        int lines() { int n = 0; if (Boolean.TRUE.equals(gapLine())) n++; if (Boolean.TRUE.equals(fixedPitch)) n++; if (Boolean.TRUE.equals(ignoresMusic)) n++; return n; }
        boolean treat() { return !against && series == null && Boolean.TRUE.equals(gapLine()) && lines() >= 2; }
        String words() {
            return String.format(Locale.US, "in gaps %s, steady in gaps %s, fixed pitch %s, ignores the music %s%s", w(inGaps), w(steadyInGaps), w(fixedPitch), w(ignoresMusic),
                    series == null ? "" : ", " + series);
        }
        private static String w(Boolean b) { return b == null ? "unmeasurable" : b ? "yes" : "no"; }
    }

    /** "part of a harmonic series on X Hz" if another found tone stands in a simple ratio to t (not the mains family). */
    static String series(double t, List<Double> tones) {
        for (double o : tones) {
            if (Math.abs(o - t) < 1) continue;
            for (int n = 1; n <= 8; n++) for (int m = n + 1; m <= 8; m++) {
                double lo = Math.min(o, t), hi = Math.max(o, t);
                if (Math.abs(hi / lo - (double) m / n) > 0.003 * m / n) continue;
                double f0 = lo / n;
                if (f0 < 40) continue;
                boolean mains = Math.abs(f0 / 50 - Math.round(f0 / 50)) < 0.01 || Math.abs(f0 / 60 - Math.round(f0 / 60)) < 0.01;
                if (!mains) return String.format(Locale.US, "part of a harmonic series on %s", Finding.hz(f0));
            }
        }
        return null;
    }

    static Indicators indicators(double t, Audio a) {
        Behaviour b = behaviour(t, a);
        Indicators x = new Indicators();
        boolean gaps = !Double.isNaN(b.gapDepthDb) && b.gapDepthDb >= 10;          // the music really drops away somewhere
        boolean varies = !Double.isNaN(b.wideSpreadDb) && b.wideSpreadDb >= 3;     // the music's level really moves
        if (gaps) { x.inGaps = b.presentInGaps(); x.steadyInGaps = b.presentInGaps() && !Double.isNaN(b.quietSpreadDb) ? b.quietSpreadDb < 3 : Boolean.FALSE; }
        if (!Double.isNaN(b.freqSpreadHz)) x.fixedPitch = b.freqSpreadHz < 0.15;
        if (varies) x.ignoresMusic = Math.abs(b.followsMusic) < 0.3;
        x.against = (gaps && b.absentInGaps()) || (!Double.isNaN(b.freqSpreadHz) && b.freqSpreadHz > 0.5) || (varies && b.followsMusic > 0.6);
        return x;
    }

    /**
     * v0.9.4: a steady narrow tone is treated only with enough independent evidence of interference and nothing
     * against it (see Indicators). A tone that cannot be judged (no gaps, music that never moves) is reported and left
     * alone.
     * Returns the number of tones kept.
     */
    static int restrain(Finding f, Audio a) {
        if (f.treat == null || f.tonesHz.isEmpty()) return 0;
        int size = (f.treat.length - 1) * 2;
        double hz = (double) a.rate / size;
        List<Double> keep = new ArrayList<>();
        List<Double> all = new ArrayList<>(f.tonesHz);
        for (double t : all) {
            Indicators x = indicators(t, a);
            x.series = series(t, all);
            int k = (int) Math.round(t / hz);
            if (x.treat()) {
                keep.add(t);
                double most = x.lines() == 3 ? STRONG_TONE_DB : MODERATE_TONE_DB;
                // never stronger than an earlier judgement (adaptive modes) already allowed
                double ceiling = f.maxCut[k];
                for (int j = -2; j <= 2; j++) if (k + j > 0 && k + j < f.treat.length && !(f.hiss && (k + j) * hz >= HISS_FROM_HZ)) { f.treat[k + j] = false; f.maxCut[k + j] = 0; }
                for (int j = -(NOTCH.length - 1); j <= NOTCH.length - 1; j++) {
                    int b = k + j;
                    if (b <= 0 || b >= f.treat.length || (f.hiss && b * hz >= HISS_FROM_HZ)) continue;
                    f.treat[b] = true; f.maxCut[b] = Math.max(f.maxCut[b], Math.min(ceiling, most) * NOTCH[Math.abs(j)]);
                }
                continue;
            }
            for (int j = -2; j <= 2; j++) if (k + j > 0 && k + j < f.treat.length && !(f.hiss && (k + j) * hz >= HISS_FROM_HZ)) { f.treat[k + j] = false; f.maxCut[k + j] = 0; }
            f.uncertain.add(String.format(Locale.US, "tone at %s (%s)", Finding.hz(t), x.words()));
        }
        f.tonesHz.clear(); f.tonesHz.addAll(keep);
        return keep.size();
    }

    /** Eases noise down where it lies, in place. */
    static void apply(Audio a, Finding f) {
        if (!f.found()) return;
        int n = a.frames(), size = sizeFor(a.rate), hop = size / 4, frames = (n + size) / hop + 1, bins = size / 2 + 1;
        float[] mid = a.l, side = a.r;
        for (int i = 0; i < n; i++) {
            float l = mid[i], r = side[i];
            mid[i] = (l + r) * 0.5f;
            side[i] = (l - r) * 0.5f;
        }
        double[] window = new double[size];
        for (int i = 0; i < size; i++) window[i] = Math.sin(Math.PI * (i + 0.5) / size);
        Fft fft = new Fft(size);
        double[] re = new double[size], im = new double[size], cut = new double[bins], power = new double[bins];
        float[] outMid = new float[size], outSide = new float[size];
        double fall = Math.exp(-(double) hop / (RELEASE_SECONDS * a.rate));
        double[] target = new double[bins];
        boolean legacy = CleanUp.LEGACY_NOISE;
        double most = 0;
        for (int t = 0; t < frames; t++) {
            if (t % 256 == 0) Engineer.checkStop();
            int start = t * hop - size;
            for (int i = 0; i < size; i++) {
                int p = start + i;
                boolean in = p >= 0 && p < n;
                re[i] = in ? mid[p] * window[i] : 0;
                im[i] = in ? side[p] * window[i] : 0;
            }
            fft.forward(re, im);
            for (int k = 1; k < bins - 1; k++) {
                int m = size - k;
                power[k] = (re[k] * re[k] + im[k] * im[k] + re[m] * re[m] + im[m] * im[m]) * 0.5;
            }
            for (int k = 1; k < bins - 1; k++) {
                if (!f.treat[k]) continue;
                double near = (power[k - 1] + 2 * power[k] + power[k + 1]) / 4;
                if (!legacy) {
                    // v0.9.4 gain law. Within FLAT_DB of the floor the frequency holds only the interference, so the full
                    // cut applies and noise fluctuating around the tone cannot move the gain. Above that the cut eases
                    // off and is fully open 12 dB up. Changes smaller than DEADBAND_DB are ignored (hysteresis). Music
                    // arriving opens the frequency at once; the cut returns over RELEASE_SECONDS. (A smoothed level
                    // estimate was tried and removed: it added collateral change to the music near the whine without
                    // improving gain stability.)
                    double above = 10 * Math.log10(Math.max(1e-20, near) / Math.max(1e-20, f.floor[k]));
                    double wanted = f.maxCut[k] * Math.max(0, Math.min(1, 1 - (above - FLAT_DB) / (OPEN_ABOVE_DB - FLAT_DB)));
                    if (Math.abs(wanted - target[k]) >= DEADBAND_DB || wanted == 0 || wanted == f.maxCut[k]) target[k] = wanted;
                    cut[k] = target[k] > cut[k] ? cut[k] + (target[k] - cut[k]) * (1 - fall) : target[k];
                    most = Math.max(most, cut[k]);
                    if (cut[k] > 0.01) {
                        double g = Math.pow(10, -cut[k] / 20);
                        int m = size - k;
                        re[k] *= g; im[k] *= g; re[m] *= g; im[m] *= g;
                    }
                    continue;
                }
                double above = 10 * Math.log10(Math.max(1e-20, near) / Math.max(1e-20, f.floor[k]));
                double wanted = f.maxCut[k] * Math.max(0, Math.min(1, 1 - above / OPEN_ABOVE_DB));
                // Music arriving opens the frequency at once; noise is eased down gradually behind it.
                cut[k] = wanted > cut[k] ? cut[k] + (wanted - cut[k]) * (1 - fall) : wanted;
                most = Math.max(most, cut[k]);
                if (cut[k] > 0.01) {
                    double g = Math.pow(10, -cut[k] / 20);
                    int m = size - k;
                    re[k] *= g; im[k] *= g; re[m] *= g; im[m] *= g;
                }
            }
            fft.inverse(re, im);
            for (int i = 0; i < size; i++) {
                outMid[i] += (float) (re[i] * window[i] * 0.5);
                outSide[i] += (float) (im[i] * window[i] * 0.5);
            }
            for (int i = 0; i < hop; i++) {
                int p = start + i;
                if (p >= 0 && p < n) { mid[p] = outMid[i]; side[p] = outSide[i]; }
            }
            System.arraycopy(outMid, hop, outMid, 0, size - hop);
            System.arraycopy(outSide, hop, outSide, 0, size - hop);
            Arrays.fill(outMid, size - hop, size, 0);
            Arrays.fill(outSide, size - hop, size, 0);
        }
        f.most = most;
        for (int i = 0; i < n; i++) {
            float m = mid[i], d = side[i];
            mid[i] = m + d;
            side[i] = m - d;
        }
    }
}
