package com.dennis.masterroom.ui;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;

import com.dennis.masterroom.engine.Audio;
import com.dennis.masterroom.engine.Pcm;
import com.dennis.masterroom.engine.Streaming;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * The phone's own AAC encoder and decoder, as Apple Music and YouTube use that format. 44.1 kHz
 * stereo at 256 kbit/s on purpose: that is what those services deliver, so the check simulates them.
 *
 * Packets keep the encoder's own timestamps. The decoder's output format is read from the codec
 * (also when it never sends a format-change event) and its encoding is converted by what it is;
 * anything other than 16-bit or float PCM at 44.1 kHz, mono or stereo, is refused. Both codecs are
 * released on every path. The decoded audio includes the encoder's priming silence at the start;
 * the streaming check measures true peak and loudness, which silence does not move.
 */
final class AacCodec implements Streaming.Codec {
    private static final String MIME = MediaFormat.MIMETYPE_AUDIO_AAC;
    private static final int TIMEOUT_US = 10000, RATE = 44100;
    /** Empty waits in a row (10 ms each) after all input has gone in before a codec counts as stalled. */
    private static final int STALL_LIMIT = 1000;

    @Override public String name() { return "AAC 256"; }

    /** One encoded packet and the time the encoder gave it. */
    static final class Packet {
        final byte[] data; final long timeUs;
        Packet(byte[] data, long timeUs) { this.data = data; this.timeUs = timeUs; }
    }

    @Override public Audio roundTrip(Audio in) throws IOException {
        if (in.rate != RATE) throw new IOException("AAC check expects 44.1 kHz audio, got " + in.rate);
        byte[] pcm = new byte[in.frames() * 4];
        ByteBuffer b = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < in.frames(); i++) {
            b.putShort((short) Math.round(Math.max(-1, Math.min(1, in.l[i])) * 32767));
            b.putShort((short) Math.round(Math.max(-1, Math.min(1, in.r[i])) * 32767));
        }
        List<Packet> packets = new ArrayList<>();
        byte[] config = encode(pcm, packets);
        return decode(config, packets);
    }

    static byte[] encode(byte[] pcm, List<Packet> packets) throws IOException {
        MediaFormat f = MediaFormat.createAudioFormat(MIME, RATE, 2);
        f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        f.setInteger(MediaFormat.KEY_BIT_RATE, 256000);
        MediaCodec c = MediaCodec.createEncoderByType(MIME);
        byte[] config = null;
        try {
            c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            c.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int at = 0, idle = 0;
            boolean fed = false;
            while (true) {
                if (!fed) {
                    int i = c.dequeueInputBuffer(TIMEOUT_US);
                    if (i >= 0) {
                        ByteBuffer buffer = c.getInputBuffer(i);
                        buffer.clear();
                        // Whole stereo frames only, so each buffer's timestamp is exact.
                        int n = Math.min(buffer.remaining() / 4 * 4, pcm.length - at);
                        buffer.put(pcm, at, n);
                        long time = at / 4 * 1000000L / RATE;
                        at += n;
                        fed = at >= pcm.length;
                        c.queueInputBuffer(i, 0, n, time, fed ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                    }
                }
                int o = c.dequeueOutputBuffer(info, TIMEOUT_US);
                if (o >= 0) {
                    idle = 0;
                    ByteBuffer out = c.getOutputBuffer(o);
                    if (out != null && info.size > 0) {
                        byte[] data = new byte[info.size];
                        out.limit(info.offset + info.size);
                        out.position(info.offset);
                        out.get(data);
                        if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) config = data;
                        else packets.add(new Packet(data, info.presentationTimeUs));
                    }
                    c.releaseOutputBuffer(o, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // Some encoders give the setup data only here, as csd-0.
                    ByteBuffer csd = c.getOutputFormat().getByteBuffer("csd-0");
                    if (config == null && csd != null) { config = new byte[csd.remaining()]; csd.duplicate().get(config); }
                } else if (fed && ++idle > STALL_LIMIT) {
                    throw new IOException("The phone's AAC encoder stopped responding");
                }
            }
        } catch (IllegalStateException e) {
            throw new IOException("The phone's AAC encoder failed", e);
        } finally {
            try { c.stop(); } catch (RuntimeException ignored) { }
            c.release();
        }
        if (config == null) throw new IOException("AAC encoder gave no setup data");
        return config;
    }

    static Audio decode(byte[] config, List<Packet> packets) throws IOException {
        MediaFormat f = MediaFormat.createAudioFormat(MIME, RATE, 2);
        f.setByteBuffer("csd-0", ByteBuffer.wrap(config));
        f.setInteger(MediaFormat.KEY_PCM_ENCODING, Decoder.ENCODING_PCM_FLOAT);
        MediaCodec c = MediaCodec.createDecoderByType(MIME);
        Out out = new Out();
        try {
            c.configure(f, null, null, 0);
            c.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int next = 0, idle = 0;
            boolean fed = false, known = false;
            long lastTime = 0;
            while (true) {
                if (!fed) {
                    int i = c.dequeueInputBuffer(TIMEOUT_US);
                    if (i >= 0) {
                        ByteBuffer buffer = c.getInputBuffer(i);
                        buffer.clear();
                        if (next < packets.size()) {
                            Packet p = packets.get(next);
                            buffer.put(p.data);
                            lastTime = p.timeUs;
                            c.queueInputBuffer(i, 0, p.data.length, p.timeUs, 0);
                            next++;
                        } else {
                            c.queueInputBuffer(i, 0, 0, lastTime, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            fed = true;
                        }
                    }
                }
                int o = c.dequeueOutputBuffer(info, TIMEOUT_US);
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    out.format(c.getOutputFormat());
                    known = true;
                    idle = 0;
                } else if (o >= 0) {
                    idle = 0;
                    if (!known) { out.format(c.getOutputFormat(o)); known = true; }
                    ByteBuffer data = c.getOutputBuffer(o);
                    if (data != null && info.size > 0) {
                        data.limit(info.offset + info.size);
                        data.position(info.offset);
                        out.take(data);
                    }
                    c.releaseOutputBuffer(o, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                } else if (fed && ++idle > STALL_LIMIT) {
                    throw new IOException("The phone's AAC decoder stopped responding");
                }
            }
        } catch (IllegalStateException e) {
            throw new IOException("The phone's AAC decoder failed", e);
        } finally {
            try { c.stop(); } catch (RuntimeException ignored) { }
            c.release();
        }
        return out.audio();
    }

    /** Decoded PCM, checked against what this simulation needs. */
    private static final class Out {
        private final Decoder.Out blocks = new Decoder.Out(RATE);

        void format(MediaFormat f) throws IOException {
            int encoding = f.containsKey(MediaFormat.KEY_PCM_ENCODING) ? f.getInteger(MediaFormat.KEY_PCM_ENCODING) : Decoder.ENCODING_PCM_16BIT;
            if (encoding != Decoder.ENCODING_PCM_FLOAT && encoding != Decoder.ENCODING_PCM_16BIT)
                throw new IOException("The phone's AAC decoder gave PCM encoding " + encoding + ", which this check does not read");
            int rate = f.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? f.getInteger(MediaFormat.KEY_SAMPLE_RATE) : RATE;
            if (rate != RATE) throw new IOException("The phone's AAC decoder gave " + rate + " Hz instead of 44.1 kHz");
            blocks.format(f);
        }

        void take(ByteBuffer b) throws IOException { blocks.take(b); }

        Audio audio() throws IOException {
            if (blocks.frames == 0) throw new IOException("The phone's AAC decoder gave no audio");
            return blocks.audio();
        }
    }
}
