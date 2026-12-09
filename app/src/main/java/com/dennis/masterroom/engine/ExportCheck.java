package com.dennis.masterroom.engine;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * v0.9: reopens a delivered WAV or FLAC and measures what is actually in it: the PCM against the master
 * (sample for sample, using the writer's own deterministic dither), integrated loudness, true peak,
 * duration, sample rate, bit depth and integrity (RIFF sizes, FLAC CRCs and MD5), plus a SHA-256 of the file.
 * Nothing here trusts the in-memory master: every number comes from the file.
 */
public final class ExportCheck {
    public static final class Result {
        public String file, format = "", sha256 = "";
        public int rate, bits, channels;
        public long frames;
        public double seconds, lufs = Double.NaN, truePeakDb = Double.NaN;
        /** Samples that differ from the master as the writer would have quantised it; -1 when not compared. */
        public long pcmDifferences = -1;
        public boolean opened, integrityOk;
        /** The phone ran out of memory reopening the file: the check is NOT TESTED, not failed. */
        public boolean memoryShort;
        public final List<String> problems = new ArrayList<>();
        /** v0.9.1: the file container and its integrity fields are sound (independent of the PCM comparison). */
        public boolean integrityPassed() { return opened && integrityOk && problems.isEmpty(); }
        /** PASS needs the PCM to have been compared and found identical; a missing reference is never a pass. */
        public boolean pcmCompared() { return pcmDifferences >= 0; }
        public boolean ok() { return integrityPassed() && pcmDifferences == 0; }
        public String describe() {
            if (!opened) return file + ": could not be reopened (" + String.join("; ", problems) + ")";
            return String.format(Locale.US, "%s: %s %d-bit %d Hz %d ch, %s (%d frames), %.2f LUFS, %.2f dBTP, PCM %s, integrity %s, SHA-256 %s%s",
                    file, format, bits, rate, channels, Distortion.clock(seconds), frames, lufs, truePeakDb,
                    pcmDifferences == 0 ? "identical to the master" : pcmDifferences < 0 ? "not compared" : pcmDifferences + " samples differ",
                    integrityOk ? "ok" : "FAILED", sha256.substring(0, Math.min(16, sha256.length())),
                    problems.isEmpty() ? "" : " — " + String.join("; ", problems));
        }
    }

    private ExportCheck() {}

    /** @param master the master as handed to Wav.write at 24-bit; null skips the PCM comparison */
    public static Result verify(File f, Audio master, int expectedBits, int expectedRate) {
        Result r = new Result();
        r.file = f.getName();
        try {
            r.sha256 = sha256(f);
            Audio got;
            boolean flac = f.getName().toLowerCase(Locale.US).endsWith(".flac");
            if (flac) {
                // Streaming pass for the integrity facts (every frame CRC, the MD5), then the samples.
                Flac.Decoded d = Flac.decode(f, (smp, n) -> {});
                try (InputStream in = new FileInputStream(f)) { got = Flac.read(in, Long.MAX_VALUE, new Flac.Decoded()); }
                r.format = "FLAC"; r.rate = d.rate; r.bits = d.bits; r.channels = d.channels; r.frames = d.frames;
                r.integrityOk = d.md5Matches; // every frame CRC is checked while reading; a bad one throws
                if (!d.md5Matches) r.problems.add("FLAC MD5 does not match its audio");
            } else {
                List<String> riff = riff(f);
                Wav.Header h = Wav.header(f);
                got = Wav.read(f);
                r.format = "WAV"; r.rate = h.rate; r.bits = h.bits; r.channels = h.channels; r.frames = h.frames;
                r.integrityOk = riff.isEmpty() && h.frames == got.frames();
                r.problems.addAll(riff);
                if (h.frames != got.frames()) r.problems.add("header says " + h.frames + " frames, " + got.frames() + " read");
            }
            r.opened = true;
            r.seconds = got.seconds();
            if (r.bits != expectedBits) r.problems.add("bit depth " + r.bits + ", expected " + expectedBits);
            if (expectedRate > 0 && r.rate != expectedRate) r.problems.add("sample rate " + r.rate + ", expected " + expectedRate);
            if (r.channels != 2) r.problems.add(r.channels + " channels, expected 2");
            r.lufs = Loudness.measure(got).integrated;
            r.truePeakDb = Oversample.truePeakDb(got);
            if (master != null) {
                if (master.frames() != got.frames()) r.problems.add("duration " + got.frames() + " frames, master has " + master.frames());
                else if (expectedBits == 24) r.pcmDifferences = compare24(master, got);
                if (r.pcmDifferences > 0) r.problems.add(r.pcmDifferences + " samples differ from the master");
            }
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            r.memoryShort = e instanceof OutOfMemoryError;
            r.problems.add(r.memoryShort ? "not enough memory to reopen it" : String.valueOf(e.getMessage()));
        }
        return r;
    }

    /**
     * v0.9.1 RIFF container validation: RIFF size against the file length, WAVE form, every chunk inside the file,
     * one fmt chunk before the data, PCM or extensible format, block align and byte rate consistent, and a data
     * chunk that is a whole number of frames and fully present. Returns the problems found (empty when valid).
     */
    static List<String> riff(File f) throws IOException {
        List<String> p = new ArrayList<>();
        long len = f.length();
        try (java.io.RandomAccessFile in = new java.io.RandomAccessFile(f, "r")) {
            byte[] h = new byte[12];
            if (len < 12) { p.add("file shorter than a RIFF header"); return p; }
            in.readFully(h);
            if (h[0] != 'R' || h[1] != 'I' || h[2] != 'F' || h[3] != 'F') p.add("not a RIFF file");
            if (h[8] != 'W' || h[9] != 'A' || h[10] != 'V' || h[11] != 'E') p.add("RIFF form is not WAVE");
            long riffSize = le32(h, 4);
            if (riffSize + 8 != len && riffSize + 8 != len - 1) p.add("RIFF size " + (riffSize + 8) + " bytes, file is " + len);
            long pos = 12; boolean fmt = false, data = false; int channels = 0, bits = 0, align = 0; long rate = 0;
            byte[] c = new byte[8];
            while (pos + 8 <= len) {
                in.seek(pos); in.readFully(c);
                String id = new String(c, 0, 4, java.nio.charset.StandardCharsets.US_ASCII);
                long size = le32(c, 4);
                if (pos + 8 + size > len) { p.add("chunk '" + id + "' runs past the end of the file (truncated)"); break; }
                if (id.equals("fmt ")) {
                    if (fmt) p.add("more than one fmt chunk");
                    if (data) p.add("fmt chunk after the data");
                    if (size < 16) { p.add("fmt chunk too short"); break; }
                    byte[] b = new byte[16]; in.readFully(b);
                    int tag = (b[0] & 255) | (b[1] & 255) << 8;
                    channels = (b[2] & 255) | (b[3] & 255) << 8; rate = le32(b, 4); long byteRate = le32(b, 8);
                    align = (b[12] & 255) | (b[13] & 255) << 8; bits = (b[14] & 255) | (b[15] & 255) << 8;
                    if (tag != 1 && tag != 0xFFFE) p.add("format tag " + tag + " is not PCM");
                    if (channels < 1 || rate < 8000 || bits % 8 != 0 || bits == 0) p.add("implausible fmt values");
                    if (align != channels * bits / 8) p.add("block align " + align + " does not match " + channels + " channels of " + bits + " bits");
                    if (byteRate != rate * align) p.add("byte rate " + byteRate + " does not match the sample rate and block align");
                    fmt = true;
                } else if (id.equals("data")) {
                    if (!fmt) p.add("data chunk before the fmt chunk");
                    if (data) p.add("more than one data chunk");
                    if (align > 0 && size % align != 0) p.add("data size " + size + " is not a whole number of frames");
                    data = true;
                }
                pos += 8 + size + (size & 1);
            }
            if (!fmt) p.add("no fmt chunk");
            if (!data) p.add("no data chunk");
        }
        return p;
    }

    private static long le32(byte[] b, int o) { return (b[o] & 255L) | (b[o + 1] & 255L) << 8 | (b[o + 2] & 255L) << 16 | (b[o + 3] & 255L) << 24; }

    /** The integers Wav.write(…, 24) produces for this master (same seed, same TPDF dither, same rule for on-grid samples). */
    static long compare24(Audio master, Audio got) {
        int frames = master.frames();
        Random rnd = new Random(0x4D524F4FL + frames);
        double scale = 8388608.0, max = scale - 1;
        long diff = 0;
        for (int i = 0; i < frames; i++) {
            for (int c = 0; c < 2; c++) {
                double x = (c == 0 ? master.l[i] : master.r[i]) * scale;
                double tpdf = rnd.nextDouble() - rnd.nextDouble();
                double q = x == Math.rint(x) ? x : Math.rint(x + tpdf);
                if (q > max) q = max; else if (q < -scale) q = -scale;
                long back = Math.round((c == 0 ? got.l[i] : got.r[i]) * scale);
                if (back != (long) q) diff++;
            }
        }
        return diff;
    }

    static String sha256(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) md.update(b, 0, n);
            StringBuilder s = new StringBuilder();
            for (byte x : md.digest()) s.append(String.format(Locale.US, "%02x", x));
            return s.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
    }
}
