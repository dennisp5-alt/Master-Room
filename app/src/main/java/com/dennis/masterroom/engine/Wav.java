package com.dennis.masterroom.engine;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Random;

/**
 * WAV reading (8, 16, 24, 32-bit PCM and 32, 64-bit float, plain or extensible) and dithered writing.
 * Every header is checked before anything is allocated: chunk sizes must fit the file, the format
 * chunk must be a sane size, and the declared audio must actually be there. A file that is cut short
 * or damaged is refused with a reason, never quietly shortened. More than two channels is refused
 * rather than having channels dropped without a word.
 */
public final class Wav {
    private Wav() {}

    /** Largest format chunk accepted. Extensible headers are 40 bytes; this leaves room for vendor extras. */
    static final int MAX_FMT = 4096;
    /**
     * Most frames one file may hold. The phone sets this from its tested memory budget; the desktop
     * leaves it at what a Java array can hold.
     */
    public static volatile long maxFrames = Integer.MAX_VALUE - 16;
    /** The 14 bytes every KSDATAFORMAT sub-format GUID ends with, after the 2-byte format code. */
    private static final int[] GUID_TAIL = {0, 0, 0, 0, 0x10, 0, 0x80, 0, 0, 0xAA, 0, 0x38, 0x9B, 0x71};
    /** Data size written by recorders that stream and never come back to fill it in: the audio runs to the end. */
    private static final long STREAMED = 0xFFFFFFFFL;

    /** Where the samples sit in a file, for the comparison player. */
    public static final class Header {
        public int format, channels, rate, bits;
        public long dataStart, frames;
        /** Bytes of audio; -1 when it runs to the end of a stream of unknown length. */
        long dataBytes;
        public int frameBytes() { return channels * bits / 8; }
    }

