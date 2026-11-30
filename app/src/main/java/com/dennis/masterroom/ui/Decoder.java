package com.dennis.masterroom.ui;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import com.dennis.masterroom.engine.Audio;
import com.dennis.masterroom.engine.Flac;
import com.dennis.masterroom.engine.Pcm;
import com.dennis.masterroom.engine.SourceInfo;
import com.dennis.masterroom.engine.Wav;

import java.io.BufferedInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Opens a WAV directly; anything else the phone can decode goes through MediaCodec.
 *
 * Memory grows with the audio actually decoded, in fixed blocks, and stops at the phone's length
 * limit (Wav.maxFrames) with a clear message. The output encoding, rate and channel count are read
 * from the decoder's own output format (also when it never announces a change), and the encoding is
 * converted by what it is (8, 16, 24 or 32-bit integer, or float), never guessed from its size.
 * Mono and stereo are accepted; more channels are refused rather than having some dropped.
 */
final class Decoder {
    private Decoder() {}

    // android.media.AudioFormat encodings, as numbers so the code reads the same on every SDK level.
    static final int ENCODING_PCM_16BIT = 2, ENCODING_PCM_8BIT = 3, ENCODING_PCM_FLOAT = 4,
            ENCODING_PCM_24BIT_PACKED = 21, ENCODING_PCM_32BIT = 22;
    private static final int BLOCK = 1 << 16, WAIT_US = 10000;
    /** After the input has all gone in: this many empty waits (10 ms each) means the decoder has stalled. */
    private static final int STALL_LIMIT = 1000;

    static Audio open(Context c, Uri uri) throws IOException { return open(c, uri, null); }

    /** @param info filled with what the file really is (codec, rate, bits, channels), when given */
    static Audio open(Context c, Uri uri, SourceInfo info) throws IOException {
        try {
            AssetFileDescriptor afd = c.getContentResolver().openAssetFileDescriptor(uri, "r");
            if (afd == null) throw new IOException("Could not open that file");
            try {
                long length = afd.getLength();
                try (InputStream raw = afd.createInputStream()) {
                    InputStream in = new BufferedInputStream(raw, 1 << 16);
                    in.mark(16);
                    byte[] head = new byte[12];
                    int got = 0;
                    while (got < 12) { int n = in.read(head, got, 12 - got); if (n < 0) break; got += n; }
                    in.reset();
                    if (got == 12 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                            && head[8] == 'W' && head[9] == 'A' && head[10] == 'V' && head[11] == 'E') {
                        Wav.Header h = new Wav.Header();
                        Audio a = Wav.read(in, length >= 0 ? length : -1, h);
                        if (info != null) {
                            info.codec = "WAV"; info.rate = h.rate; info.channels = h.channels; info.bits = h.bits;
                            info.floating = h.format == 3; info.lossy = false;
                            info.measure(a);
                        }
                        return a;
                    }
                    if (got == 12 && head[0] == 'R' && head[1] == 'F' && head[2] == '6' && head[3] == '4') {
                        return Wav.read(in, -1);
                    }
                }
            } finally {
                afd.close();
            }
            // FLAC goes through the app's own decoder: exact, every bit depth, the same on every phone
            // (some Android versions hand FLAC over as already-decoded 16-bit PCM).
            if (isFlac(c, uri)) {
                Flac.Decoded f = new Flac.Decoded();
                Audio a;
                try (InputStream raw = c.getContentResolver().openInputStream(uri)) {
                    if (raw == null) throw new IOException("Could not open that file");
                    a = Flac.read(new BufferedInputStream(raw, 1 << 16), Wav.maxFrames, f);
                }
                if (info != null) {
                    info.codec = "FLAC"; info.rate = f.rate; info.channels = f.channels; info.bits = f.bits; info.lossy = false;
                    info.measure(a);
                }
                return a;
            }
            Audio a = decode(c, uri, info);
            if (info != null) info.measure(a);
            return a;
        } catch (SecurityException | FileNotFoundException e) {
            throw gone(e);
        }
    }

    /** The message when a file chosen earlier can no longer be reached. */
    static IOException gone(Exception e) {
        return new IOException("Master Room can no longer open that file. It may have been moved, renamed or deleted, "
                + "or its permission removed. Pick it again", e);
    }

    static IOException multichannel(int channels) {
        return new IOException("This file has " + channels + " channels. Master Room works in stereo: export a stereo or mono mix and load that");
    }

