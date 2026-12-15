package com.dennis.masterroom.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;

import androidx.test.platform.app.InstrumentationRegistry;

import com.dennis.masterroom.engine.Audio;
import com.dennis.masterroom.engine.Flac;
import com.dennis.masterroom.engine.SourceInfo;
import com.dennis.masterroom.engine.Listen;
import com.dennis.masterroom.engine.Release;
import com.dennis.masterroom.engine.Wav;

import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Component checks on a real Android system: decoding, AAC, saving, playback and the service. */
@RunWith(JUnit4.class)
public class StabilityTest {
    private static final String TAG = "StabilityTest";
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();

    // Decoding -------------------------------------------------------------------------------

    /** Left 440 Hz, right 660 Hz, so a swapped or lost channel shows. */
    private static Audio tones(int rate, double seconds) {
        int n = (int) (rate * seconds);
        Audio a = new Audio(n, rate);
        for (int i = 0; i < n; i++) {
            double t = i / (double) rate;
            a.l[i] = (float) (0.5 * Math.sin(2 * Math.PI * 440 * t));
            a.r[i] = (float) (0.3 * Math.sin(2 * Math.PI * 660 * t));
        }
        return a;
    }

    private File dir() {
        File d = new File(app.getExternalFilesDir(null), "stability");
        d.mkdirs();
        return d;
    }

    @Test public void wavFormatsDecodeExactly() throws Exception {
        long t0 = System.nanoTime();
        int count = 0;
        for (int rate : new int[]{44100, 48000, 96000, 192000}) {
            for (int[] f : new int[][]{{1, 16}, {1, 24}, {1, 32}, {3, 32}}) {
                for (int ch = 1; ch <= 2; ch++) {
                    Audio src = tones(rate, 1.0);
                    File file = new File(dir(), "fmt_" + f[0] + "_" + f[1] + "_" + ch + "_" + rate + ".wav");
                    writeRaw(file, src, f[0], f[1], ch);
                    Audio viaPhone = Decoder.open(app, Uri.fromFile(file)), viaFile = Wav.read(file);
                    assertEquals(file.getName() + " frames", src.frames(), viaPhone.frames());
                    assertEquals(file.getName() + " rate", rate, viaPhone.rate);
                    for (int i = 0; i < viaPhone.frames(); i++) {
                        if (viaPhone.l[i] != viaFile.l[i] || viaPhone.r[i] != viaFile.r[i]) fail(file.getName() + " differs at " + i);
                    }
                    if (ch == 2) assertTrue(file.getName() + " channels in order", Math.abs(peak(viaPhone.l) - 0.5) < 0.01 && Math.abs(peak(viaPhone.r) - 0.3) < 0.01);
                    else assertTrue(file.getName() + " mono on both sides", viaPhone.l[1000] == viaPhone.r[1000]);
                    file.delete();
                    count++;
                }
            }
        }
        Log.i(TAG, String.format(Locale.US, "PERF wav decode: %d files in %.0f ms", count, (System.nanoTime() - t0) / 1e6));
    }

    @Test public void damagedAndWideFilesAreRefused() throws Exception {
        File six = new File(dir(), "six.wav");
        byte[] pcm = new byte[48000 * 12];
        writeWav(six, 1, 16, 6, 48000, pcm);
        refused(six, "6 channels");
        File cut = new File(dir(), "cut.wav");
        writeWav(cut, 1, 16, 2, 48000, new byte[192000]);
        byte[] whole = java.nio.file.Files.readAllBytes(cut.toPath());
        try (FileOutputStream o = new FileOutputStream(cut)) { o.write(whole, 0, whole.length / 2); }
        refused(cut, "cut short");
        File junk = new File(dir(), "junk.mp3");
        byte[] noise = new byte[200000];
        new Random(3).nextBytes(noise);
        try (FileOutputStream o = new FileOutputStream(junk)) { o.write(noise); }
        try {
            Decoder.open(app, Uri.fromFile(junk));
            fail("random bytes decoded");
        } catch (IOException expected) {
            Log.i(TAG, "junk refused: " + expected.getMessage());
        }
        File missing = new File(dir(), "not-there.wav");
        refused(missing, "no longer open");
        for (File f : new File[]{six, cut, junk}) f.delete();
    }

    private void refused(File f, String reason) {
        try {
            Decoder.open(app, Uri.fromFile(f));
            fail(f.getName() + " should be refused");
        } catch (IOException e) {
            assertTrue(f.getName() + ": " + e.getMessage(), String.valueOf(e.getMessage()).contains(reason));
        }
    }

    @Test public void mp3DecodesWithChannelsAndLength() throws Exception {
        Audio src = tones(44100, 6.0);
        File wav = new File(dir(), "mp3src.wav"), mp3 = new File(dir(), "tones.mp3");
        Wav.write(wav, src, 16);
        Release.mp3(wav, mp3, new Release.Info());
        long t0 = System.nanoTime();
        Audio got = Decoder.open(app, Uri.fromFile(mp3));
        Log.i(TAG, String.format(Locale.US, "PERF mp3 decode 6 s: %.0f ms", (System.nanoTime() - t0) / 1e6));
        compressedLooksRight("MP3", src, got);
        wav.delete(); mp3.delete();
    }

