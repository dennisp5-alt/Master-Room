package com.dennis.masterroom.engine;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * v0.9 optional Audio Forensics Inspector. It measures the audio and reads the file's own metadata:
 * clipping, spectral cutoff, narrow resonances, noise floor, ultrasonic content, phase, effective
 * resolution, and the provenance tags the file declares. It does NOT infer AI authorship, a generator,
 * or the presence or absence of a watermark: spectral features cannot show any of those, and the report
 * says so. It never modifies audio and offers no way to remove or hide provenance.
 */
public final class Forensics {
    public static final String LIMITS = "These measurements describe the audio and the tags the file declares. They cannot show who or what made the recording, "
            + "and no watermark can be confirmed or ruled out from them. Content credentials (C2PA) are not checked.";

    public static final class Report {
        public int flatPeaks;
        public long nearFullScale;
        public double cutoffHz, noiseFloorDb, silencePercent, ultrasonicDb = Double.NaN, correlation, dcLeft, dcRight;
        public int usedBits, rate;
        public final List<String> resonances = new ArrayList<>();
        public final Map<String, String> metadata = new LinkedHashMap<>();
        public String metadataNote = "";
        public String describe() {
            StringBuilder b = new StringBuilder();
            b.append(String.format(Locale.US, "Clipping: %d flat-topped runs, %d samples within 0.1 dB of full scale%n", flatPeaks, nearFullScale));
            b.append(String.format(Locale.US, "Spectral cutoff: %.1f kHz%s%n", cutoffHz / 1000,
                    cutoffHz < 16500 ? " (consistent with a band-limited or lossy-encoded stage somewhere before this file)" : ""));
            b.append("Narrow resonances (long-term spectrum, 60 Hz-12 kHz): ").append(resonances.isEmpty() ? "none above 6 dB" : String.join(", ", resonances)).append('\n');
            b.append(String.format(Locale.US, "Noise floor (quietest 10%% of 50 ms blocks with signal): %.1f dBFS; digital silence %.1f%% of the file%n", noiseFloorDb, silencePercent));
            b.append(Double.isNaN(ultrasonicDb) ? "Ultrasonic (above 20 kHz): not measurable at " + rate + " Hz\n"
                    : String.format(Locale.US, "Ultrasonic (20 kHz and up): %.1f dB relative to the whole signal%n", ultrasonicDb));
            b.append(String.format(Locale.US, "Phase: left/right correlation %.2f; DC offset left %.5f, right %.5f%n", correlation, dcLeft, dcRight));
            b.append("Effective resolution: ").append(usedBits).append(" bits in use\n");
            b.append("Declared metadata: ").append(metadata.isEmpty() ? "none found" + metadataNote : metadata.toString()).append('\n');
            b.append(LIMITS);
            return b.toString();
        }
    }

    private Forensics() {}

    /** @param source the original file, for its tags; may be null */
    public static Report inspect(Audio a, File source) {
        Report r = new Report();
        r.rate = a.rate;
        r.flatPeaks = Distortion.flatPeaks(a);
        float near = (float) Math.pow(10, -0.1 / 20);
        double sl = 0, sr = 0, slr = 0, dl = 0, dr = 0;
        for (int i = 0; i < a.frames(); i++) {
            if (Math.abs(a.l[i]) >= near) r.nearFullScale++;
            if (Math.abs(a.r[i]) >= near) r.nearFullScale++;
            sl += a.l[i] * (double) a.l[i]; sr += a.r[i] * (double) a.r[i]; slr += a.l[i] * (double) a.r[i];
            dl += a.l[i]; dr += a.r[i];
        }
        r.correlation = sl > 0 && sr > 0 ? slr / Math.sqrt(sl * sr) : 1;
        r.dcLeft = dl / Math.max(1, a.frames()); r.dcRight = dr / Math.max(1, a.frames());
        r.usedBits = SourceInfo.usedBits(a);
        noise(a, r);
        spectrum(a, r);
        if (source != null) readTags(source, r);
        return r;
    }