    /** Android encoding to the engine's PCM kind, or an error for anything else. */
    static int kindOf(int encoding) throws IOException {
        switch (encoding) {
            case ENCODING_PCM_16BIT: return Pcm.S16;
            case ENCODING_PCM_8BIT: return Pcm.U8;
            case ENCODING_PCM_FLOAT: return Pcm.F32;
            case ENCODING_PCM_24BIT_PACKED: return Pcm.S24;
            case ENCODING_PCM_32BIT: return Pcm.S32;
            default: throw new IOException("The phone's decoder gave audio in a form Master Room does not read (PCM encoding " + encoding + ")");
        }
    }

    private static Audio decode(Context c, Uri uri, SourceInfo info) throws IOException {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(c, uri, null);
            MediaFormat format = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { ex.selectTrack(i); format = f; break; }
            }
            if (format == null) throw new IOException("No audio in that file");
            int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            if (channels > 2) throw multichannel(channels);
            String mime = format.getString(MediaFormat.KEY_MIME);
            long durationUs = format.containsKey(MediaFormat.KEY_DURATION) ? format.getLong(MediaFormat.KEY_DURATION) : -1;
            if (durationUs > 0) {
                long expected = durationUs * rate / 1000000L;
                // Durations in headers are approximate: refuse early only when clearly over.
                if (expected > Wav.maxFrames + rate) throw Wav.tooLong(expected, rate);
            }
            if (info != null) {
                info.codec = SourceInfo.mimeCodec(mime);
                info.rate = rate; info.channels = channels;
                info.lossy = !SourceInfo.lossless(info.codec);
                if (info.lossy) info.kbps = kbps(c, uri, format, durationUs);
            }
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();
            Out out = new Out(rate);
            boolean inputDone = false, outputDone = false, known = false;
            int idle = 0;
            MediaCodec.BufferInfo buf = new MediaCodec.BufferInfo();
            while (!outputDone) {
                if (!inputDone) {
                    int id = codec.dequeueInputBuffer(WAIT_US);
                    if (id >= 0) {
                        ByteBuffer b = codec.getInputBuffer(id);
                        int size = b == null ? -1 : ex.readSampleData(b, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(id, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(id, 0, size, Math.max(0, ex.getSampleTime()), 0);
                            ex.advance();
                        }
                    }
                }
                int id = codec.dequeueOutputBuffer(buf, WAIT_US);
                if (id == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    out.format(codec.getOutputFormat());
                    known = true;
                    idle = 0;
                } else if (id >= 0) {
                    idle = 0;
                    // Some decoders hand over audio without announcing its format first.
                    if (!known) { out.format(codec.getOutputFormat(id)); known = true; }
                    ByteBuffer b = codec.getOutputBuffer(id);
                    if (b != null && buf.size > 0) {
                        b.limit(buf.offset + buf.size);
                        b.position(buf.offset);
                        out.take(b);
                    }
                    codec.releaseOutputBuffer(id, false);
                    if ((buf.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                } else if (inputDone && ++idle > STALL_LIMIT) {
                    throw new IOException("The phone's decoder stopped partway through this file. It may be damaged");
                }
            }
            if (out.frames == 0) throw new IOException("No audio could be decoded from that file. It may be damaged");
            if (info != null && !info.lossy && out.kind == Pcm.S16) info.decodedBits = 16;
            return out.audio();
        } catch (IllegalStateException e) {
            // MediaCodec.CodecException and decoders that give up on damaged data.
            throw new IOException("This file could not be decoded. It may be damaged or in a form the phone cannot read", e);
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (RuntimeException ignored) { }
                try { codec.release(); } catch (RuntimeException ignored) { }
            }
            ex.release();
        }
    }

