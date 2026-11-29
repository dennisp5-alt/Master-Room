package com.dennis.masterroom.engine;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Turns decoder output (interleaved little-endian PCM in one of the encodings Android can hand back)
 * into the app's float samples. The conversions are the same ones the WAV reader uses, so a file
 * gives the same samples whichever way it is opened. Only mono and stereo are accepted: wider
 * layouts are refused by the caller rather than having channels dropped.
 */
public final class Pcm {
    private Pcm() {}

    /** Sample encodings, named for what they are rather than by Android's constants. */
    public static final int U8 = 1, S16 = 2, S24 = 3, S32 = 4, F32 = 5;

    public static int bytes(int kind) {
        switch (kind) {
            case U8: return 1;
            case S16: return 2;
            case S24: return 3;
            case S32: case F32: return 4;
            default: throw new IllegalArgumentException("PCM kind " + kind);
        }
    }

    /**
     * Converts as many whole frames as b holds (from its position to its limit) into l and r,
     * starting at index at, and advances b past them. A partial frame at the end is left in b.
     * @return frames converted
     */
    public static int convert(ByteBuffer b, int kind, int channels, float[] l, float[] r, int at, int room) {
        if (channels < 1 || channels > 2) throw new IllegalArgumentException(channels + " channels");
        b.order(ByteOrder.LITTLE_ENDIAN);
        int frameBytes = bytes(kind) * channels;
        int frames = Math.min(room, b.remaining() / frameBytes);
        for (int i = 0; i < frames; i++) {
            float a = read(b, kind);
            float z = channels > 1 ? read(b, kind) : a;
            l[at + i] = a; r[at + i] = z;
        }
        return frames;
    }

    private static float read(ByteBuffer b, int kind) {
        switch (kind) {
            case U8: return ((b.get() & 255) - 128) / 128f;
            case S16: return b.getShort() / 32768f;
            case S24: {
                int v = (b.get() & 255) | (b.get() & 255) << 8 | b.get() << 16;
                return v / 8388608f;
            }
            case S32: return (float) (b.getInt() / 2147483648.0);
            default: return b.getFloat();
        }
    }
}