    public static Header header(File f) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(f), 1 << 14)) {
            return parse(in, f.length());
        }
    }

    /** Decodes raw frames as read from the data chunk into stereo floats. */
    public static void decode(Header h, byte[] b, int frames, float[] l, float[] r) {
        int bytes = h.bits / 8, step = h.frameBytes();
        for (int i = 0; i < frames; i++) {
            int p = i * step;
            l[i] = sample(b, p, h.bits, h.format);
            r[i] = h.channels > 1 ? sample(b, p + bytes, h.bits, h.format) : l[i];
        }
    }

    public static Audio read(File f) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(f), 1 << 16)) { return read(in, f.length()); }
    }

    /** A stream whose length is not known: memory grows with the audio actually read. */
    public static Audio read(InputStream in) throws IOException { return read(in, -1); }

    /** @param length bytes in the whole stream, or -1 if not known */
    public static Audio read(InputStream in, long length) throws IOException { return read(in, length, null); }

    /** As read, and copies the file's format into into (when given), so the caller can say what the source is. */
    public static Audio read(InputStream in, long length, Header into) throws IOException {
        Header h = parse(in, length);
        if (into != null) { into.format = h.format; into.channels = h.channels; into.rate = h.rate; into.bits = h.bits; into.dataStart = h.dataStart; into.frames = h.frames; }
        int bits = h.bits, format = h.format, channels = h.channels;
        int bytes = bits / 8, frameBytes = h.frameBytes();
        // Known size (checked against the file): allocate once. Unknown or unproven: grow as it arrives.
        long declared = h.frames;
        boolean proven = length >= 0 && declared >= 0;
        int cap = (int) (proven ? declared : Math.min(Math.min(declared < 0 ? Long.MAX_VALUE : declared, 1 << 20), maxFrames));
        float[] l = new float[cap], r = new float[cap];
        byte[] buf = new byte[frameBytes * 8192];
        long done = 0;
        while (declared < 0 || done < declared) {
            int want = (int) Math.min(8192, declared < 0 ? 8192 : declared - done);
            int need = want * frameBytes, got = 0;
            while (got < need) {
                int n = in.read(buf, got, need - got);
                if (n < 0) break;
                got += n;
            }
            int whole = got / frameBytes;
            if (done + whole > maxFrames) throw tooLong(done + whole, h.rate);
            if (done + whole > cap) {
                long grown = Math.min(Math.max(done + whole, (long) cap * 2), declared < 0 ? maxFrames : declared);
                l = java.util.Arrays.copyOf(l, (int) grown);
                r = java.util.Arrays.copyOf(r, (int) grown);
                cap = (int) grown;
            }
            int at = (int) done;
            for (int i = 0; i < whole; i++) {
                int p = i * frameBytes;
                l[at + i] = sample(buf, p, bits, format);
                r[at + i] = channels > 1 ? sample(buf, p + bytes, bits, format) : l[at + i];
            }
            done += whole;
            if (whole < want) {
                if (declared >= 0) throw cutShort(declared * frameBytes, done * frameBytes + got % frameBytes);
                break;
            }
        }
        if (done < cap) {
            l = java.util.Arrays.copyOf(l, (int) done);
            r = java.util.Arrays.copyOf(r, (int) done);
        }
        return new Audio(l, r, h.rate);
    }

    /** Reads up to the start of the audio, checking every size on the way. */
    static Header parse(InputStream in, long length) throws IOException {
        byte[] head = new byte[12];
        fill(in, head, 12, "This file is too short to be a WAV");
        if (tag(head, 0, "RF64")) throw new IOException("This is an RF64 WAV (over 4 GB), which Master Room does not open");
        if (!tag(head, 0, "RIFF") || !tag(head, 8, "WAVE")) throw new IOException("Not a WAV file");
        Header h = new Header();
        boolean haveFmt = false;
        int blockAlign = 0;
        long pos = 12;
        byte[] chunk = new byte[8];
        while (true) {
            if (length >= 0 && pos + 8 > length) throw new IOException(haveFmt ? "This WAV has no audio in it" : "This WAV has no format chunk");
            fill(in, chunk, 8, haveFmt ? "This WAV ended before its audio" : "This WAV has no format chunk");
            pos += 8;
            long size = u32(chunk, 4), pad = size & 1;
            if (tag(chunk, 0, "fmt ")) {
                if (size < 16 || size > MAX_FMT) throw new IOException("This WAV's format chunk is damaged (" + size + " bytes)");
                if (length >= 0 && pos + size > length) throw new IOException("This WAV's format chunk runs past the end of the file");
                byte[] fmt = new byte[(int) size];
                fill(in, fmt, fmt.length, "This WAV's format chunk is cut short");
                h.format = u16(fmt, 0); h.channels = u16(fmt, 2);
                long rate = u32(fmt, 4);
                blockAlign = u16(fmt, 12); h.bits = u16(fmt, 14);
                if (h.format == 0xFFFE) {
                    if (size < 40 || u16(fmt, 16) < 22) throw new IOException("This WAV's extended format header is damaged");
                    for (int i = 0; i < GUID_TAIL.length; i++) {
                        if ((fmt[26 + i] & 255) != GUID_TAIL[i]) throw new IOException("This WAV uses a sub-format Master Room does not know");
                    }
                    h.format = u16(fmt, 24);
                }
                if (rate < 8000 || rate > 768000) throw new IOException("This WAV's sample rate (" + rate + " Hz) is not one Master Room can use");
                h.rate = (int) rate;
                haveFmt = true;
                if (pad == 1) skip(in, 1);
                pos += size + pad;
            } else if (tag(chunk, 0, "data")) {
                if (!haveFmt) throw new IOException("This WAV has no format chunk before its audio");
                check(h, blockAlign);
                h.dataStart = pos;
                long available = length >= 0 ? length - pos : -1;
                if (size == STREAMED) {
                    h.dataBytes = available;
                } else {
                    // A partial last frame is normal and dropped; anything more missing means the file is cut short.
                    if (available >= 0 && size - available >= h.frameBytes()) throw cutShort(size, available);
                    h.dataBytes = available >= 0 ? Math.min(size, available) : size;
                }
                h.frames = h.dataBytes < 0 ? -1 : h.dataBytes / h.frameBytes();
                if (h.frames > maxFrames) throw tooLong(h.frames, h.rate);
                return h;
            } else {
                if (length >= 0 && pos + size + pad > length) throw new IOException("This WAV is damaged: a chunk runs past the end of the file and there is no audio before it");
                skip(in, size + pad);
                pos += size + pad;
            }
        }
    }

    private static void check(Header h, int blockAlign) throws IOException {
        if (h.channels < 1) throw new IOException("This WAV says it has no channels");
        if (h.channels > 2) throw new IOException("This WAV has " + h.channels + " channels. Master Room works in stereo: export a stereo or mono mix and load that");
        boolean pcm = h.format == 1 && (h.bits == 8 || h.bits == 16 || h.bits == 24 || h.bits == 32);
        boolean flt = h.format == 3 && (h.bits == 32 || h.bits == 64);
        if (!pcm && !flt) throw new IOException("Unsupported WAV: " + kind(h.format) + ", " + h.bits + " bit");
        if (blockAlign != h.frameBytes()) throw new IOException("This WAV's header is damaged (frame size " + blockAlign + " for " + h.channels + " x " + h.bits + " bit)");
    }

    private static String kind(int format) {
        switch (format) {
            case 1: return "PCM";
            case 2: return "ADPCM";
            case 3: return "float";
            case 6: return "A-law";
            case 7: return "mu-law";
            case 0x11: return "IMA ADPCM";
            case 0x55: return "MP3 in WAV";
            default: return "format " + format;
        }
    }

    /** The message when a file holds more than the phone can work on. */
    public static IOException tooLong(long frames, int rate) {
        double minutes = frames / (double) Math.max(1, rate) / 60, most = maxFrames / (double) Math.max(1, rate) / 60;
        return new IOException(String.format(java.util.Locale.US,
                "This file is too long to master here (%.1f minutes at %.1f kHz). The most is %.1f minutes at this sample rate",
                minutes, rate / 1000.0, most));
    }

    private static IOException cutShort(long promised, long held) {
        return new IOException(String.format(java.util.Locale.US,
                "This WAV is cut short: it should hold %.1f MB of audio but only %.1f MB is there. It may not have finished copying or downloading",
                promised / 1048576.0, Math.max(0, held) / 1048576.0));
    }

    private static float sample(byte[] b, int p, int bits, int format) {
        if (format == 3 && bits == 64) {
            long v = 0;
            for (int k = 7; k >= 0; k--) v = v << 8 | (b[p + k] & 255);
            return (float) Double.longBitsToDouble(v);
        }
        if (bits == 8) return ((b[p] & 255) - 128) / 128f;
        if (format == 3) return Float.intBitsToFloat((b[p] & 255) | (b[p + 1] & 255) << 8 | (b[p + 2] & 255) << 16 | b[p + 3] << 24);
        if (bits == 16) return ((b[p] & 255) | b[p + 1] << 8) / 32768f;
        if (bits == 24) return ((b[p] & 255) | (b[p + 1] & 255) << 8 | b[p + 2] << 16) / 8388608f;
        return (float) (((b[p] & 255) | (b[p + 1] & 255) << 8 | (b[p + 2] & 255) << 16 | b[p + 3] << 24) / 2147483648.0);
    }

    /**
     * Writes PCM with triangular dither; 16-bit also gets gentle noise shaping. At 24-bit a sample already on
     * the 24-bit grid (a 24-bit source written again, digital silence) needs no rounding, so it gets no dither
     * and is written exactly as it is; everything else is dithered as before.
     */
    public static void write(File f, Audio a, int bits) throws IOException {
        if (bits != 16 && bits != 24) throw new IOException("bits");
        int frames = a.frames(), bytes = bits / 8;
        long data = (long) frames * 2 * bytes;
        Random rnd = new Random(0x4D524F4FL + frames);
        double scale = bits == 16 ? 32768.0 : 8388608.0, max = scale - 1;
        boolean shape = bits == 16;
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(f), 1 << 16)) {
            DataOutputStream d = new DataOutputStream(out);
            ascii(d, "RIFF"); le32(d, 36 + data); ascii(d, "WAVEfmt "); le32(d, 16); le16(d, 1); le16(d, 2);
            le32(d, a.rate); le32(d, (long) a.rate * 2 * bytes); le16(d, 2 * bytes); le16(d, bits);
            ascii(d, "data"); le32(d, data);
            double[] e1 = new double[2], e2 = new double[2];
            byte[] buf = new byte[8192 * 2 * bytes];
            int p = 0;
            for (int i = 0; i < frames; i++) {
                for (int c = 0; c < 2; c++) {
                    double x = (c == 0 ? a.l[i] : a.r[i]) * scale;
                    double wanted = shape ? x - 1.2 * e1[c] + 0.5 * e2[c] : x;
                    double tpdf = rnd.nextDouble() - rnd.nextDouble();
                    double q = !shape && wanted == Math.rint(wanted) ? wanted : Math.rint(wanted + tpdf);
                    if (q > max) q = max; else if (q < -scale) q = -scale;
                    e2[c] = e1[c]; e1[c] = q - wanted;
                    int v = (int) q;
                    buf[p++] = (byte) v; buf[p++] = (byte) (v >> 8);
                    if (bytes == 3) buf[p++] = (byte) (v >> 16);
                }
                if (p == buf.length) { d.write(buf, 0, p); p = 0; }
            }
            d.write(buf, 0, p);
            d.flush();
        }
    }

    private static void ascii(DataOutputStream d, String s) throws IOException { d.writeBytes(s); }
    private static void le16(DataOutputStream d, int v) throws IOException { d.write(v); d.write(v >> 8); }
    private static void le32(DataOutputStream d, long v) throws IOException { d.write((int) v); d.write((int) (v >> 8)); d.write((int) (v >> 16)); d.write((int) (v >> 24)); }
    private static boolean tag(byte[] b, int p, String t) { for (int i = 0; i < 4; i++) if (b[p + i] != t.charAt(i)) return false; return true; }
    private static int u16(byte[] b, int p) { return (b[p] & 255) | (b[p + 1] & 255) << 8; }
    private static long u32(byte[] b, int p) { return (b[p] & 255L) | (b[p + 1] & 255L) << 8 | (b[p + 2] & 255L) << 16 | (b[p + 3] & 255L) << 24; }
    private static void fill(InputStream in, byte[] b, int n, String early) throws IOException {
        int got = 0;
        while (got < n) { int r = in.read(b, got, n - got); if (r < 0) throw new IOException(early); got += r; }
    }
    private static void skip(InputStream in, long n) throws IOException {
        while (n > 0) {
            long s = in.skip(n);
            if (s <= 0) { if (in.read() < 0) throw new IOException("This WAV ended before its audio"); s = 1; }
            n -= s;
        }
    }
}