    /** Whether the file is FLAC, looking past an ID3 tag if there is one. */
    private static boolean isFlac(Context c, Uri uri) {
        try (InputStream raw = c.getContentResolver().openInputStream(uri)) {
            if (raw == null) return false;
            InputStream in = new BufferedInputStream(raw, 1 << 12);
            byte[] h = new byte[10];
            int got = read(in, h);
            if (got >= 4 && h[0] == 'f' && h[1] == 'L' && h[2] == 'a' && h[3] == 'C') return true;
            if (got < 10 || h[0] != 'I' || h[1] != 'D' || h[2] != '3') return false;
            long size = ((h[6] & 0x7F) << 21) | ((h[7] & 0x7F) << 14) | ((h[8] & 0x7F) << 7) | (h[9] & 0x7F);
            if ((h[5] & 0x10) != 0) size += 10;
            while (size > 0) { long k = in.skip(size); if (k <= 0) return false; size -= k; }
            byte[] m = new byte[4];
            return read(in, m) == 4 && m[0] == 'f' && m[1] == 'L' && m[2] == 'a' && m[3] == 'C';
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static int read(InputStream in, byte[] b) throws IOException {
        int got = 0;
        while (got < b.length) { int n = in.read(b, got, b.length - got); if (n < 0) break; got += n; }
        return got;
    }

    /** A lossy file's bit rate: from the decoder's format, else the file size over its length. */
    private static int kbps(Context c, Uri uri, MediaFormat f, long durationUs) {
        if (f.containsKey(MediaFormat.KEY_BIT_RATE)) return Math.round(f.getInteger(MediaFormat.KEY_BIT_RATE) / 1000f);
        if (durationUs <= 0) return 0;
        try (AssetFileDescriptor afd = c.getContentResolver().openAssetFileDescriptor(uri, "r")) {
            long bytes = afd == null ? -1 : afd.getLength();
            return bytes <= 0 ? 0 : (int) Math.round(bytes * 8.0 / (durationUs / 1e6) / 1000);
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    /** Decoded audio gathered in fixed blocks, so nothing big is allocated up front or copied as it grows. */
    static final class Out {
        private final List<float[]> ls = new ArrayList<>(), rs = new ArrayList<>();
        private float[] l, r;
        private int at = BLOCK, channels = 2, rate;
        int kind = Pcm.S16;
        long frames;
        /** A frame split across two decoder buffers waits here for its other part. */
        private final ByteBuffer split = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);

        Out(int rate) { this.rate = rate; split.limit(0); }

        /** Takes the encoding, rate and channels from the decoder's output format. */
        void format(MediaFormat f) throws IOException {
            // With no encoding given, Android's documented default is 16-bit.
            int encoding = f.containsKey(MediaFormat.KEY_PCM_ENCODING) ? f.getInteger(MediaFormat.KEY_PCM_ENCODING) : ENCODING_PCM_16BIT;
            int ch = f.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : channels;
            int sr = f.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? f.getInteger(MediaFormat.KEY_SAMPLE_RATE) : rate;
            set(kindOf(encoding), ch, sr);
        }

        void set(int kind, int ch, int sr) throws IOException {
            if (ch > 2) throw multichannel(ch);
            if (ch < 1) throw new IOException("The phone's decoder reported no channels");
            if (sr != rate && frames > 0) throw new IOException("This file changes sample rate partway through, which Master Room cannot follow");
            if (split.remaining() > 0 && (kind != this.kind || ch != channels)) split.limit(0);
            this.kind = kind; channels = ch; rate = sr;
        }

        void take(ByteBuffer b) throws IOException {
            b.order(ByteOrder.LITTLE_ENDIAN);
            int frameBytes = Pcm.bytes(kind) * channels;
            if (split.remaining() > 0) {
                // Complete the frame left over from the last buffer.
                int have = split.limit();
                split.limit(frameBytes);
                split.position(have);
                while (split.hasRemaining() && b.hasRemaining()) split.put(b.get());
                if (split.hasRemaining()) { split.limit(split.position()); split.position(0); return; }
                split.flip();
                room();
                at += Pcm.convert(split, kind, channels, l, r, at, 1);
                frames++;
                split.clear().limit(0);
            }
            while (b.remaining() >= frameBytes) {
                room();
                int n = Pcm.convert(b, kind, channels, l, r, at, BLOCK - at);
                at += n;
                frames += n;
            }
            if (b.hasRemaining()) {
                split.clear();
                split.put(b);
                split.flip();
            }
        }

        private void room() throws IOException {
            if (frames >= Wav.maxFrames) throw Wav.tooLong(frames + 1, rate);
            if (at < BLOCK) return;
            l = new float[BLOCK]; r = new float[BLOCK];
            ls.add(l); rs.add(r);
            at = 0;
        }

        /** One exact-length pair of arrays; each block is let go as soon as it is copied. */
        Audio audio() {
            int n = (int) frames;
            float[] left = join(ls, n);
            l = null;
            float[] right = join(rs, n);
            r = null;
            return new Audio(left, right, rate);
        }

        private static float[] join(List<float[]> blocks, int n) {
            float[] x = new float[n];
            int p = 0;
            for (int i = 0; i < blocks.size(); i++) {
                float[] b = blocks.get(i);
                int k = Math.min(BLOCK, n - p);
                System.arraycopy(b, 0, x, p, k);
                p += k;
                blocks.set(i, null);
            }
            return x;
        }
    }
}
