import com.dennis.masterroom.engine.Audio;
import com.dennis.masterroom.engine.Wav;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;

/**
 * WAV reader checks: every valid format decodes exactly, every damaged one is refused with a reason
 * and without a large allocation. Run under a small heap so a reader that trusted a bad header would
 * fail here:  java -Xmx64m -cp build/host WavChecks
 */
public final class WavChecks {
    private static int failed, passed;

    public static void main(String[] a) throws Exception {
        File dir = Files.createTempDirectory("wavchecks").toFile();

        // Valid formats: decoded values match the samples written, bit for bit.
        for (int rate : new int[]{44100, 48000, 96000, 192000}) {
            for (int ch = 1; ch <= 2; ch++) {
                valid(dir, "PCM 16", 1, 16, ch, rate, false);
                valid(dir, "PCM 24", 1, 24, ch, rate, false);
                valid(dir, "PCM 32", 1, 32, ch, rate, false);
                valid(dir, "float 32", 3, 32, ch, rate, false);
            }
        }
        valid(dir, "PCM 8", 1, 8, 2, 44100, false);
        valid(dir, "float 64", 3, 64, 2, 48000, false);
        valid(dir, "extensible PCM 24", 1, 24, 2, 48000, true);
        valid(dir, "extensible float 32", 3, 32, 2, 96000, true);

        // Written by Master Room itself: 24-bit read back is exact (the existing guarantee).
        Audio song = new Audio(48000, 48000);
        for (int i = 0; i < song.frames(); i++) { song.l[i] = (float) (0.5 * Math.sin(i * 0.01)); song.r[i] = (float) (0.4 * Math.cos(i * 0.013)); }
        File own = new File(dir, "own.wav");
        Wav.write(own, song, 24);
        Audio back = Wav.read(own), twice;
        File again = new File(dir, "again.wav");
        Wav.write(again, back, 24);
        twice = Wav.read(again);
        check("24-bit rewrite is exact", same(back, twice));
        Wav.Header h = Wav.header(own);
        check("header: frames, rate, start", h.frames == 48000 && h.rate == 48000 && h.dataStart == 44 && h.channels == 2 && h.bits == 24);

        // Chunks the reader must step over: zero-length, odd-length with pad byte, LIST before fmt.
        byte[] pcm = pcm16(1000, 2);
        byte[] junk = riff(cat(chunk("JUNK", new byte[0]), chunk("LIST", new byte[]{1, 2, 3}), fmt(1, 2, 44100, 16, false), chunk("data", pcm)));
        check("zero-length and odd chunks are skipped", read(junk).frames() == 1000);

        // Streamed recorders leave 0xFFFFFFFF as the data size: the audio runs to the end.
        byte[] streamed = riff(cat(fmt(1, 2, 44100, 16, false), sized("data", 0xFFFFFFFFL, pcm)));
        check("streamed data size reads to the end (file)", readFile(dir, streamed).frames() == 1000);
        check("streamed data size reads to the end (stream)", Wav.read(new ByteArrayInputStream(streamed)).frames() == 1000);

        // A partial last frame is dropped, as every reader does.
        byte[] partial = riff(cat(fmt(1, 2, 44100, 16, false), sized("data", pcm.length + 2, cat(pcm, new byte[]{1, 2}))));
        check("partial last frame dropped", read(partial).frames() == 1000);

        // Damaged files: refused with a reason.
        refused("truncated data", riff(cat(fmt(1, 2, 44100, 16, false), sized("data", pcm.length, java.util.Arrays.copyOf(pcm, pcm.length / 2)))), "cut short");
        refused("truncated data (stream)", streamOnly(riff(cat(fmt(1, 2, 44100, 16, false), sized("data", pcm.length, java.util.Arrays.copyOf(pcm, pcm.length / 2))))), "cut short");
        refused("enormous declared data", riff(cat(fmt(1, 2, 44100, 16, false), sized("data", 0x7FFFFFF0L, pcm))), "cut short");
        refused("enormous declared data (stream, small heap)", streamOnly(riff(cat(fmt(1, 2, 44100, 16, false), sized("data", 0xFFFFFFF0L, pcm)))), "cut short");
        refused("false chunk length before data", riff(cat(fmt(1, 2, 44100, 16, false), sized("LIST", 0x7FFFFFFFL, new byte[8]), chunk("data", pcm))), "damaged");
        refused("enormous fmt chunk", riff(sized("fmt ", 0x7FFFFFF0L, new byte[16])), "format chunk");
        refused("zero-length fmt chunk", riff(cat(chunk("fmt ", new byte[0]), chunk("data", pcm))), "format chunk");
        refused("short fmt chunk", riff(cat(chunk("fmt ", new byte[12]), chunk("data", pcm))), "format chunk");
        refused("extensible header too short", riff(cat(chunk("fmt ", shortExtensible()), chunk("data", pcm))), "extended");
        refused("extensible with unknown GUID", riff(cat(badGuid(), chunk("data", pcm))), "sub-format");
        refused("ADPCM", riff(cat(fmt(2, 2, 44100, 4, false), chunk("data", pcm))), "Unsupported");
        refused("12-bit PCM", riff(cat(fmt(1, 2, 44100, 12, false), chunk("data", pcm))), "Unsupported");
        refused("no channels", riff(cat(fmt(1, 0, 44100, 16, false), chunk("data", pcm))), "no channels");
        refused("six channels", riff(cat(fmt(1, 6, 48000, 16, false), chunk("data", pcm16(100, 6)))), "6 channels");
        refused("rate zero", riff(cat(fmt(1, 2, 0, 16, false), chunk("data", pcm))), "sample rate");
        refused("rate absurd", riff(cat(fmt(1, 2, 2000000000, 16, false), chunk("data", pcm))), "sample rate");
        refused("frame size wrong", riff(cat(withBlockAlign(fmt(1, 2, 44100, 16, false), 3), chunk("data", pcm))), "frame size");
        refused("data before fmt", riff(cat(chunk("data", pcm), fmt(1, 2, 44100, 16, false))), "no format chunk");
        refused("no data chunk", riff(fmt(1, 2, 44100, 16, false)), "no audio");
        refused("not RIFF", "hello there, not a wav at all".getBytes(), "Not a WAV");
        refused("RF64", cat("RF64".getBytes(), new byte[]{0, 0, 0, 0}, "WAVE".getBytes()), "RF64");
        refused("empty file", new byte[0], "too short");
        refused("header only", java.util.Arrays.copyOf(riff(fmt(1, 2, 44100, 16, false)), 20), "format");

        // The phone's length limit: refused with the most it can take, not cut.
        long keep = Wav.maxFrames;
        Wav.maxFrames = 500;
        refused("longer than the limit (file)", riff(cat(fmt(1, 2, 44100, 16, false), chunk("data", pcm))), "too long");
        refused("longer than the limit (stream to end)", streamOnly(riff(cat(fmt(1, 2, 44100, 16, false), sized("data", 0xFFFFFFFFL, pcm)))), "too long");
        Wav.maxFrames = keep;

        // The phone decoder's PCM conversion gives exactly what the WAV reader gives for the same bytes.
        int[][] kinds = {{com.dennis.masterroom.engine.Pcm.U8, 1, 8}, {com.dennis.masterroom.engine.Pcm.S16, 1, 16},
                {com.dennis.masterroom.engine.Pcm.S24, 1, 24}, {com.dennis.masterroom.engine.Pcm.S32, 1, 32}, {com.dennis.masterroom.engine.Pcm.F32, 3, 32}};
        for (int[] k : kinds) {
            for (int ch = 1; ch <= 2; ch++) {
                int frames = 3000, fb = ch * k[2] / 8;
                byte[] data = new byte[frames * fb];
                java.util.Random rnd = new java.util.Random(k[0] * 7 + ch);
                if (k[1] == 3) { ByteBuffer fbuf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN); for (int i = 0; i < frames * ch; i++) fbuf.putFloat((float) (rnd.nextDouble() * 2 - 1)); }
                else rnd.nextBytes(data);
                Audio viaWav = Wav.read(new ByteArrayInputStream(riff(cat(fmt(k[1], ch, 48000, k[2], false), chunk("data", data)))));
                // Split the bytes at an awkward place, as decoder buffers can be.
                Audio viaPcm = new Audio(frames, 48000);
                ByteBuffer whole = ByteBuffer.wrap(data);
                int cut = (frames / 3) * fb + 1;
                ByteBuffer first = ByteBuffer.wrap(data, 0, cut);
                int got = com.dennis.masterroom.engine.Pcm.convert(first, k[0], ch, viaPcm.l, viaPcm.r, 0, frames);
                boolean leftPartial = fb == 1 ? first.remaining() == 0 : first.remaining() == 1;
                ByteBuffer rest = ByteBuffer.wrap(data, got * fb, data.length - got * fb);
                got += com.dennis.masterroom.engine.Pcm.convert(rest, k[0], ch, viaPcm.l, viaPcm.r, got, frames - got);
                check("decoder PCM kind " + k[0] + " (" + k[2] + " bit), " + ch + " ch: same as WAV reader, partial frame held back",
                        got == frames && leftPartial && same(viaWav, viaPcm));
            }
        }