    private static void noise(Audio a, Report r) {
        int block = Math.max(1, a.rate / 20), n = a.frames() / block, silent = 0, k = 0;
        double[] lv = new double[Math.max(1, n)];
        for (int b = 0; b < n; b++) {
            double e = 0; boolean zero = true;
            for (int i = b * block; i < (b + 1) * block; i++) { e += a.l[i] * (double) a.l[i] + a.r[i] * (double) a.r[i]; if (a.l[i] != 0 || a.r[i] != 0) zero = false; }
            if (zero) { silent++; continue; }
            lv[k++] = 10 * Math.log10(Math.max(1e-20, e / (2.0 * block)));
        }
        r.silencePercent = n == 0 ? 0 : 100.0 * silent / n;
        if (k == 0) { r.noiseFloorDb = Double.NEGATIVE_INFINITY; return; }
        double[] s = Arrays.copyOf(lv, k);
        Arrays.sort(s);
        r.noiseFloorDb = s[Math.max(0, (int) (k * 0.1) - 1)];
    }

    private static void spectrum(Audio a, Report r) {
        int size = 8192, hops = 0;
        Fft fft = new Fft(size);
        double[] pow = new double[size / 2 + 1], win = new double[size], re = new double[size], im = new double[size];
        for (int i = 0; i < size; i++) win[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / size);
        int step = Math.max(size, a.frames() / 400); // at most ~400 windows across the song
        for (int s = 0; s + size <= a.frames(); s += step) {
            for (int i = 0; i < size; i++) { re[i] = (a.l[s + i] + a.r[s + i]) * 0.5 * win[i]; im[i] = 0; }
            fft.forward(re, im);
            for (int k = 0; k <= size / 2; k++) pow[k] += re[k] * re[k] + im[k] * im[k];
            hops++;
        }
        if (hops == 0) return;
        double hz = (double) a.rate / size, total = 0, top = 0;
        for (int k = 1; k <= size / 2; k++) { total += pow[k]; top = Math.max(top, pow[k]); }
        // Cutoff: the highest bin within 75 dB of the strongest, as Listen does.
        r.cutoffHz = 0;
        for (int k = size / 2; k > 0; k--) if (10 * Math.log10(Math.max(1e-30, pow[k] / top)) > -75) { r.cutoffHz = k * hz; break; }
        if (a.rate >= 44100 && a.rate / 2.0 > 21000) {
            double ultra = 0;
            for (int k = (int) Math.ceil(20000 / hz); k <= size / 2; k++) ultra += pow[k];
            r.ultrasonicDb = 10 * Math.log10(Math.max(1e-30, ultra) / Math.max(1e-30, total));
        }
        // Narrow peaks: a bin 6 dB above the median of the surrounding third-octave, kept apart by a third-octave.
        double last = 0;
        List<double[]> found = new ArrayList<>();
        for (int k = (int) (60 / hz); k <= Math.min(size / 2 - 1, (int) (12000 / hz)); k++) {
            if (pow[k] < pow[k - 1] || pow[k] < pow[k + 1]) continue;
            int lo = Math.max(1, (int) (k / 1.12)), hi = Math.min(size / 2, (int) (k * 1.12) + 1);
            double[] around = Arrays.copyOfRange(pow, lo, hi + 1);
            Arrays.sort(around);
            double med = around[around.length / 2], db = 10 * Math.log10(Math.max(1e-30, pow[k]) / Math.max(1e-30, med));
            if (db >= 6 && hi - lo >= 6) found.add(new double[]{k * hz, db});
        }
        found.sort((x, y) -> Double.compare(y[1], x[1]));
        for (double[] f : found) {
            boolean apart = true;
            for (String s : r.resonances) { double at = Double.parseDouble(s.substring(0, s.indexOf(' '))); if (Math.abs(Math.log(f[0] / at)) < 0.23) apart = false; }
            if (apart) r.resonances.add(String.format(Locale.US, "%.0f Hz +%.1f dB", f[0], f[1]));
            if (r.resonances.size() == 5) break;
        }
    }

