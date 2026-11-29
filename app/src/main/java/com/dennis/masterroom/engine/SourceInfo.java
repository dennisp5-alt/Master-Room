package com.dennis.masterroom.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What the source file really is: codec, sample rate, bit depth and channels as the file
 * declares them, plus the bit depth the samples actually use. Suno's ordinary WAV download and a
 * Suno Studio export can differ, so nothing is assumed: a 24-bit file holding 16-bit audio, or a
 * float file, is reported as it is. Mastering from a lossy file is allowed, with a warning.
 */
public final class SourceInfo {
    /** WAV, FLAC, MP3, AAC, Opus, Vorbis or what the phone reported. */
    public String codec = "";
    public int rate, channels;
    /** Bits per sample the file declares; 0 for lossy formats, which have none. */
    public int bits;
    public boolean floating, lossy;
    /** Bit rate of a lossy file, when known. */
    public int kbps;
    /** Bits the samples really use: 16, 24, or 32 for anything finer (float). 0 until measured. */
    public int usedBits;
    /** Set when the phone's decoder gave fewer bits than the file holds. */
    public int decodedBits;

    /** Fills usedBits from the decoded samples. */
    public void measure(Audio a) { usedBits = usedBits(a); }

    /** 16 if every sample sits on the 16-bit grid, 24 if on the 24-bit grid, else 32. */
    public static int usedBits(Audio a) {
        if (on(a, 32768f)) return 16;
        if (on(a, 8388608f)) return 24;
        return 32;
    }

    private static boolean on(Audio a, float scale) {
        for (int i = 0; i < a.frames(); i++) {
            float x = a.l[i] * scale, y = a.r[i] * scale;
            if (x != Math.rint(x) || y != Math.rint(y)) return false;
        }
        return true;
    }

    public static String mimeCodec(String mime) {
        if (mime == null) return "Unknown";
        switch (mime) {
            case "audio/mpeg": return "MP3";
            case "audio/mp4a-latm": return "AAC";
            case "audio/flac": return "FLAC";
            case "audio/opus": return "Opus";
            case "audio/vorbis": return "Vorbis";
            case "audio/raw": return "PCM";
            case "audio/alac": return "ALAC";
            case "audio/3gpp": case "audio/amr-wb": return "AMR";
            default: return mime.replace("audio/", "").toUpperCase(Locale.US);
        }
    }

    public static boolean lossless(String codec) {
        return codec.equals("WAV") || codec.equals("FLAC") || codec.equals("PCM") || codec.equals("ALAC");
    }

    /** One line for the song card: "WAV 24-bit stereo" or "MP3 320 kbps stereo, lossy". */
    public String words() {
        StringBuilder b = new StringBuilder(codec);
        if (!lossy && bits > 0) b.append(' ').append(bits).append(floating ? "-bit float" : "-bit");
        if (lossy && kbps > 0) b.append(' ').append(kbps).append(" kbps");
        b.append(channels == 1 ? " mono" : channels == 2 ? " stereo" : "");
        if (lossy) b.append(", lossy");
        return b.toString();
    }

    /** Plain warnings and facts worth saying about this source; empty when there is nothing to say. */
    public List<String> notes() {
        List<String> n = new ArrayList<>();
        if (lossy) n.add("Source is " + codec + (kbps > 0 ? " at " + kbps + " kbps" : "") + ", a lossy format. If you have a WAV or FLAC of this song "
                + "(Suno offers WAV downloads), master that instead: the encoder has already removed detail that mastering cannot bring back. Mastering from it still works.");
        if (decodedBits > 0 && bits > decodedBits) n.add("This phone's decoder gave " + decodedBits + "-bit audio from a " + bits + "-bit file. A WAV copy would keep every bit.");
        if (!lossy && bits > 16 && usedBits == 16) n.add("This " + bits + "-bit file holds 16-bit audio: the extra bits are empty.");
        if (!lossy && (bits == 16 || usedBits == 16)) n.add("Source is 16-bit. The 24-bit master keeps the mastering's own processing at full resolution, but it adds no detail the source did not have.");
        if (channels == 1) n.add("Source is mono: it is mastered as a centred stereo file.");
        return n;
    }

    /** For storage: codec|rate|channels|bits|float|lossy|kbps|used|decoded. */
    public String store() {
        return codec + "|" + rate + "|" + channels + "|" + bits + "|" + floating + "|" + lossy + "|" + kbps + "|" + usedBits + "|" + decodedBits;
    }

    public static SourceInfo parse(String s) {
        SourceInfo i = new SourceInfo();
        if (s == null || s.isEmpty()) return null;
        String[] p = s.split("\\|");
        if (p.length < 9) return null;
        try {
            i.codec = p[0]; i.rate = Integer.parseInt(p[1]); i.channels = Integer.parseInt(p[2]); i.bits = Integer.parseInt(p[3]);
            i.floating = Boolean.parseBoolean(p[4]); i.lossy = Boolean.parseBoolean(p[5]); i.kbps = Integer.parseInt(p[6]);
            i.usedBits = Integer.parseInt(p[7]); i.decodedBits = Integer.parseInt(p[8]);
        } catch (NumberFormatException e) {
            return null;
        }
        return i;
    }
}