        for (File f : dir.listFiles()) f.delete();
        dir.delete();
        System.out.println(failed == 0 ? "WAV CHECKS PASSED (" + passed + ")" : "WAV CHECKS FAILED: " + failed);
        if (failed > 0) System.exit(1);
    }

    // Valid files ------------------------------------------------------------------------------

    private static void valid(File dir, String what, int format, int bits, int ch, int rate, boolean ext) throws Exception {
        int frames = 4096;
        double[][] want = new double[2][frames];
        ByteBuffer b = ByteBuffer.allocate(frames * ch * bits / 8).order(ByteOrder.LITTLE_ENDIAN);
        java.util.Random r = new java.util.Random(bits * 31 + ch);
        for (int i = 0; i < frames; i++) {
            for (int c = 0; c < ch; c++) {
                double x = Math.max(-1, Math.min(1 - 1e-9, (r.nextDouble() * 2 - 1)));
                double v;
                if (format == 3 && bits == 32) { float f = (float) x; b.putFloat(f); v = f; }
                else if (format == 3) { b.putDouble(x); v = (float) x; }
                else if (bits == 8) { int q = (int) Math.floor(x * 128) + 128; b.put((byte) q); v = (q - 128) / 128f; }
                else if (bits == 16) { int q = (int) Math.floor(x * 32768); b.putShort((short) q); v = q / 32768f; }
                else if (bits == 24) { int q = (int) Math.floor(x * 8388608); b.put((byte) q); b.put((byte) (q >> 8)); b.put((byte) (q >> 16)); v = q / 8388608f; }
                else { int q = (int) Math.floor(x * 2147483647.0); b.putInt(q); v = (float) (q / 2147483648.0); }
                want[c][i] = v;
            }
        }
        byte[] file = riff(cat(fmt(format, ch, rate, bits, ext), chunk("data", b.array())));
        Audio got = readFile(dir, file), streamed = Wav.read(new ByteArrayInputStream(file)), unknown = Wav.read(streamOnly(file));
        boolean ok = got.frames() == frames && got.rate == rate && same(got, streamed) && same(got, unknown);
        for (int i = 0; ok && i < frames; i++) {
            float l = (float) want[0][i], rr = (float) want[ch > 1 ? 1 : 0][i];
            ok = got.l[i] == l && got.r[i] == rr;
        }
        check(what + (ext ? "" : "") + ", " + (ch == 1 ? "mono" : "stereo") + ", " + rate + " Hz: exact", ok);
    }

    // Helpers ----------------------------------------------------------------------------------

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (ok) passed++; else failed++;
    }

    private static void refused(String what, Object file, String reason) {
        try {
            if (file instanceof byte[]) {
                File dir = Files.createTempDirectory("wavbad").toFile();
                try {
                    readFile(dir, (byte[]) file);
                    check(what + ": refused (file)", false);
                    return;
                } catch (IOException e) {
                    boolean said = e.getMessage() != null && e.getMessage().contains(reason);
                    if (!said) System.out.println("       said: " + e.getMessage());
                    check(what + ": refused (file) with a reason", said);
                } finally {
                    for (File f : dir.listFiles()) f.delete();
                    dir.delete();
                }
                try {
                    Wav.header(writeTemp((byte[]) file));
                    check(what + ": refused by the player's header reader", false);
                } catch (IOException e) {
                    check(what + ": refused by the player's header reader", true);
                }
            } else {
                Wav.read((InputStream) file);
                check(what + ": refused (stream)", false);
            }
        } catch (IOException e) {
            boolean said = e.getMessage() != null && e.getMessage().contains(reason);
            if (!said) System.out.println("       said: " + e.getMessage());
            check(what + ": refused (stream) with a reason", said);
        } catch (Throwable t) {
            System.out.println("       threw: " + t);
            check(what + ": refused cleanly", false);
        }
    }

    private static File writeTemp(byte[] b) throws IOException {
        File f = File.createTempFile("wavbad", ".wav");
        f.deleteOnExit();
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(b); }
        return f;
    }

    private static Audio read(byte[] b) throws IOException { return Wav.read(new ByteArrayInputStream(b), b.length); }

    private static Audio readFile(File dir, byte[] b) throws IOException {
        File f = new File(dir, "t" + System.nanoTime() + ".wav");
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(b); }
        try { return Wav.read(f); } finally { f.delete(); }
    }

    /** A stream that hides its length, like a content provider that cannot say. */
    private static InputStream streamOnly(byte[] b) {
        return new java.io.FilterInputStream(new ByteArrayInputStream(b)) {
            @Override public int available() { return 0; }
        };
    }

    private static boolean same(Audio a, Audio b) {
        if (a.frames() != b.frames() || a.rate != b.rate) return false;
        for (int i = 0; i < a.frames(); i++) if (Float.floatToRawIntBits(a.l[i]) != Float.floatToRawIntBits(b.l[i]) || Float.floatToRawIntBits(a.r[i]) != Float.floatToRawIntBits(b.r[i])) return false;
        return true;
    }

    private static byte[] pcm16(int frames, int ch) {
        ByteBuffer b = ByteBuffer.allocate(frames * ch * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < frames * ch; i++) b.putShort((short) (Math.sin(i * 0.05) * 9000));
        return b.array();
    }

    private static byte[] fmt(int format, int ch, long rate, int bits, boolean ext) {
        ByteBuffer b = ByteBuffer.allocate(ext ? 40 : 16).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) (ext ? 0xFFFE : format)).putShort((short) ch).putInt((int) rate)
                .putInt((int) (rate * ch * bits / 8)).putShort((short) (ch * bits / 8)).putShort((short) bits);
        if (ext) {
            b.putShort((short) 22).putShort((short) bits).putInt(ch == 2 ? 3 : 4);
            b.putShort((short) format).put(new byte[]{0, 0, 0, 0, 0x10, 0, (byte) 0x80, 0, 0, (byte) 0xAA, 0, 0x38, (byte) 0x9B, 0x71});
        }
        return chunk("fmt ", b.array());
    }

    private static byte[] withBlockAlign(byte[] fmtChunk, int align) {
        byte[] c = fmtChunk.clone();
        c[8 + 12] = (byte) align; c[8 + 13] = 0;
        return c;
    }

    private static byte[] shortExtensible() {
        ByteBuffer b = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) 0xFFFE).putShort((short) 2).putInt(48000).putInt(48000 * 6).putShort((short) 6).putShort((short) 24).putShort((short) 0);
        return b.array();
    }

    private static byte[] badGuid() {
        byte[] c = fmt(1, 2, 48000, 24, true);
        c[8 + 30] = 0x55;
        return c;
    }

    private static byte[] chunk(String id, byte[] body) { return sized(id, body.length, body); }

    private static byte[] sized(String id, long size, byte[] body) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(id.getBytes(), 0, 4);
        o.write((int) size); o.write((int) (size >> 8)); o.write((int) (size >> 16)); o.write((int) (size >> 24));
        o.write(body, 0, body.length);
        if ((body.length & 1) == 1 && size == body.length) o.write(0);
        return o.toByteArray();
    }

    private static byte[] riff(byte[] body) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write("RIFF".getBytes(), 0, 4);
        int size = body.length + 4;
        o.write(size); o.write(size >> 8); o.write(size >> 16); o.write(size >> 24);
        o.write("WAVE".getBytes(), 0, 4);
        o.write(body, 0, body.length);
        return o.toByteArray();
    }

    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }
}
