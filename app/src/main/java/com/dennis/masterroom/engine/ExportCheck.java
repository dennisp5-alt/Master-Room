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
        public boolean ok() { return opened && integrityOk && problems.isEmpty() && pcmDifferences <= 0; }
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
                Wav.Header h = Wav.header(f);
                got = Wav.read(f);
                r.format = "WAV"; r.rate = h.rate; r.bits = h.bits; r.channels = h.channels; r.frames = h.frames;
                long expectBytes = 44 + h.frames * h.frameBytes();
                r.integrityOk = h.frames == got.frames() && f.length() >= expectBytes;
                if (!r.integrityOk) r.problems.add("RIFF sizes do not match the audio in the file");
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
