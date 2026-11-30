package com.dennis.masterroom.engine;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;

/**
 * FLAC export checks: every master WAV comes back from its FLAC sample for sample, with the right
 * MD5, CRCs and tags. Where ffmpeg or flac is installed, an independent decoder must agree too,
 * and our decoder must read FLACs made by ffmpeg (which uses LPC subframes ours never writes).
 *   java -cp build/host com.dennis.masterroom.engine.FlacChecks
 */
public final class FlacChecks {
    private static int failed, skipped;

    public static void main(String[] a) throws Exception {
        File dir = Files.createTempDirectory("flac").toFile();
        Release.Info info = new Release.Info();
        info.title = "Brand New Boots"; info.artist = "Dennis"; info.album = "Trial"; info.year = "2026"; info.track = "3"; info.isrc = "auxxx2600001";
        boolean ffmpeg = has("ffmpeg", "-version"), flacTool = has("flac", "--version");
        if (!ffmpeg) { System.out.println("  skip independent decode: ffmpeg not installed"); skipped++; }
        if (!flacTool) { System.out.println("  skip flac -t: flac not installed"); skipped++; }

        Object[][] cases = {
                {"song 24-bit stereo 48 kHz", AudioIntegrity.song(48000, 20, 1), 24},
                {"song 16-bit stereo 44.1 kHz", AudioIntegrity.song(44100, 20, 2), 16},
                {"song 24-bit stereo 96 kHz", AudioIntegrity.song(96000, 8, 3), 24},
                {"silence 24-bit", new Audio(48000 * 3, 48000), 24},
                {"full-scale noise 24-bit (escape codes)", noise(48000, 4, 0.999f), 24},
                {"full-scale noise 16-bit", noise(44100, 4, 0.999f), 16},
                {"shorter than one block", AudioIntegrity.song(48000, 1, 4).copy(), 24},
                {"odd length", trimmed(AudioIntegrity.song(44100, 3, 5), 44100 * 3 - 1234), 24},
                {"hard-panned, one side silent", oneSided(AudioIntegrity.song(48000, 5, 6)), 24},
        };
        long wavBytes = 0, flacBytes = 0;
        for (Object[] c : cases) {
            String name = (String) c[0];
            Audio audio = (Audio) c[1];
            int bits = (Integer) c[2];
            File wav = new File(dir, "m.wav"), flac = new File(dir, "m.flac");
            Wav.write(wav, audio, bits);
            long t0 = System.nanoTime();
            Flac.encode(wav, flac, info);
            double ms = (System.nanoTime() - t0) / 1e6;
            try {
                Flac.verify(flac, wav);
                check(name + ": decodes to the WAV exactly, MD5 and CRCs right (" + String.format(java.util.Locale.US, "%.0f%% of the WAV, %.0f ms", 100.0 * flac.length() / wav.length(), ms) + ")", true);
            } catch (Exception e) {
                System.out.println("       " + e);
                check(name + ": decodes to the WAV exactly", false);
            }
            if (name.startsWith("song")) { wavBytes += wav.length(); flacBytes += flac.length(); }
            Flac.Decoded d = Flac.decode(flac);
            check(name + ": tags carried", d.comments.contains("TITLE=Brand New Boots") && d.comments.contains("ISRC=AUXXX2600001") && d.comments.contains("TRACKNUMBER=3"));
            check(name + ": rate, bits and length kept (no resampling)", d.rate == audio.rate && d.bits == bits && d.frames == audio.frames());
            if (ffmpeg) {
                byte[] theirs = run("ffmpeg", "-v", "error", "-i", flac.getPath(), "-f", bits == 16 ? "s16le" : "s24le", "-");
                Wav.Header h = Wav.header(wav);
                byte[] mine = Arrays.copyOfRange(Files.readAllBytes(wav.toPath()), (int) h.dataStart, (int) (h.dataStart + h.frames * h.frameBytes()));
                check(name + ": ffmpeg decodes the FLAC to the same bytes as the WAV", Arrays.equals(theirs, mine));
            }
            if (flacTool) {
                Process p = new ProcessBuilder("flac", "-t", "-s", flac.getPath()).redirectErrorStream(true).start();
                String said = new String(readAll(p.getInputStream()));
                check(name + ": flac -t passes (MD5 checked)", p.waitFor() == 0);
                if (p.exitValue() != 0) System.out.println("       " + said.trim());
            }
            wav.delete(); flac.delete();
        }
        System.out.printf(java.util.Locale.US, "  songs: FLAC is %.0f%% of the WAV size%n", 100.0 * flacBytes / wavBytes);

        // Our decoder against a FLAC made by another encoder (LPC subframes, other block sizes).
        if (ffmpeg) {
            File wav = new File(dir, "r.wav"), ref = new File(dir, "r.flac");
            Wav.write(wav, AudioIntegrity.song(44100, 10, 7), 24);
            run("ffmpeg", "-v", "error", "-y", "-i", wav.getPath(), "-c:a", "flac", "-compression_level", "8", ref.getPath());
            try {
                Flac.verify(ref, wav);
                check("our decoder reads ffmpeg's FLAC (LPC) exactly", true);
            } catch (Exception e) {
                System.out.println("       " + e);
                check("our decoder reads ffmpeg's FLAC (LPC) exactly", false);
            }
            wav.delete(); ref.delete();
        }

        // Reading a FLAC as a source gives exactly what the WAV reader gives for the same samples.
        for (int bits : new int[]{16, 24}) {
            File wav = new File(dir, "s.wav"), flac = new File(dir, "s.flac");
            Wav.write(wav, AudioIntegrity.song(44100, 5, 11 + bits), bits);
            Flac.encode(wav, flac, info);
            Flac.Decoded d = new Flac.Decoded();
            Audio fromFlac;
            try (java.io.InputStream in = new java.io.BufferedInputStream(new java.io.FileInputStream(flac))) { fromFlac = Flac.read(in, Long.MAX_VALUE, d); }
            check(bits + "-bit FLAC source reads as exactly the WAV's samples", same(fromFlac, Wav.read(wav)) && d.bits == bits && d.rate == 44100);
            // An ID3 tag in front, and a STREAMINFO that does not know its length (both seen in the wild).
            byte[] b = Files.readAllBytes(flac.toPath());
            byte[] id3 = new byte[10 + 300];
            id3[0] = 'I'; id3[1] = 'D'; id3[2] = '3'; id3[3] = 4; id3[9] = (byte) 300 & 0x7F; id3[8] = (byte) (300 >> 7);
            byte[] tagged = new byte[id3.length + b.length];
            System.arraycopy(id3, 0, tagged, 0, id3.length);
            System.arraycopy(b, 0, tagged, id3.length, b.length);
            Audio t = Flac.read(new java.io.BufferedInputStream(new java.io.ByteArrayInputStream(tagged)), Long.MAX_VALUE, null);
            check(bits + "-bit FLAC with an ID3 tag in front reads exactly", same(t, fromFlac));
            byte[] unknown = b.clone();
            // STREAMINFO total samples: the low 36 bits starting at byte 8+13 (after rate/channels/bps).
            unknown[8 + 13] &= (byte) 0xF0; unknown[8 + 14] = 0; unknown[8 + 15] = 0; unknown[8 + 16] = 0; unknown[8 + 17] = 0;
            for (int i = 0; i < 16; i++) unknown[8 + 18 + i] = 0;
            Audio u = Flac.read(new java.io.BufferedInputStream(new java.io.ByteArrayInputStream(unknown)), Long.MAX_VALUE, null);
            check(bits + "-bit FLAC with an unknown length reads exactly", same(u, fromFlac));
            boolean refused;
            try { Flac.read(new java.io.BufferedInputStream(new java.io.FileInputStream(flac)), 1000, null); refused = false; } catch (java.io.IOException e) { refused = e.getMessage().contains("too long"); }
            check(bits + "-bit FLAC longer than the phone's limit is refused with the reason", refused);
            if (ffmpeg) {
                File theirs = new File(dir, "t.flac");
                run("ffmpeg", "-v", "error", "-y", "-i", wav.getPath(), "-c:a", "flac", "-compression_level", "12", theirs.getPath());
                Audio x = Flac.read(new java.io.BufferedInputStream(new java.io.FileInputStream(theirs)), Long.MAX_VALUE, null);
                check(bits + "-bit FLAC from ffmpeg (LPC) reads as the WAV's samples", same(x, Wav.read(wav)));
                theirs.delete();
            }
            wav.delete(); flac.delete();
        }

        // Damage is caught, not decoded into wrong audio.
        File wav = new File(dir, "d.wav"), flac = new File(dir, "d.flac");
        Wav.write(wav, AudioIntegrity.song(48000, 3, 8), 24);
        Flac.encode(wav, flac, info);
        byte[] b = Files.readAllBytes(flac.toPath());
        b[b.length / 2] ^= 0x10;
        Files.write(flac.toPath(), b);
        boolean caught;
        try { Flac.verify(flac, wav); caught = false; } catch (java.io.IOException e) { caught = true; }
        check("a flipped bit in the FLAC is caught", caught);
        Files.write(flac.toPath(), Arrays.copyOf(b, b.length / 3));
        try { Flac.verify(flac, wav); caught = false; } catch (java.io.IOException e) { caught = true; }
        check("a cut-short FLAC is caught", caught);
        // Only integer PCM masters are accepted (a float WAV would not be lossless as 24-bit FLAC).
        try { Flac.encode(new File(dir, "missing.wav"), flac, info); caught = false; } catch (java.io.IOException e) { caught = true; }
        check("a missing WAV is refused", caught);

        for (File f : dir.listFiles()) f.delete();
        dir.delete();
        System.out.println(failed == 0 ? "FLAC CHECKS PASSED" + (skipped > 0 ? " (" + skipped + " independent checks skipped: tool not installed)" : "") : "FLAC CHECKS FAILED: " + failed);
        if (failed > 0) System.exit(1);
    }