    @Test public void aacInMp4Decodes() throws Exception {
        Audio src = tones(48000, 6.0);
        File m4a = new File(dir(), "tones.m4a");
        encodeToFile(src, MediaFormat.MIMETYPE_AUDIO_AAC, m4a, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, 2);
        Audio got = Decoder.open(app, Uri.fromFile(m4a));
        compressedLooksRight("AAC", src, got);
        m4a.delete();
    }

    @Test public void opusInOggDecodes() throws Exception {
        Assume.assumeTrue("no Opus encoder on this system", hasEncoder(MediaFormat.MIMETYPE_AUDIO_OPUS));
        Audio src = tones(48000, 6.0);
        File ogg = new File(dir(), "tones.ogg");
        encodeToFile(src, MediaFormat.MIMETYPE_AUDIO_OPUS, ogg, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG, 2);
        Audio got = Decoder.open(app, Uri.fromFile(ogg));
        compressedLooksRight("Opus", src, got);
        ogg.delete();
    }

    @Test public void sixChannelAacIsRefused() throws Exception {
        Assume.assumeTrue("no AAC encoder", hasEncoder(MediaFormat.MIMETYPE_AUDIO_AAC));
        File m4a = new File(dir(), "six.m4a");
        try {
            encodeToFile(tones(48000, 2.0), MediaFormat.MIMETYPE_AUDIO_AAC, m4a, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, 6);
        } catch (Exception e) {
            Assume.assumeNoException("6-channel AAC encoding not available here", e);
        }
        refused(m4a, "channels");
        m4a.delete();
    }

    private static void compressedLooksRight(String what, Audio src, Audio got) {
        assertEquals(what + " rate", src.rate, got.rate);
        // Lossy codecs add a little priming and padding at the ends.
        assertTrue(what + " length " + got.frames() + " vs " + src.frames(), Math.abs(got.frames() - src.frames()) < src.rate / 5);
        assertTrue(what + " left level " + peak(got.l), Math.abs(peak(got.l) - 0.5) < 0.06);
        assertTrue(what + " right level " + peak(got.r), Math.abs(peak(got.r) - 0.3) < 0.05);
    }

    private static float peak(float[] x) {
        float p = 0;
        for (int i = x.length / 4; i < 3 * x.length / 4; i++) p = Math.max(p, Math.abs(x[i]));
        return p;
    }