    /** Tags the file itself declares: WAV LIST/INFO, FLAC Vorbis comments, ID3v2 text frames. Reported as found, never interpreted. */
    static void readTags(File f, Report r) {
        String name = f.getName().toLowerCase(Locale.US);
        try {
            if (name.endsWith(".flac")) {
                Flac.Decoded d = Flac.decode(f, (smp, n) -> {});
                if (!d.vendor.isEmpty()) r.metadata.put("encoder (vendor)", d.vendor);
                for (String c : d.comments) { int eq = c.indexOf('='); if (eq > 0) r.metadata.put(c.substring(0, eq).toUpperCase(Locale.US), c.substring(eq + 1)); }
                return;
            }
            byte[] head = new byte[(int) Math.min(f.length(), 4 << 20)];
            try (InputStream in = new FileInputStream(f)) { int got = 0; while (got < head.length) { int n = in.read(head, got, head.length - got); if (n < 0) break; got += n; } }
            if (name.endsWith(".wav")) wavInfo(head, r);
            else if (head.length > 10 && head[0] == 'I' && head[1] == 'D' && head[2] == '3') id3(head, r);
            else r.metadataNote = " (tags in this format are not read)";
        } catch (IOException | RuntimeException e) {
            r.metadataNote = " (tags could not be read: " + e.getMessage() + ")";
        }
    }

    private static void wavInfo(byte[] b, Report r) {
        for (int p = 12; p + 8 <= b.length; ) {
            String id = new String(b, p, 4, java.nio.charset.StandardCharsets.US_ASCII);
            long size = u32(b, p + 4);
            if (id.equals("LIST") && p + 12 <= b.length && new String(b, p + 8, 4, java.nio.charset.StandardCharsets.US_ASCII).equals("INFO")) {
                for (int q = p + 12; q + 8 <= Math.min(b.length, p + 8 + size); ) {
                    String key = new String(b, q, 4, java.nio.charset.StandardCharsets.US_ASCII);
                    int len = (int) u32(b, q + 4);
                    if (q + 8 + len > b.length) break;
                    r.metadata.put(key, new String(b, q + 8, len, java.nio.charset.StandardCharsets.UTF_8).replace("\u0000", "").trim());
                    q += 8 + len + (len & 1);
                }
            }
            if (id.equals("data")) break;
            p += 8 + size + (size & 1);
        }
    }

    private static void id3(byte[] b, Report r) {
        int size = (b[6] & 127) << 21 | (b[7] & 127) << 14 | (b[8] & 127) << 7 | (b[9] & 127), major = b[3];
        for (int p = 10; p + 10 <= Math.min(b.length, 10 + size); ) {
            String id = new String(b, p, 4, java.nio.charset.StandardCharsets.US_ASCII);
            if (id.charAt(0) == 0) break;
            int len = major >= 4 ? (b[p + 4] & 127) << 21 | (b[p + 5] & 127) << 14 | (b[p + 6] & 127) << 7 | (b[p + 7] & 127) : (int) be32(b, p + 4);
            if (len <= 0 || p + 10 + len > b.length) break;
            if (id.startsWith("T") || id.equals("COMM")) {
                int enc = b[p + 10];
                java.nio.charset.Charset cs = enc == 1 ? java.nio.charset.StandardCharsets.UTF_16 : enc == 2 ? java.nio.charset.StandardCharsets.UTF_16BE
                        : enc == 3 ? java.nio.charset.StandardCharsets.UTF_8 : java.nio.charset.StandardCharsets.ISO_8859_1;
                int from = p + 11 + (id.equals("COMM") ? 3 : 0);
                r.metadata.put(id, new String(b, from, p + 10 + len - from, cs).replace("\u0000", " ").trim());
            }
            p += 10 + len;
        }
    }

    private static long u32(byte[] b, int p) { return (b[p] & 255L) | (b[p + 1] & 255L) << 8 | (b[p + 2] & 255L) << 16 | (b[p + 3] & 255L) << 24; }
    private static long be32(byte[] b, int p) { return (b[p] & 255L) << 24 | (b[p + 1] & 255L) << 16 | (b[p + 2] & 255L) << 8 | (b[p + 3] & 255L); }
}
