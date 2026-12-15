package com.dennis.masterroom.engine;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * FLAC, lossless: a delivered 16 or 24-bit WAV master stored exactly, sample for sample, at its own
 * sample rate. Nothing is resampled, dithered or changed: the encoder reads the WAV's integer
 * samples and the FLAC decodes back to the same integers. The STREAMINFO block carries the MD5 of
 * the audio, as the format requires, so any FLAC player can check it.
 *
 * Encoding uses fixed predictors (orders 0 to 4), partitioned Rice coding with escapes, and picks
 * the best of independent, left/side, right/side and mid/side stereo per frame. decode() reads
 * any FLAC with these, constant, verbatim and LPC subframes, and is used to check every file
 * written before it is offered.
 */
public final class Flac {
    private Flac() {}

    private static final int BLOCK = 4096;
    private static final int MAX_PARTITION_ORDER = 6;

    /** Encodes a 16 or 24-bit PCM WAV (mono or stereo) to FLAC, with the song's details as Vorbis comments. */
    public static void encode(File wav, File flac, Release.Info info) throws IOException {
        Wav.Header h = Wav.header(wav);
        if (h.format != 1 || (h.bits != 16 && h.bits != 24)) throw new IOException("FLAC export needs a 16 or 24-bit PCM WAV, not " + h.bits + "-bit");
        int ch = h.channels, bps = h.bits, bytes = bps / 8, frameBytes = h.frameBytes();
        long total = h.frames;
        byte[] md5 = md5(wav, h);
        try (RandomAccessFile in = new RandomAccessFile(wav, "r");
             OutputStream out = new BufferedOutputStream(new FileOutputStream(flac), 1 << 16)) {
            out.write("fLaC".getBytes(StandardCharsets.US_ASCII));
            byte[] tags = comments(info);
            writeStreamInfo(out, h.rate, ch, bps, total, md5, false);
            out.write(0x80 | 4);
            out.write(tags.length >> 16); out.write(tags.length >> 8); out.write(tags.length);
            out.write(tags);
            in.seek(h.dataStart);
            // v0.9.5: frames are independent, so a batch of them is encoded on every core at once and written
            // in order. Each frame is encoded exactly as before, so the file is byte for byte the same.
            final int threads = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors()));
            final int batch = 8 * threads;
            final byte[] raw = new byte[batch * BLOCK * frameBytes];
            final byte[][] encoded = new byte[batch][];
            final Work[] work = new Work[threads];
            for (int t = 0; t < threads; t++) work[t] = new Work(ch);
            java.util.concurrent.ExecutorService pool = threads == 1 ? null : java.util.concurrent.Executors.newFixedThreadPool(threads, job -> {
                Thread t = new Thread(job, "flac-encode");
                t.setDaemon(true);
                return t;
            });
            try {
                long frameNumber = 0;
                for (long done = 0; done < total; ) {
                    Engineer.checkStop();
                    final int frames = (int) Math.min((long) batch * BLOCK, total - done);
                    in.readFully(raw, 0, frames * frameBytes);
                    final int count = (frames + BLOCK - 1) / BLOCK;
                    final long first = frameNumber;
                    java.util.List<java.util.concurrent.Callable<Void>> jobs = new java.util.ArrayList<>();
                    int parts = Math.min(threads, count);
                    for (int t = 0; t < parts; t++) {
                        final Work wk = work[t];
                        final int from = count * t / parts, to = count * (t + 1) / parts;
                        jobs.add(() -> {
                            for (int k = from; k < to; k++) {
                                int n = Math.min(BLOCK, frames - k * BLOCK), base = k * BLOCK * frameBytes;
                                for (int i = 0; i < n; i++) {
                                    for (int c = 0; c < ch; c++) {
                                        int p = base + i * frameBytes + c * bytes;
                                        wk.pcm[c][i] = bytes == 2 ? (short) ((raw[p] & 255) | raw[p + 1] << 8)
                                                : (raw[p] & 255) | (raw[p + 1] & 255) << 8 | raw[p + 2] << 16;
                                    }
                                }
                                wk.w.reset();
                                frame(wk, n, ch, bps, first + k);
                                encoded[k] = Arrays.copyOf(wk.w.buf, wk.w.length());
                            }
                            return null;
                        });
                    }
                    if (pool == null) jobs.get(0).call();
                    else for (java.util.concurrent.Future<Void> f : pool.invokeAll(jobs)) {
                        try { f.get(); }
                        catch (java.util.concurrent.ExecutionException e) {
                            Throwable c = e.getCause();
                            if (c instanceof IOException) throw (IOException) c;
                            if (c instanceof RuntimeException) throw (RuntimeException) c;
                            if (c instanceof Error) throw (Error) c;
                            throw new IOException(c);
                        }
                    }
                    for (int k = 0; k < count; k++) { out.write(encoded[k]); encoded[k] = null; }
                    done += frames;
                    frameNumber += count;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("FLAC export was interrupted", e);
            } catch (IOException | RuntimeException | Error e) {
                throw e;
            } catch (Exception e) {
                throw new IOException(e);
            } finally {
                if (pool != null) pool.shutdownNow();
            }
        }
    }

    /** One encoding thread's buffers, reused frame after frame. */
    private static final class Work {
        final int[][] pcm;
        final int[] side = new int[BLOCK], mid = new int[BLOCK];
        int[] scratch = new int[BLOCK];
        final Sub[] sub = {new Sub(), new Sub(), new Sub(), new Sub()};
        final Rice rice = new Rice();
        final BitWriter w = new BitWriter();
        Work(int ch) { pcm = new int[ch][BLOCK]; }
    }

    /** The best fixed-predictor coding found for one channel of one frame. */
    private static final class Sub {
        int order = -1;
        long bits;
        int[] res = new int[BLOCK];
        final int[] params = new int[(1 << MAX_PARTITION_ORDER) + 1];
    }

    /** riceBits' working space. */
    private static final class Rice {
        final int[] u = new int[BLOCK];
        final long[] sum = new long[1 << MAX_PARTITION_ORDER];
        final int[] worst = new int[1 << MAX_PARTITION_ORDER];
        final long[][] shifted = new long[1 << MAX_PARTITION_ORDER][15];
        final int[] chosen = new int[1 << MAX_PARTITION_ORDER], trial = new int[1 << MAX_PARTITION_ORDER];
        final int[] params = new int[(1 << MAX_PARTITION_ORDER) + 1];
    }

    private static byte[] md5(File wav, Wav.Header h) throws IOException {
        try {
            MessageDigest d = MessageDigest.getInstance("MD5");
            // The WAV data chunk is already what FLAC hashes: signed little-endian samples, interleaved.
            try (RandomAccessFile in = new RandomAccessFile(wav, "r")) {
                in.seek(h.dataStart);
                long left = h.frames * h.frameBytes();
                byte[] b = new byte[1 << 16];
                while (left > 0) {
                    int n = (int) Math.min(b.length, left);
                    in.readFully(b, 0, n);
                    d.update(b, 0, n);
                    left -= n;
                }
            }
            return d.digest();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static void writeStreamInfo(OutputStream out, int rate, int ch, int bps, long total, byte[] md5, boolean last) throws IOException {
        BitWriter w = new BitWriter();
        w.bits(BLOCK, 16); w.bits(BLOCK, 16);
        w.bits(0, 24); w.bits(0, 24); // frame sizes not recorded (allowed: "unknown")
        w.bits(rate, 20); w.bits(ch - 1, 3); w.bits(bps - 1, 5);
        w.bits((int) (total >>> 32) & 0xF, 4); w.bits((int) total, 32);
        out.write((last ? 0x80 : 0) | 0);
        out.write(0); out.write(0); out.write(34);
        out.write(w.buf, 0, w.length());
        out.write(md5);
    }

    private static byte[] comments(Release.Info i) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] vendor = "Master Room".getBytes(StandardCharsets.UTF_8);
        le32(b, vendor.length); b.write(vendor);
        java.util.List<String> c = new java.util.ArrayList<>();
        if (i != null) {
            add(c, "TITLE", i.title); add(c, "ARTIST", i.artist); add(c, "ALBUM", i.album);
            add(c, "DATE", i.year); add(c, "TRACKNUMBER", i.track);
            if (i.isrc != null && !i.isrc.isEmpty()) add(c, "ISRC", i.isrc.toUpperCase(java.util.Locale.US));
        }
        le32(b, c.size());
        for (String s : c) { byte[] v = s.getBytes(StandardCharsets.UTF_8); le32(b, v.length); b.write(v); }
        return b.toByteArray();
    }

    private static void add(java.util.List<String> c, String key, String value) { if (value != null && !value.isEmpty()) c.add(key + "=" + value); }
    private static void le32(ByteArrayOutputStream b, int v) { b.write(v); b.write(v >> 8); b.write(v >> 16); b.write(v >> 24); }

    // Frames ------------------------------------------------------------------------------------

    private static void frame(Work wk, int n, int ch, int bps, long number) {
        BitWriter w = wk.w;
        int[][] pcm = wk.pcm;
        // Stereo: the cheapest of independent, left/side, right/side and mid/side. Each candidate channel is
        // analysed once, and the chosen pair is written from that analysis.
        int mode = 0;
        Sub l = wk.sub[0], r = wk.sub[1], s = wk.sub[2], m = wk.sub[3];
        analyse(pcm[0], n, bps, l, wk);
        if (ch == 2) {
            int[] side = wk.side, mid = wk.mid;
            for (int i = 0; i < n; i++) { side[i] = pcm[0][i] - pcm[1][i]; mid[i] = (pcm[0][i] + pcm[1][i]) >> 1; }
            analyse(pcm[1], n, bps, r, wk);
            analyse(side, n, bps + 1, s, wk);
            analyse(mid, n, bps, m, wk);
            long[] costs = {l.bits + r.bits, l.bits + s.bits, s.bits + r.bits, m.bits + s.bits};
            for (int k = 1; k < 4; k++) if (costs[k] < costs[mode]) mode = k;
        }
        int start = w.length();
        w.bits(0x3FFE, 14); w.bits(0, 1); w.bits(0, 1);
        w.bits(n == BLOCK ? 12 : 7, 4);
        w.bits(0, 4);
        w.bits(ch == 1 ? 0 : mode == 0 ? 1 : 7 + mode, 4);
        w.bits(bps == 16 ? 4 : 6, 3); w.bits(0, 1);
        utf8(w, number);
        if (n != BLOCK) w.bits(n - 1, 16);
        w.bits(crc8(w.buf, start, w.length()), 8);
        if (ch == 1) subframe(w, pcm[0], n, bps, l);
        else if (mode == 0) { subframe(w, pcm[0], n, bps, l); subframe(w, pcm[1], n, bps, r); }
        else if (mode == 1) { subframe(w, pcm[0], n, bps, l); subframe(w, wk.side, n, bps + 1, s); }
        else if (mode == 2) { subframe(w, wk.side, n, bps + 1, s); subframe(w, pcm[1], n, bps, r); }
        else { subframe(w, wk.mid, n, bps, m); subframe(w, wk.side, n, bps + 1, s); }
        w.align();
        int crc = crc16(w.buf, start, w.length());
        w.bits(crc, 16);
    }

    /**
     * Finds the fixed predictor order (or verbatim) with the fewest bits, as the encoder always has: the
     * first order that beats every earlier one and the verbatim size. Keeps its residual and Rice parameters.
     */
    private static void analyse(int[] x, int n, int bps, Sub out, Work wk) {
        out.order = -1;
        out.bits = (long) n * bps;
        int[] res = wk.scratch;
        for (int order = 0; order <= 4 && order < n; order++) {
            residual(x, n, order, res);
            long bits = (long) order * bps + riceBits(res, n, order, wk.rice);
            if (bits < out.bits) {
                out.bits = bits; out.order = order;
                int[] keep = out.res; out.res = res; res = keep;
                System.arraycopy(wk.rice.params, 0, out.params, 0, out.params.length);
            }
        }
        wk.scratch = res;
    }

    private static void subframe(BitWriter w, int[] x, int n, int bps, Sub a) {
        if (a.order < 0) {
            w.bits(0, 1); w.bits(1, 6); w.bits(0, 1);
            for (int i = 0; i < n; i++) w.bits(x[i], bps);
            return;
        }
        int bestOrder = a.order;
        int[] keep = a.res, params = a.params;
        w.bits(0, 1); w.bits(8 | bestOrder, 6); w.bits(0, 1);
        for (int i = 0; i < bestOrder; i++) w.bits(x[i], bps);
        int p = params[params.length - 1];
        w.bits(0, 2); w.bits(p, 4);
        int parts = 1 << p, per = n >> p;
        for (int k = 0, at = bestOrder; k < parts; k++) {
            int end = (k + 1) * per;
            int param = params[k];
            if (param < 0) {
                int raw = -param;
                w.bits(15, 4); w.bits(raw, 5);
                for (int i = at; i < end; i++) w.bits(keep[i], raw);
            } else {
                w.bits(param, 4);
                for (int i = at; i < end; i++) w.rice(keep[i], param);
            }
            at = end;
        }
    }

    private static void utf8(BitWriter w, long v) {
        if (v < 0x80) { w.bits((int) v, 8); return; }
        int bytes = v < 0x800 ? 2 : v < 0x10000 ? 3 : v < 0x200000 ? 4 : v < 0x4000000 ? 5 : 6;
        int shift = (bytes - 1) * 6;
        w.bits((0xFF00 >> bytes & 0xFF) | (int) (v >>> shift), 8);
        for (shift -= 6; shift >= 0; shift -= 6) w.bits(0x80 | (int) ((v >>> shift) & 0x3F), 8);
    }

    private static void residual(int[] x, int n, int order, int[] r) {
        for (int i = 0; i < order; i++) r[i] = 0;
        switch (order) {
            case 0: for (int i = 0; i < n; i++) r[i] = x[i]; break;
            case 1: for (int i = 1; i < n; i++) r[i] = x[i] - x[i - 1]; break;
            case 2: for (int i = 2; i < n; i++) r[i] = x[i] - 2 * x[i - 1] + x[i - 2]; break;
            case 3: for (int i = 3; i < n; i++) r[i] = x[i] - 3 * x[i - 1] + 3 * x[i - 2] - x[i - 3]; break;
            default: for (int i = 4; i < n; i++) r[i] = x[i] - 4 * x[i - 1] + 6 * x[i - 2] - 4 * x[i - 3] + x[i - 4];
        }
    }

    /**
     * Bits for the residual with the best partition order and Rice parameters, and in z.params the
     * parameter per partition (a negative value is an escape with that many raw bits) with the chosen
     * order in the last slot.
     *
     * v0.9.5: the same search and the same choices as before, but the residual is read once (twice for
     * the Rice trials) at the finest partition order, and each coarser order adds up its partitions'
     * sums instead of reading the residual again.
     */
    private static long riceBits(int[] r, int n, int order, Rice z) {
        int top = -1;
        for (int p = 0; p <= MAX_PARTITION_ORDER; p++) {
            if (n % (1 << p) != 0 || (n >> p) <= order) break;
            top = p;
        }
        if (top < 0) {
            Arrays.fill(z.params, 0, 1, 0);
            z.params[z.params.length - 1] = 0;
            return Long.MAX_VALUE;
        }
        int fine = 1 << top, finePer = n >> top;
        int[] u = z.u;
        int qLow = 14, qHigh = 0;
        for (int f = 0; f < fine; f++) {
            int from = f == 0 ? order : f * finePer, to = (f + 1) * finePer;
            long sum = 0;
            int worst = 0;
            for (int i = from; i < to; i++) {
                int v = (r[i] << 1) ^ (r[i] >> 31);
                u[i] = v;
                sum += v & 0xFFFFFFFFL;
                worst = Math.max(worst, bitsFor(r[i]));
            }
            z.sum[f] = sum; z.worst[f] = worst;
        }
        // The Rice parameters any order will try: one either side of each partition's guess.
        for (int p = 0; p <= top; p++) {
            int parts = 1 << p, group = fine / parts;
            for (int k = 0; k < parts; k++) {
                long sum = 0;
                for (int f = k * group; f < (k + 1) * group; f++) sum += z.sum[f];
                int count = (k + 1) * (n >> p) - (k == 0 ? order : k * (n >> p));
                if (count <= 0) continue;
                int g = guess(sum / count);
                qLow = Math.min(qLow, Math.max(0, g - 1));
                qHigh = Math.max(qHigh, Math.min(14, g + 1));
            }
        }
        for (int f = 0; f < fine; f++) {
            int from = f == 0 ? order : f * finePer, to = (f + 1) * finePer;
            long[] sh = z.shifted[f];
            for (int q = qLow; q <= qHigh; q++) {
                long b = 0;
                for (int i = from; i < to; i++) b += u[i] >>> q;
                sh[q] = b;
            }
        }
        long best = Long.MAX_VALUE;
        int bestP = 0;
        for (int p = 0; p <= top; p++) {
            int parts = 1 << p, per = n >> p, group = fine / parts;
            long bits = 2 + 4;
            for (int k = 0; k < parts; k++) {
                int from = k == 0 ? order : k * per, to = (k + 1) * per;
                long sum = 0;
                int worst = 0;
                for (int f = k * group; f < (k + 1) * group; f++) { sum += z.sum[f]; worst = Math.max(worst, z.worst[f]); }
                int count = to - from;
                long rawBits = 4 + 5 + (long) count * worst;
                int kBest = -1;
                long kBits = Long.MAX_VALUE;
                if (count > 0) {
                    int g = guess(sum / count);
                    for (int q = Math.max(0, g - 1); q <= Math.min(14, g + 1); q++) {
                        long b = 4 + (long) count * (q + 1);
                        for (int f = k * group; f < (k + 1) * group; f++) b += z.shifted[f][q];
                        if (b < kBits) { kBits = b; kBest = q; }
                    }
                } else {
                    kBits = 4; kBest = 0;
                }
                if (rawBits < kBits) { bits += rawBits; z.trial[k] = -Math.max(1, worst); } else { bits += kBits; z.trial[k] = kBest; }
            }
            if (bits < best) { best = bits; bestP = p; System.arraycopy(z.trial, 0, z.chosen, 0, parts); }
        }
        System.arraycopy(z.chosen, 0, z.params, 0, 1 << bestP);
        z.params[z.params.length - 1] = bestP;
        return best;
    }

    private static int guess(long mean) {
        int g = 0;
        while ((mean >> g) > 1 && g < 14) g++;
        return g;
    }

    private static int bitsFor(int v) {
        // Bits for v as two's complement.
        if (v == 0) return 1;
        return 33 - Integer.numberOfLeadingZeros(v < 0 ? ~v : v);
    }

    // Decoding, for checking ----------------------------------------------------------------------

    /** What a FLAC file holds. */
    public static final class Decoded {
        public int rate, channels, bits;
        public long frames;
        /** All samples, when decoded with decode(File); null when streamed to a sink. */
        public int[][] samples;
        public byte[] md5;
        public String vendor = "";
        public final java.util.List<String> comments = new java.util.ArrayList<>();
        /** Whether the MD5 of the decoded audio matches the one in STREAMINFO. */
        public boolean md5Matches;
    }

    /** Receives decoded audio one frame at a time. */
    public interface Sink { void frame(int[][] samples, int n) throws IOException; }

    /** Decodes a whole file into memory (for the checks). */
    public static Decoded decode(File f) throws IOException {
        final Decoded[] d = {null};
        final int[] at = {0};
        return decode(f, (s, n) -> {
            for (int c = 0; c < s.length; c++) System.arraycopy(s[c], 0, d[0].samples[c], at[0], n);
            at[0] += n;
        }, d);
    }

    /** Decodes frame by frame into sink, checking every CRC and the MD5. */
    public static Decoded decode(File f, Sink sink) throws IOException { return decode(f, sink, null); }

    private static Decoded decode(File f, Sink sink, Decoded[] holdAll) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(f), 1 << 16)) {
            return decode(in, sink, holdAll, null);
        }
    }

    /** Called once STREAMINFO has been read, before any audio. */
    interface Ready { void ready(Decoded d) throws IOException; }

    /**
     * Opens a FLAC source as the app's float audio, the same samples the WAV reader would give for
     * the same integers (16-bit: v / 32768, 24-bit: v / 8388608), on every phone alike. Every CRC
     * is checked, and a file whose MD5 does not match its audio is refused as damaged.
     * @param maxFrames the phone's length limit
     */
    public static Audio read(InputStream raw, long maxFrames, Decoded info) throws IOException { return read(raw, maxFrames, info, true); }

    /**
     * v0.9.5: with refuseBadMd5 false, a file whose MD5 does not match is still read, and info.md5Matches says
     * so (every frame CRC is still checked; a bad one throws). The release check reads a delivered FLAC once
     * this way, for both its integrity and its samples.
     */
    static Audio read(InputStream raw, long maxFrames, Decoded info, boolean refuseBadMd5) throws IOException {
        InputStream in = raw.markSupported() ? raw : new BufferedInputStream(raw, 1 << 16);
        final float[][] lr = new float[2][];
        final int[] at = {0};
        final double[] scale = {1};
        Decoded d = decode(in, (s, n) -> {
            if (at[0] + n > lr[0].length) {
                long grown = Math.min(Math.max((long) lr[0].length * 2, at[0] + n), maxFrames);
                if (at[0] + n > grown) throw Wav.tooLong(at[0] + n, info == null ? 48000 : info.rate);
                lr[0] = Arrays.copyOf(lr[0], (int) grown);
                lr[1] = Arrays.copyOf(lr[1], (int) grown);
            }
            boolean stereo = s.length > 1;
            for (int i = 0; i < n; i++) {
                lr[0][at[0] + i] = sample(s[0][i], scale[0]);
                lr[1][at[0] + i] = stereo ? sample(s[1][i], scale[0]) : lr[0][at[0] + i];
            }
            at[0] += n;
        }, null, ready -> {
            if (ready.channels > 2) throw new IOException("This file has " + ready.channels + " channels. Master Room works in stereo: export a stereo or mono mix and load that");
            if (ready.frames > maxFrames) throw Wav.tooLong(ready.frames, ready.rate);
            if (info != null) { info.rate = ready.rate; info.channels = ready.channels; info.bits = ready.bits; info.frames = ready.frames; }
            scale[0] = 1L << (ready.bits - 1);
            int start = (int) (ready.frames > 0 ? ready.frames : Math.min(maxFrames, 1 << 20));
            lr[0] = new float[start]; lr[1] = new float[start];
        });
        boolean noMd5 = true;
        for (byte b : d.md5) noMd5 &= b == 0;
        if (info != null) { info.md5 = d.md5; info.md5Matches = d.md5Matches; }
        if (refuseBadMd5 && !noMd5 && !d.md5Matches) throw new IOException("This FLAC is damaged: its audio does not match the checksum it carries");
        float[] l = lr[0], r = lr[1];
        if (at[0] < l.length) { l = Arrays.copyOf(l, at[0]); r = Arrays.copyOf(r, at[0]); }
        if (info != null) info.frames = at[0];
        return new Audio(l, r, d.rate);
    }

    private static float sample(int v, double scale) {
        // Same arithmetic as the WAV reader: float division for 8 to 24 bits, double for 32.
        return scale <= 8388608 ? v / (float) scale : (float) (v / scale);
    }

    private static Decoded decode(InputStream in, Sink sink, Decoded[] holdAll, Ready onReady) throws IOException {
        {
            skipId3(in);
            BitReader r = new BitReader(in);
            if (r.bits(32) != 0x664C6143) throw new IOException("Not a FLAC file");
            Decoded d = new Decoded();
            boolean last = false, info = false;
            while (!last) {
                last = r.bits(1) == 1;
                int type = r.bits(7), len = r.bits(24);
                if (type == 0) {
                    r.bits(16); r.bits(16); r.bits(24); r.bits(24);
                    d.rate = r.bits(20); d.channels = r.bits(3) + 1; d.bits = r.bits(5) + 1;
                    d.frames = ((long) r.bits(4) << 32) | (r.bits(32) & 0xFFFFFFFFL);
                    d.md5 = new byte[16];
                    for (int i = 0; i < 16; i++) d.md5[i] = (byte) r.bits(8);
                    info = true;
                    r.skipBytes(len - 34);
                } else if (type == 4) {
                    byte[] b = new byte[len];
                    for (int i = 0; i < len; i++) b[i] = (byte) r.bits(8);
                    int vl = le32(b, 0);
                    d.vendor = new String(b, 4, vl, StandardCharsets.UTF_8);
                    int p = 4 + vl, count = le32(b, p);
                    p += 4;
                    for (int i = 0; i < count; i++) { int cl = le32(b, p); d.comments.add(new String(b, p + 4, cl, StandardCharsets.UTF_8)); p += 4 + cl; }
                } else {
                    r.skipBytes(len);
                }
            }
            if (!info) throw new IOException("FLAC has no STREAMINFO");
            if (d.bits < 4 || d.bits > 32 || d.rate <= 0 || d.channels < 1) throw new IOException("This FLAC's STREAMINFO is damaged");
            if (onReady != null) onReady.ready(d);
            if (holdAll != null) {
                if (d.frames > Integer.MAX_VALUE) throw new IOException("FLAC too long to hold");
                d.samples = new int[d.channels][(int) d.frames];
                holdAll[0] = d;
            }
            MessageDigest md;
            try { md = MessageDigest.getInstance("MD5"); } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
            long got = 0;
            int[][] frame = new int[d.channels][65536];
            int bytes = (d.bits + 7) / 8;
            byte[] hash = new byte[65536 * d.channels * bytes];
            // Total 0 in STREAMINFO means "not known": read frames until the file ends.
            boolean known = d.frames > 0;
            while (known ? got < d.frames : !r.atEnd(in)) {
                int n = frame(r, d, frame, known ? d.frames - got : Long.MAX_VALUE);
                int p = 0;
                for (int i = 0; i < n; i++) {
                    for (int c = 0; c < d.channels; c++) {
                        int v = frame[c][i];
                        for (int k = 0; k < bytes; k++) hash[p++] = (byte) (v >> (8 * k));
                    }
                }
                md.update(hash, 0, p);
                sink.frame(frame, n);
                got += n;
            }
            d.md5Matches = Arrays.equals(d.md5, md.digest());
            if (!known) d.frames = got;
            return d;
        }
    }

    /** Some taggers put an ID3v2 block in front of the FLAC: step over it. */
    private static void skipId3(InputStream in) throws IOException {
        if (!in.markSupported()) return;
        in.mark(10);
        byte[] h = new byte[10];
        int got = 0;
        while (got < 10) { int n = in.read(h, got, 10 - got); if (n < 0) break; got += n; }
        if (got == 10 && h[0] == 'I' && h[1] == 'D' && h[2] == '3') {
            long size = ((h[6] & 0x7F) << 21) | ((h[7] & 0x7F) << 14) | ((h[8] & 0x7F) << 7) | (h[9] & 0x7F);
            if ((h[5] & 0x10) != 0) size += 10;
            while (size > 0) { long k = in.skip(size); if (k <= 0) { if (in.read() < 0) throw new IOException("FLAC ended in its ID3 tag"); k = 1; } size -= k; }
        } else {
            in.reset();
        }
    }

    private static int frame(BitReader r, Decoded d, int[][] out, long left) throws IOException {
        r.startCrc();
        if (r.bits(14) != 0x3FFE) throw new IOException("FLAC frame sync lost");
        r.bits(1); r.bits(1);
        int bsCode = r.bits(4), srCode = r.bits(4), chCode = r.bits(4), ssCode = r.bits(3);
        r.bits(1);
        int first = r.bits(8);
        int extra = first < 0x80 ? 0 : first < 0xE0 ? 1 : first < 0xF0 ? 2 : first < 0xF8 ? 3 : first < 0xFC ? 4 : first < 0xFE ? 5 : 6;
        for (int i = 0; i < extra; i++) r.bits(8);
        int n;
        if (bsCode == 1) n = 192;
        else if (bsCode >= 2 && bsCode <= 5) n = 576 << (bsCode - 2);
        else if (bsCode == 6) n = r.bits(8) + 1;
        else if (bsCode == 7) n = r.bits(16) + 1;
        else if (bsCode >= 8) n = 256 << (bsCode - 8);
        else throw new IOException("FLAC block size code " + bsCode);
        if (srCode == 12) r.bits(8); else if (srCode == 13 || srCode == 14) r.bits(16);
        int crc8 = r.crc8();
        if (r.bits(8) != crc8) throw new IOException("FLAC frame header damaged");
        int bps = ssCode == 0 ? d.bits : new int[]{0, 8, 12, 0, 16, 20, 24, 32}[ssCode];
        if (n > out[0].length || n > left) throw new IOException("FLAC frame longer than the file says");
        int ch = chCode < 8 ? chCode + 1 : 2;
        if (ch != d.channels) throw new IOException("FLAC channel count changes partway");
        for (int c = 0; c < ch; c++) {
            boolean sideCh = (chCode == 8 && c == 1) || (chCode == 9 && c == 0) || (chCode == 10 && c == 1);
            subframe(r, out[c], n, bps + (sideCh ? 1 : 0));
        }
        r.align();
        int crc16 = r.crc16();
        if (r.bits(16) != crc16) throw new IOException("FLAC frame damaged");
        if (chCode >= 8) {
            for (int i = 0; i < n; i++) {
                int a = out[0][i], b = out[1][i];
                if (chCode == 8) out[1][i] = a - b;
                else if (chCode == 9) out[0][i] = a + b;
                else { int m = (a << 1) | (b & 1); out[0][i] = (m + b) >> 1; out[1][i] = (m - b) >> 1; }
            }
        }
        return n;
    }

    private static void subframe(BitReader r, int[] x, int n, int bps) throws IOException {
        r.bits(1);
        int type = r.bits(6);
        int wasted = 0;
        if (r.bits(1) == 1) { wasted = 1; while (r.bits(1) == 0) wasted++; }
        bps -= wasted;
        if (type == 0) {
            int v = r.signed(bps);
            Arrays.fill(x, 0, n, v);
        } else if (type == 1) {
            for (int i = 0; i < n; i++) x[i] = r.signed(bps);
        } else if ((type & 0x38) == 0x08 && (type & 7) <= 4) {
            int order = type & 7;
            for (int i = 0; i < order; i++) x[i] = r.signed(bps);
            residual(r, x, n, order);
            for (int i = order; i < n; i++) {
                long p;
                switch (order) {
                    case 0: p = 0; break;
                    case 1: p = x[i - 1]; break;
                    case 2: p = 2L * x[i - 1] - x[i - 2]; break;
                    case 3: p = 3L * x[i - 1] - 3L * x[i - 2] + x[i - 3]; break;
                    default: p = 4L * x[i - 1] - 6L * x[i - 2] + 4L * x[i - 3] - x[i - 4];
                }
                x[i] = (int) (x[i] + p);
            }
        } else if ((type & 0x20) != 0) {
            int order = (type & 0x1F) + 1;
            for (int i = 0; i < order; i++) x[i] = r.signed(bps);
            int precision = r.bits(4) + 1, shift = r.signed(5);
            int[] coef = new int[order];
            for (int i = 0; i < order; i++) coef[i] = r.signed(precision);
            residual(r, x, n, order);
            for (int i = order; i < n; i++) {
                long sum = 0;
                for (int j = 0; j < order; j++) sum += (long) coef[j] * x[i - 1 - j];
                x[i] += (int) (sum >> shift);
            }
        } else {
            throw new IOException("FLAC subframe type " + type);
        }
        if (wasted > 0) for (int i = 0; i < n; i++) x[i] <<= wasted;
    }

    private static void residual(BitReader r, int[] x, int n, int order) throws IOException {
        int method = r.bits(2);
        if (method > 1) throw new IOException("FLAC residual method " + method);
        int paramBits = method == 0 ? 4 : 5, escape = method == 0 ? 15 : 31;
        int p = r.bits(4), parts = 1 << p, per = n >> p;
        for (int k = 0, at = order; k < parts; k++) {
            int end = (k + 1) * per;
            int param = r.bits(paramBits);
            if (param == escape) {
                int raw = r.bits(5);
                for (int i = at; i < end; i++) x[i] = raw == 0 ? 0 : r.signed(raw);
            } else {
                for (int i = at; i < end; i++) x[i] = r.rice(param);
            }
            at = end;
        }
    }

    /**
     * Checks a FLAC against the WAV it was made from: every sample equal, the MD5 right, every
     * CRC right. Streams both, so a long song needs no more memory than a frame.
     */
    public static void verify(File flac, File wav) throws IOException {
        final Wav.Header h = Wav.header(wav);
        final int bytes = h.bits / 8, frameBytes = h.frameBytes();
        try (final RandomAccessFile in = new RandomAccessFile(wav, "r")) {
            in.seek(h.dataStart);
            final byte[] raw = new byte[65536 * frameBytes];
            final long[] done = {0};
            Decoded d = decode(flac, (s, n) -> {
                in.readFully(raw, 0, n * frameBytes);
                for (int i = 0; i < n; i++) {
                    for (int c = 0; c < h.channels; c++) {
                        int p = i * frameBytes + c * bytes;
                        int v = bytes == 2 ? (short) ((raw[p] & 255) | raw[p + 1] << 8) : (raw[p] & 255) | (raw[p + 1] & 255) << 8 | raw[p + 2] << 16;
                        if (v != s[c][i]) throw new IOException("FLAC differs from the WAV at frame " + (done[0] + i));
                    }
                }
                done[0] += n;
            });
            if (d.rate != h.rate || d.channels != h.channels || d.bits != h.bits || d.frames != h.frames)
                throw new IOException("FLAC does not match the WAV's format");
            if (!d.md5Matches) throw new IOException("FLAC MD5 does not match its audio");
        }
    }

    private static int le32(byte[] b, int p) { return (b[p] & 255) | (b[p + 1] & 255) << 8 | (b[p + 2] & 255) << 16 | (b[p + 3] & 255) << 24; }

    // CRCs ----------------------------------------------------------------------------------------

    private static int crc8(byte[] b, int from, int to) {
        int crc = 0;
        for (int i = from; i < to; i++) {
            crc = CRC8[crc ^ (b[i] & 255)];
        }
        return crc;
    }

    private static int crc16(byte[] b, int from, int to) {
        int crc = 0;
        for (int i = from; i < to; i++) {
            crc = ((crc << 8) & 0xFFFF) ^ CRC16[((crc >> 8) ^ b[i]) & 0xFF];
        }
        return crc;
    }

    // Bits ----------------------------------------------------------------------------------------

    static final class BitWriter {
        byte[] buf = new byte[1 << 16];
        private int bytes;
        private long acc;
        private int fill;

        void reset() { bytes = 0; acc = 0; fill = 0; }
        int length() { return bytes; }

        void bits(int value, int n) {
            if (n == 0) return;
            acc = (acc << n) | (value & ((1L << n) - 1));
            fill += n;
            while (fill >= 8) {
                fill -= 8;
                put((byte) (acc >>> fill));
            }
            acc &= (1L << fill) - 1;
        }

        void rice(int v, int k) {
            int u = (v << 1) ^ (v >> 31);
            int q = u >>> k;
            while (q >= 32) { bits(0, 32); q -= 32; }
            bits(1, q + 1);
            if (k > 0) bits(u & ((1 << k) - 1), k);
        }

        void align() { if (fill > 0) bits(0, 8 - fill); }

        private void put(byte b) {
            if (bytes == buf.length) buf = Arrays.copyOf(buf, buf.length * 2);
            buf[bytes++] = b;
        }
    }

    /** Reads bits from a stream, keeping the frame CRCs as bytes go by. */
    static final class BitReader {
        private final InputStream in;
        // v0.9.5: reads the stream a block at a time and keeps the CRCs with lookup tables, instead of one
        // read() call and sixteen CRC steps for every byte.
        private final byte[] buf = new byte[1 << 16];
        private int pos, lim;
        private int cur, left;
        private int crc8, crc16;
        BitReader(InputStream in) { this.in = in; }

        private boolean fill() throws IOException {
            int n;
            do { n = in.read(buf, 0, buf.length); } while (n == 0);
            if (n < 0) { pos = lim = 0; return false; }
            pos = 0; lim = n;
            return true;
        }

        private void next() throws IOException {
            if (pos == lim && !fill()) throw new IOException("FLAC ended early");
            cur = buf[pos++] & 255;
            left = 8;
            crc8 = CRC8[crc8 ^ cur];
            crc16 = ((crc16 << 8) & 0xFFFF) ^ CRC16[((crc16 >> 8) ^ cur) & 0xFF];
        }

        int bits(int n) throws IOException {
            int v = 0;
            while (n > 0) {
                if (left == 0) next();
                int take = Math.min(n, left);
                v = (v << take) | ((cur >> (left - take)) & ((1 << take) - 1));
                left -= take;
                n -= take;
            }
            return v;
        }

        int signed(int n) throws IOException {
            if (n == 32) return bits(32);
            int v = bits(n);
            return (v << (32 - n)) >> (32 - n);
        }

        int rice(int k) throws IOException {
            int q = 0;
            while (true) {
                if (left == 0) next();
                int rest = cur & ((1 << left) - 1);
                if (rest == 0) { q += left; left = 0; continue; }
                int zeros = Integer.numberOfLeadingZeros(rest) - (32 - left);
                q += zeros;
                left -= zeros + 1;
                break;
            }
            int u = (q << k) | (k > 0 ? bits(k) : 0);
            return (u >>> 1) ^ -(u & 1);
        }

        void align() { left = 0; }
        /** At a frame boundary: whether the stream has ended. */
        boolean atEnd(InputStream s) throws IOException {
            if (left != 0) return false;
            return pos == lim && !fill();
        }
        void skipBytes(int n) throws IOException { for (int i = 0; i < n; i++) bits(8); }
        /** At the start of a frame, which is always on a byte boundary. */
        void startCrc() { crc8 = 0; crc16 = 0; }
        /** CRCs of this frame's bytes read so far (valid on a byte boundary). */
        int crc8() { return crc8; }
        int crc16() { return crc16; }
    }

    private static final int[] CRC8 = new int[256], CRC16 = new int[256];
    static {
        for (int i = 0; i < 256; i++) {
            int c = i;
            for (int k = 0; k < 8; k++) c = (c & 0x80) != 0 ? (c << 1 ^ 0x07) & 0xFF : (c << 1) & 0xFF;
            CRC8[i] = c;
            int d = i << 8;
            for (int k = 0; k < 8; k++) d = (d & 0x8000) != 0 ? (d << 1 ^ 0x8005) & 0xFFFF : (d << 1) & 0xFFFF;
            CRC16[i] = d;
        }
    }
}