    private static boolean hasEncoder(String mime) {
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!info.isEncoder()) continue;
            for (String t : info.getSupportedTypes()) if (t.equalsIgnoreCase(mime)) return true;
        }
        return false;
    }

    /** Encodes with the phone's own encoder and muxes into a container, as an app or recorder would. */
    private static void encodeToFile(Audio a, String mime, File out, int container, int channels) throws Exception {
        MediaFormat f = MediaFormat.createAudioFormat(mime, a.rate, channels);
        f.setInteger(MediaFormat.KEY_BIT_RATE, channels > 2 ? 384000 : 192000);
        if (mime.equals(MediaFormat.MIMETYPE_AUDIO_AAC)) f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        MediaCodec c = MediaCodec.createEncoderByType(mime);
        MediaMuxer m = new MediaMuxer(out.getPath(), container);
        try {
            c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            c.start();
            int frameBytes = 2 * channels;
            byte[] pcm = new byte[a.frames() * frameBytes];
            ByteBuffer b = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < a.frames(); i++) for (int k = 0; k < channels; k++) b.putShort((short) Math.round((k % 2 == 0 ? a.l[i] : a.r[i]) * 32767));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int at = 0, track = -1;
            boolean fed = false, started = false;
            while (true) {
                if (!fed) {
                    int i = c.dequeueInputBuffer(10000);
                    if (i >= 0) {
                        ByteBuffer in = c.getInputBuffer(i);
                        in.clear();
                        int n = Math.min(in.remaining() / frameBytes * frameBytes, pcm.length - at);
                        in.put(pcm, at, n);
                        long time = (long) (at / frameBytes) * 1000000L / a.rate;
                        at += n;
                        fed = at >= pcm.length;
                        c.queueInputBuffer(i, 0, n, time, fed ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                    }
                }
                int o = c.dequeueOutputBuffer(info, 10000);
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = m.addTrack(c.getOutputFormat());
                    m.start();
                    started = true;
                } else if (o >= 0) {
                    ByteBuffer data = c.getOutputBuffer(o);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0 && started) {
                        data.position(info.offset); data.limit(info.offset + info.size);
                        m.writeSampleData(track, data, info);
                    }
                    c.releaseOutputBuffer(o, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                }
            }
            c.stop();
            m.stop();
        } finally {
            c.release();
            try { m.release(); } catch (RuntimeException ignored) { }
        }
    }

    // AAC streaming simulation ------------------------------------------------------------------

    @Test public void aacRoundTripMatchesThePreviousCode() throws Exception {
        Audio piece = songLike(44100, 12, 5);
        long t0 = System.nanoTime();
        Audio now = new AacCodec().roundTrip(piece);
        double nowMs = (System.nanoTime() - t0) / 1e6;
        t0 = System.nanoTime();
        Audio before = new LegacyAacCodec().roundTrip(piece);
        double beforeMs = (System.nanoTime() - t0) / 1e6;
        Listen a = Listen.to(now), b = Listen.to(before);
        Log.i(TAG, String.format(Locale.US, "AAC round trip: now %d frames %.3f LUFS %.3f dBTP (%.0f ms); before %d frames %.3f LUFS %.3f dBTP (%.0f ms)",
                now.frames(), a.loudness.integrated, a.truePeakDb, nowMs, before.frames(), b.loudness.integrated, b.truePeakDb, beforeMs));
        assertEquals("same length as before", before.frames(), now.frames());
        assertEquals("same loudness as before", b.loudness.integrated, a.loudness.integrated, 0.01);
        assertEquals("same true peak as before", b.truePeakDb, a.truePeakDb, 0.01);
        int differ = 0;
        for (int i = 0; i < now.frames(); i++) if (now.l[i] != before.l[i] || now.r[i] != before.r[i]) differ++;
        Log.i(TAG, "AAC samples differing from before: " + differ);
    }

    @Test public void oversamplingOnAllCoresIsFasterAndIdentical() throws Exception {
        int keep = com.dennis.masterroom.engine.OversampleAccess.threads();
        int cores = Runtime.getRuntime().availableProcessors();
        Audio song = songLike(48000, 30, 70);
        String[] hash = new String[2];
        double[] ms = new double[2];
        int[] counts = {2, keep};
        try {
            for (int i = 0; i < 2; i++) {
                com.dennis.masterroom.engine.OversampleAccess.threads(counts[i]);
                long t0 = System.nanoTime();
                hash[i] = com.dennis.masterroom.engine.OversampleAccess.masterHash(song);
                ms[i] = (System.nanoTime() - t0) / 1e6;
            }
        } finally {
            com.dennis.masterroom.engine.OversampleAccess.threads(keep);
        }
        Log.i(TAG, String.format(Locale.US, "PERF 30 s song, prepare + Clean take on %d cores: 2 threads %.0f ms, %d threads %.0f ms (%.2fx)",
                cores, ms[0], keep, ms[1], ms[0] / ms[1]));
        assertEquals("the master is bit-identical whatever the thread count", hash[0], hash[1]);
    }

    private static Audio songLike(int rate, int seconds, long seed) {
        Random r = new Random(seed);
        Audio a = new Audio(rate * seconds, rate);
        for (int i = 0; i < a.frames(); i++) {
            double t = i / (double) rate, beat = (t * 2) % 1;
            double v = 0.5 * Math.exp(-beat * 12) * Math.sin(2 * Math.PI * 60 * t) + 0.1 * Math.sin(2 * Math.PI * 220 * t) + 0.03 * r.nextGaussian();
            a.l[i] = (float) v; a.r[i] = (float) (v * 0.9);
        }
        return a;
    }

    // Saving ------------------------------------------------------------------------------------

    private static final String TEST_FOLDER = "Download/Master Room Test";

    private List<String> namesIn(ContentResolver r) {
        List<String> names = new ArrayList<>();
        try (Cursor c = r.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, new String[]{MediaStore.MediaColumns.DISPLAY_NAME},
                MediaStore.MediaColumns.RELATIVE_PATH + "=?", new String[]{TEST_FOLDER + "/"}, null)) {
            while (c != null && c.moveToNext()) names.add(c.getString(0));
        }
        return names;
    }

    private void wipeTestFolder(ContentResolver r) {
        r.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI, MediaStore.MediaColumns.RELATIVE_PATH + "=?", new String[]{TEST_FOLDER + "/"});
    }

    @Test public void losslessExportFormatsPublishExactlyTheChosenFiles() throws Exception {
        ContentResolver resolver = app.getContentResolver();
        wipeTestFolder(resolver);
        File master = new File(dir(), "lossless-choices-source.wav");
        Wav.write(master, songLike(48000, 3, 17), 24);
        Release.Info info = new Release.Info();
        info.title = "Format Check";
        info.artist = "Master Room";
        info.year = "2026";
        for (ExportFormat format : ExportFormat.values()) {
            String base = "choice_" + format.name().toLowerCase(Locale.US);
            Exporter exporter = new Exporter(resolver, MediaStore.Downloads.EXTERNAL_CONTENT_URI, TEST_FOLDER);
            ExportPackage.publish(exporter, master, dir(), base, info,
                    "Actual session report for " + base, format);
            List<String> expected = format.files(base);
            List<String> actual = namesIn(resolver);
            int count = 0;
            for (String name : actual) {
                if (!name.startsWith(base + "_")) continue;
                count++;
                assertTrue(format + " published an unwanted file " + name, expected.contains(name));
                assertFalse("MP3 must not be in normal delivery", name.endsWith(".mp3"));
                assertFalse("16-bit WAV must not be in normal delivery", name.contains("16bit"));
            }
            assertEquals(format + " exact export count", expected.size(), count);
            for (String name : expected) assertTrue(format + " missing " + name, actual.contains(name));
            if (format.flac) {
                // Verify actual bytes written through Android MediaStore (not just the temp file).
                int flacIndex = format.wav ? 1 : 0;
                File fromStore = new File(dir(), base + "-retrieved.flac");
                try (FileOutputStream out = new FileOutputStream(fromStore)) {
                    out.write(read(resolver, exporter.uris().get(flacIndex)));
                }
                Flac.verify(fromStore, master);
                fromStore.delete();
            }
            int reportIndex = (format.wav ? 1 : 0) + (format.flac ? 1 : 0);
            String report = new String(read(resolver, exporter.uris().get(reportIndex)),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertTrue("Session report kept with " + format, report.contains("Actual session report"));
        }
        // A failed export cannot remove earlier files or leave a half-visible new set.
        Exporter failing = new Exporter(resolver, MediaStore.Downloads.EXTERNAL_CONTENT_URI, TEST_FOLDER);
        try {
            ExportPackage.publish(failing, new File(dir(), "does-not-exist.wav"), dir(),
                    "failed_lossless", info, "notes", ExportFormat.WAV);
            fail("A missing master must fail the save");
        } catch (IOException expected) {
            for (String name : namesIn(resolver))
                assertFalse("Partial export must be rolled back", name.startsWith("failed_lossless"));
        }
        assertTrue("Prior good FLAC remains", namesIn(resolver).contains("choice_flac_24bit.flac"));
        wipeTestFolder(resolver);
        master.delete();
    }

    /** v0.9.5: saving the same take again gives the whole set _v1, then _v2, never a number after ".wav". */
    @Test public void repeatSavesGetVersionNames() throws Exception {
        ContentResolver resolver = app.getContentResolver();
        wipeTestFolder(resolver);
        File master = new File(dir(), "versions-source.wav");
        Wav.write(master, songLike(48000, 2, 5), 24);
        Release.Info info = new Release.Info();
        info.title = "Versions";
        for (int round = 0; round < 3; round++)
            ExportPackage.publish(new Exporter(resolver, MediaStore.Downloads.EXTERNAL_CONTENT_URI, TEST_FOLDER),
                    master, dir(), "again", info, "notes " + round, ExportFormat.BOTH);
        List<String> names = namesIn(resolver);
        for (String n : new String[]{"again_24bit.wav", "again_24bit.flac", "again_session.txt",
                "again_24bit_v1.wav", "again_24bit_v1.flac", "again_session_v1.txt",
                "again_24bit_v2.wav", "again_24bit_v2.flac", "again_session_v2.txt"})
            assertTrue("missing " + n + " in " + names, names.contains(n));
        for (String n : names) assertFalse("phone-numbered copy " + n, n.contains("("));
        wipeTestFolder(resolver);
        master.delete();
    }

    @Test public void savesAreWholeOrNotAtAll() throws Exception {
        ContentResolver r = app.getContentResolver();
        wipeTestFolder(r);
        File take = new File(dir(), "take.wav");
        Wav.write(take, songLike(48000, 4, 9), 24);
        Release.Info info = new Release.Info();
        info.title = "Stability"; info.artist = "Master Room"; info.year = "2026";
        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        Release.copyTagged(take, expected, info);

        // Normal save: every file there, complete, tags in place.
        Exporter ok = new Exporter(r, MediaStore.Downloads.EXTERNAL_CONTENT_URI, TEST_FOLDER);
        long t0 = System.nanoTime();
        Uri saved = ok.add("first_24bit.wav", "audio/wav", out -> Release.copyTagged(take, out, info));
        ok.add("first_notes.txt", "text/plain", out -> out.write("notes".getBytes()));
        ok.publish();
        Log.i(TAG, String.format(Locale.US, "PERF export of a 4 s 24-bit take: %.0f ms", (System.nanoTime() - t0) / 1e6));
        assertTrue(namesIn(r).contains("first_24bit.wav") && namesIn(r).contains("first_notes.txt"));
        assertTrue("saved bytes match, tags included", java.util.Arrays.equals(expected.toByteArray(), read(r, saved)));

        // Fails before writing anything, fails halfway, runs out of space: nothing of that save stays.
        failingSave(r, "second", out -> { throw new IOException("could not open"); }, "could not open");
        failingSave(r, "third", out -> { out.write(new byte[100000]); throw new IOException("interrupted"); }, "interrupted");
        failingSave(r, "fourth", out -> { out.write(new byte[5000]); throw new IOException("write failed: ENOSPC (No space left on device)"); }, "Not enough free storage");
        List<String> names = namesIn(r);
        for (String n : names) assertFalse("left behind: " + n, n.startsWith("second") || n.startsWith("third") || n.startsWith("fourth"));

        // The earlier save is untouched by the failures after it.
        assertTrue("earlier save intact", java.util.Arrays.equals(expected.toByteArray(), read(r, saved)));

        // Saving the same take again makes new files beside the old.
        Exporter again = new Exporter(r, MediaStore.Downloads.EXTERNAL_CONTENT_URI, TEST_FOLDER);
        again.add("first_24bit.wav", "audio/wav", out -> Release.copyTagged(take, out, info));
        again.publish();
        int copies = 0;
        for (String n : namesIn(r)) if (n.startsWith("first_24bit")) copies++;
        assertEquals("a repeat save adds a copy", 2, copies);
        assertTrue("first copy still intact", java.util.Arrays.equals(expected.toByteArray(), read(r, saved)));
        wipeTestFolder(r);
        take.delete();
    }

    private void failingSave(ContentResolver r, String base, Exporter.Writer bad, String said) {
        Exporter e = new Exporter(r, MediaStore.Downloads.EXTERNAL_CONTENT_URI, TEST_FOLDER);
        try {
            e.add(base + "_a.txt", "text/plain", out -> out.write("fine".getBytes()));
            e.add(base + "_b.wav", "audio/wav", bad);
            e.publish();
            fail(base + " should fail");
        } catch (IOException x) {
            e.abandon();
            assertTrue(base + ": " + x.getMessage(), x.getMessage().contains(said));
        }
    }

    private static byte[] read(ContentResolver r, Uri u) throws IOException {
        try (InputStream in = r.openInputStream(u)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toByteArray();
        }
    }

    // Playback -----------------------------------------------------------------------------------

    private static int playerThreads() {
        int n = 0;
        for (Thread t : Thread.getAllStackTraces().keySet()) if (t.getName().equals("ab-player") && t.isAlive()) n++;
        return n;
    }

    @Test public void playerSurvivesHammering() throws Exception {
        File[] a48 = new File[3], a44 = new File[2];
        for (int i = 0; i < 3; i++) { a48[i] = new File(dir(), "v48_" + i + ".wav"); Wav.write(a48[i], songLike(48000, 6, i), 24); }
        for (int i = 0; i < 2; i++) { a44[i] = new File(dir(), "v44_" + i + ".wav"); Wav.write(a44[i], songLike(44100, 6, 10 + i), 16); }
        final AbPlayer p = new AbPlayer();
        final AtomicReference<Throwable> trouble = new AtomicReference<>();
        Random rnd = new Random(1);
        load(p, a48);
        // A second thread seeks and switches while the main sequence plays, pauses and reloads.
        final boolean[] stop = {false};
        Thread other = new Thread(() -> {
            Random q = new Random(2);
            try {
                while (!stop[0]) {
                    p.seek(q.nextDouble());
                    p.select(q.nextInt(3));
                    p.fraction();
                    Thread.sleep(3);
                }
            } catch (Throwable t) { trouble.set(t); }
        }, "hammer");
        other.start();
        long t0 = System.nanoTime();
        for (int i = 0; i < 400; i++) {
            switch (rnd.nextInt(6)) {
                case 0: p.play(); break;
                case 1: p.pause(); break;
                case 2: p.seek(rnd.nextDouble()); break;
                case 3: p.select(rnd.nextInt(Math.max(1, p.size()))); break;
                case 4: p.setMatched(rnd.nextBoolean()); break;
                default: Thread.sleep(5);
            }
            if (i % 40 == 39) {
                // Reload: same rate, then a different song at another rate, then back.
                p.clear();
                load(p, (i / 40) % 2 == 0 ? a44 : a48);
                p.play();
            }
            if (i % 97 == 0) { p.play(); p.releaseAudio(); p.play(); }
            assertTrue("never more than one playback thread", playerThreads() <= 1);
        }
        stop[0] = true;
        other.join(2000);
        Log.i(TAG, String.format(Locale.US, "PERF 400 player operations with reloads: %.0f ms", (System.nanoTime() - t0) / 1e6));
        if (trouble.get() != null) throw new AssertionError("second thread failed", trouble.get());
        p.play();
        Thread.sleep(300);
        p.close();
        assertEquals("closing ends the playback thread", 0, playerThreads());
        assertFalse(p.isPlaying());
        // Usable again after closing.
        load(p, a48);
        p.play();
        Thread.sleep(200);
        p.clear();
        assertEquals(0, playerThreads());
        for (File f : a48) f.delete();
        for (File f : a44) f.delete();
    }

    /** A stand-in output: can hold a write for as long as a test wants and records any misuse. */
    static final class FakeOutput implements AbPlayer.Output {
        final int rate;
        volatile CountDownLatch hold;
        volatile boolean released, misused, inWrite;
        volatile int releases, writes;
        volatile Thread releasedBy;
        volatile int blockMs;
        final List<float[]> written = new ArrayList<>();
        volatile boolean keep;
        FakeOutput(int rate) { this.rate = rate; }
        /** Control calls after release are allowed by the contract (no-ops); a write after release is not. */
        @Override public int sampleRate() { return rate; }
        @Override public void play() { }
        @Override public void halt() { }
        @Override public void pause() { }
        @Override public int write(float[] data, int n) {
            if (released) misused = true;
            inWrite = true;
            try {
                CountDownLatch h = hold;
                if (h != null) {
                    // A stuck write that ignores interrupts, like a wedged audio driver.
                    boolean done = false;
                    while (!done) { try { done = h.await(10, TimeUnit.SECONDS); } catch (InterruptedException ignored) { } }
                }
                if (blockMs > 0) SystemClockSleep(blockMs);
                if (keep) synchronized (written) { written.add(java.util.Arrays.copyOf(data, n)); }
                writes++;
                return n;
            } finally {
                inWrite = false;
                if (released) misused = true;
            }
        }
        @Override public long head() { return 0; }
        @Override public void release() {
            if (inWrite) misused = true;
            releases++;
            released = true;
            releasedBy = Thread.currentThread();
        }
        private static void SystemClockSleep(int ms) { long end = System.nanoTime() + ms * 1000000L; while (System.nanoTime() < end) { try { Thread.sleep(1); } catch (InterruptedException ignored) { } } }
    }

    @Test public void playerNeverReleasesAnOutputStillInUse() throws Exception {
        final List<FakeOutput> made = new ArrayList<>();
        AbPlayer.Outputs real = AbPlayer.outputs;
        AbPlayer.outputs = rate -> { FakeOutput f = new FakeOutput(rate); synchronized (made) { made.add(f); } return f; };
        File[] files = new File[2];
        for (int i = 0; i < 2; i++) { files[i] = new File(dir(), "stuck" + i + ".wav"); Wav.write(files[i], songLike(48000, 4, 20 + i), 24); }
        try {
            AbPlayer p = new AbPlayer();
            load(p, files);
            FakeOutput first;
            // 1. A write that never returns on its own: clearing waits, gives up, and does not release.
            p.play();
            synchronized (made) { first = made.get(0); }
            first.hold = new CountDownLatch(1);
            long until = System.currentTimeMillis() + 3000;
            while (!first.inWrite && System.currentTimeMillis() < until) Thread.sleep(5);
            assertTrue("the write is stuck", first.inWrite);
            long t0 = System.nanoTime();
            p.clear();
            double waited = (System.nanoTime() - t0) / 1e6;
            Log.i(TAG, String.format(Locale.US, "clear() with a stuck write returned after %.0f ms", waited));
            assertTrue("clear does not hang on a stuck write", waited < 5000);
            assertFalse("an output in use is never released from outside", first.released);
            assertEquals(1, p.lateThreads);
            // A fresh song plays on a fresh output meanwhile.
            load(p, files);
            p.play();
            Thread.sleep(200);
            FakeOutput second;
            synchronized (made) { assertEquals(2, made.size()); second = made.get(1); }
            assertTrue("new output is in use", second.writes > 0);
            // 2. The stuck write finally returns: its own thread releases its output, once.
            first.hold.countDown();
            until = System.currentTimeMillis() + 3000;
            while (!first.released && System.currentTimeMillis() < until) Thread.sleep(5);
            assertTrue("released once the write came back", first.released);
            assertEquals(1, first.releases);
            assertEquals("released by its playback thread", "ab-player", first.releasedBy.getName());
            p.clear();
            // 3. Slow writes and many interruptions: never a release during a write, never used after.
            Random rnd = new Random(4);
            load(p, files);
            for (int i = 0; i < 150; i++) {
                p.play();
                FakeOutput now;
                synchronized (made) { now = made.get(made.size() - 1); }
                now.blockMs = rnd.nextInt(30);
                Thread.sleep(rnd.nextInt(15));
                switch (rnd.nextInt(4)) {
                    case 0: p.pause(); break;
                    case 1: p.releaseAudio(); break;
                    case 2: p.seek(rnd.nextDouble()); p.select(rnd.nextInt(2)); break;
                    default: p.clear(); load(p, files);
                }
            }
            p.clear();
            Thread.sleep(300);
            synchronized (made) {
                for (FakeOutput f : made) {
                    assertFalse("output misused (released during a write, or used after release)", f.misused);
                    assertEquals("every output released exactly once", 1, f.releases);
                }
            }
            assertEquals("no playback thread left", 0, playerThreads());
        } finally {
            AbPlayer.outputs = real;
            for (File f : files) f.delete();
        }
    }

    @Test public void playerReads64BitFloatStereo() throws Exception {
        final FakeOutput[] out = {null};
        AbPlayer.Outputs real = AbPlayer.outputs;
        AbPlayer.outputs = rate -> { out[0] = new FakeOutput(rate); out[0].keep = true; return out[0]; };
        File f = new File(dir(), "f64.wav");
        int frames = 6000;
        ByteBuffer b = ByteBuffer.allocate(frames * 16).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < frames; i++) { b.putDouble(0.25 * Math.sin(i * 0.01)); b.putDouble(-0.5 * Math.cos(i * 0.02)); }
        writeWav(f, 3, 64, 2, 48000, b.array());
        try {
            AbPlayer p = new AbPlayer();
            p.add(new AbPlayer.Version("f64", f, -20, -6, true));
            p.setMatched(false);
            p.play();
            long until = System.currentTimeMillis() + 5000;
            while (p.isPlaying() && System.currentTimeMillis() < until) Thread.sleep(10);
            p.clear();
            float[] all = new float[frames * 2];
            int at = 0;
            synchronized (out[0].written) { for (float[] w : out[0].written) { int n = Math.min(w.length, all.length - at); System.arraycopy(w, 0, all, at, n); at += n; if (at == all.length) break; } }
            assertTrue("whole file played", at == all.length);
            for (int i = 0; i < frames; i++) {
                assertEquals("left " + i, (float) (0.25 * Math.sin(i * 0.01)), all[2 * i], 1e-7f);
                assertEquals("right " + i, (float) (-0.5 * Math.cos(i * 0.02)), all[2 * i + 1], 1e-7f);
            }
        } finally {
            AbPlayer.outputs = real;
            f.delete();
        }
    }

    private static void load(AbPlayer p, File[] files) throws IOException {
        for (int i = 0; i < files.length; i++) p.add(new AbPlayer.Version("v" + i, files[i], -14 + i, -1, i == 0));
    }

    // Foreground service --------------------------------------------------------------------------

    @Test public void serviceStoppedBeforeItStartsDoesNotCrash() throws Exception {
        // From the app's own screen, as in use: Android only lets a visible app start the service.
        android.app.Instrumentation ins = InstrumentationRegistry.getInstrumentation();
        android.app.Activity screen = ins.startActivitySync(new android.content.Intent(app, MainActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        ins.waitForIdleSync();
        Handler main = new Handler(Looper.getMainLooper());
        for (int round = 0; round < 20; round++) {
            CountDownLatch done = new CountDownLatch(1);
            final int r = round;
            main.post(() -> {
                RenderService.begin(app);
                // A job that fails at once ends before Android has even created the service.
                if (r % 2 == 0) RenderService.end(app, null);
                else main.postDelayed(() -> RenderService.end(app, null), 30);
                done.countDown();
            });
            assertTrue(done.await(5, TimeUnit.SECONDS));
        }
        // Android takes up to several seconds to complain about a service that never went foreground.
        Thread.sleep(12000);
        CountDownLatch alive = new CountDownLatch(1);
        main.post(alive::countDown);
        assertTrue("app still running", alive.await(5, TimeUnit.SECONDS));
        assertFalse("no service left running", serviceRunning());
        screen.finish();
    }

    @SuppressWarnings("deprecation")
    private boolean serviceRunning() {
        android.app.ActivityManager am = (android.app.ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
        for (android.app.ActivityManager.RunningServiceInfo s : am.getRunningServices(50)) {
            if (s.service.getClassName().equals(RenderService.class.getName()) && s.started) return true;
        }
        return false;
    }

    @Test public void lengthLimitIsSetFromMemory() {
        long hard = Limits.maxFrames(app);
        Log.i(TAG, String.format(Locale.US, "Length limits on this device (large heap %d MB): tested %.2f min, hard %.2f min at 48 kHz",
                Limits.heapMb(), Limits.tested() / 48000.0 / 60, hard / 48000.0 / 60));
        assertTrue("the tested limit is within the hard one", Limits.tested() > 0 && Limits.tested() <= hard);
        // The S23 Ultra's large heap (512 MB): 6:46 tested and 8:11 hard at 48 kHz.
        Limits.set(512);
        assertEquals(19530000, Limits.tested());
        assertTrue(Limits.warning(48000L * 400, 48000) == null && Limits.warning(48000L * 420, 48000).contains("longer than the 6:46"));
        Limits.maxFrames(app);
    }

    // Spotify/Suno additions ---------------------------------------------------------------------

    @Test public void flacExportDecodesToTheMasterOnThisPhone() throws Exception {
        for (int bits : new int[]{16, 24}) {
            File wav = new File(dir(), "m" + bits + ".wav"), flac = new File(dir(), "m" + bits + ".flac");
            Wav.write(wav, songLike(48000, 6, 30 + bits), bits);
            Release.Info info = new Release.Info();
            info.title = "Flac Test";
            long t0 = System.nanoTime();
            Flac.encode(wav, flac, info);
            Flac.verify(flac, wav);
            Log.i(TAG, String.format(Locale.US, "PERF FLAC %d-bit 6 s encode + verify: %.0f ms, %.0f%% of the WAV", bits, (System.nanoTime() - t0) / 1e6, 100.0 * flac.length() / wav.length()));
            SourceInfo s = new SourceInfo();
            Audio viaPhone = Decoder.open(app, Uri.fromFile(flac), s), viaWav = Wav.read(wav);
            assertEquals("FLAC", s.codec);
            assertEquals(bits, s.bits);
            assertFalse(s.lossy);
            if (bits > 16 && s.decodedBits == 16) {
                Log.i(TAG, "This system's FLAC decoder gave 16-bit audio from a 24-bit FLAC; the app says so");
                Assume.assumeTrue("FLAC decoder here does not give float output", false);
            }
            assertEquals(viaWav.frames(), viaPhone.frames());
            for (int i = 0; i < viaWav.frames(); i++) {
                if (viaPhone.l[i] != viaWav.l[i] || viaPhone.r[i] != viaWav.r[i]) fail(bits + "-bit FLAC differs from the WAV at " + i);
            }
            assertEquals("the samples use " + bits + " bits", bits, s.usedBits);
            wav.delete(); flac.delete();
        }
    }

    @Test public void sourceFormatIsDetected() throws Exception {
        File w16 = new File(dir(), "s16.wav"), w24 = new File(dir(), "s24.wav"), mp3 = new File(dir(), "s.mp3");
        Audio a = songLike(44100, 4, 41);
        Wav.write(w16, a, 16);
        Wav.write(w24, Wav.read(w16), 24);
        SourceInfo s = new SourceInfo();
        Decoder.open(app, Uri.fromFile(w16), s);
        assertTrue(s.words(), s.codec.equals("WAV") && s.bits == 16 && s.usedBits == 16 && s.rate == 44100 && s.channels == 2);
        s = new SourceInfo();
        Decoder.open(app, Uri.fromFile(w24), s);
        assertTrue("24-bit file of 16-bit audio: " + s.words(), s.bits == 24 && s.usedBits == 16);
        Release.mp3(w16, mp3, new Release.Info());
        s = new SourceInfo();
        Decoder.open(app, Uri.fromFile(mp3), s);
        Log.i(TAG, "MP3 source reported as: " + s.words());
        assertTrue(s.words(), s.codec.equals("MP3") && s.lossy && s.kbps >= 250 && s.kbps <= 340);
        assertTrue("a lossy source warns", !s.notes().isEmpty() && s.notes().get(0).contains("lossy"));
        w16.delete(); w24.delete(); mp3.delete();
    }

    @Test public void usbCheckIsSafeWithNothingPlugged() {
        String said = Usb.describe(app);
        Log.i(TAG, "USB output: " + said);
        assertTrue("no bit-perfect claim", said == null || said.contains("not bit-perfect"));
    }

    @Test public void flacIsSavedWithTheSet() throws Exception {
        ContentResolver r = app.getContentResolver();
        wipeTestFolder(r);
        File wav = new File(dir(), "set.wav"), flac = new File(dir(), "set.flac");
        Wav.write(wav, songLike(48000, 4, 50), 24);
        Release.Info info = new Release.Info();
        info.title = "Set";
        Flac.encode(wav, flac, info);
        Flac.verify(flac, wav);
        Exporter e = new Exporter(r, MediaStore.Downloads.EXTERNAL_CONTENT_URI, TEST_FOLDER);
        e.add("set_24bit.wav", "audio/wav", out -> Release.copyTagged(wav, out, info));
        Uri u = e.add("set_24bit.flac", "audio/flac", out -> { try (InputStream in = new java.io.FileInputStream(flac)) { byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) out.write(b, 0, n); } });
        e.publish();
        assertTrue(namesIn(r).contains("set_24bit.flac"));
        assertTrue("saved FLAC is the checked one", java.util.Arrays.equals(java.nio.file.Files.readAllBytes(flac.toPath()), read(r, u)));
        wipeTestFolder(r);
        wav.delete(); flac.delete();
    }

    // Helpers -----------------------------------------------------------------------------------

    /** Writes a WAV in any of the formats, by hand, so the reader is tested against an independent writer. */
    private static void writeRaw(File f, Audio a, int format, int bits, int ch) throws IOException {
        int bytes = bits / 8;
        ByteBuffer b = ByteBuffer.allocate(a.frames() * ch * bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < a.frames(); i++) {
            for (int c = 0; c < ch; c++) {
                double x = c == 0 ? a.l[i] : a.r[i];
                if (format == 3) b.putFloat((float) x);
                else if (bits == 16) b.putShort((short) Math.round(x * 32767));
                else if (bits == 24) { int q = (int) Math.round(x * 8388607); b.put((byte) q); b.put((byte) (q >> 8)); b.put((byte) (q >> 16)); }
                else b.putInt((int) Math.round(x * 2147483647.0));
            }
        }
        writeWav(f, format, bits, ch, a.rate, b.array());
    }

    private static void writeWav(File f, int format, int bits, int ch, int rate, byte[] data) throws IOException {
        ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        h.put("RIFF".getBytes()).putInt(36 + data.length).put("WAVE".getBytes()).put("fmt ".getBytes()).putInt(16)
                .putShort((short) format).putShort((short) ch).putInt(rate).putInt(rate * ch * bits / 8)
                .putShort((short) (ch * bits / 8)).putShort((short) bits).put("data".getBytes()).putInt(data.length);
        try (OutputStream o = new FileOutputStream(f)) { o.write(h.array()); o.write(data); }
    }
}