    private static boolean same(Audio a, Audio b) {
        if (a.frames() != b.frames() || a.rate != b.rate) return false;
        for (int i = 0; i < a.frames(); i++) if (Float.floatToRawIntBits(a.l[i]) != Float.floatToRawIntBits(b.l[i]) || Float.floatToRawIntBits(a.r[i]) != Float.floatToRawIntBits(b.r[i])) return false;
        return true;
    }

    private static Audio noise(int rate, int seconds, float level) {
        Random r = new Random(9);
        Audio a = new Audio(rate * seconds, rate);
        for (int i = 0; i < a.frames(); i++) { a.l[i] = level * (r.nextFloat() * 2 - 1); a.r[i] = level * (r.nextFloat() * 2 - 1); }
        return a;
    }

    private static Audio trimmed(Audio a, int n) { return new Audio(Arrays.copyOf(a.l, n), Arrays.copyOf(a.r, n), a.rate); }

    private static Audio oneSided(Audio a) { Arrays.fill(a.r, 0); return a; }

    private static boolean has(String... cmd) {
        try { Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start(); readAll(p.getInputStream()); return p.waitFor() == 0; } catch (Exception e) { return false; }
    }

    private static byte[] run(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).start();
        byte[] out = readAll(p.getInputStream());
        p.waitFor();
        return out;
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        byte[] t = new byte[1 << 16];
        int n;
        while ((n = in.read(t)) > 0) b.write(t, 0, n);
        return b.toByteArray();
    }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok) failed++;
    }
}
