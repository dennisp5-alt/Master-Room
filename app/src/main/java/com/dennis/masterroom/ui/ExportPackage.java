package com.dennis.masterroom.ui;

import com.dennis.masterroom.engine.Flac;
import com.dennis.masterroom.engine.Release;

import android.net.Uri;
import com.dennis.masterroom.engine.ReleaseReport;
import java.util.ArrayList;
import java.util.List;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Publishes only the chosen lossless delivery master(s) and session report.
 * The session's 24-bit native-rate WAV is the source of truth; no mastering,
 * resampling, MP3 encoding or 16-bit conversion happens during release export.
 *
 * Exporter keeps MediaStore entries pending until every selected file is written.
 * A failure removes only this save's unpublished entries, preserving older exports.
 */
final class ExportPackage {
    private ExportPackage() {}

    static final String WAV_MIME = "audio/x-wav";

    static void publish(Exporter export, File masterWav, File temporaryDir, String base,
                        Release.Info metadata, String report, ExportFormat format) throws IOException {
        publish(export, masterWav, temporaryDir, base, metadata, report, format, null);
    }

    /**
     * v0.9.1: with a context, the WAV and FLAC are written as pending MediaStore entries, then read back from those
     * entries (tags included) and verified before anything is published. A technical failure abandons the save and
     * throws, so a failed export is never published as verified. Returns the report's one-line summary.
     */
    static String publish(Exporter export, File masterWav, File temporaryDir, String base,
                        Release.Info metadata, String report, ExportFormat format, ReleaseCheck.Context check) throws IOException {
        if (format == null) throw new IOException("No delivery format selected");
        File temporaryFlac = null;
        List<File> delivered = new ArrayList<>();
        try {
            if (format.flac) {
                temporaryFlac = File.createTempFile("masterroom-lossless-", ".flac", temporaryDir);
                Flac.encode(masterWav, temporaryFlac, metadata);
                // Verify byte-for-byte equivalent decoded PCM and the FLAC integrity fields.
                Flac.verify(temporaryFlac, masterWav);
            }
            // v0.9.5: the set's names are claimed together, so a repeat save becomes _v1, _v2 for every file.
            // audio/x-wav is the type Android files .wav under; with audio/wav it treated ".wav" as part of the
            // name and put its own number after it.
            List<String> want = new ArrayList<>(), mimes = new ArrayList<>();
            if (format.wav) { want.add(base + "_24bit.wav"); mimes.add(WAV_MIME); }
            if (format.flac) { want.add(base + "_24bit.flac"); mimes.add("audio/flac"); }
            want.add(base + "_session.txt"); mimes.add("text/plain");
            List<String> named = export.reserve(want, mimes);
            int at = 0;
            final String wavName = format.wav ? named.get(at++) : null, flacName = format.flac ? named.get(at++) : null, reportName = named.get(at);
            Uri wavUri = null, flacUri = null;
            if (format.wav)
                wavUri = export.add(wavName, WAV_MIME,
                        out -> Release.copyTagged(masterWav, out, metadata));
            if (format.flac) {
                final File verifiedFlac = temporaryFlac;
                flacUri = export.add(flacName, "audio/flac",
                        out -> copy(verifiedFlac, out));
            }
            String summary = "";
            if (check != null) {
                // The delivered files, read back from their pending entries under their published names.
                if (wavUri != null) delivered.add(rename(export.readBack(wavUri, temporaryDir, ".wav"), wavName));
                if (flacUri != null) delivered.add(rename(export.readBack(flacUri, temporaryDir, ".flac"), flacName));
                ReleaseReport rep = ReleaseCheck.run(masterWav, delivered, check);
                summary = rep.summary();
                report = report + "\n\n" + rep.text();
                if (rep.statusOf("TECHNICAL") == ReleaseReport.Status.FAIL)
                    throw new IOException("Not saved: the release check failed (" + rep.firstFailure() + ")");
            }
            final byte[] reportBytes = report.getBytes(StandardCharsets.UTF_8);
            export.add(reportName, "text/plain",
                    out -> out.write(reportBytes));
            export.publish();
            return summary;
        } catch (IOException | RuntimeException e) {
            export.abandon();
            throw e;
        } finally {
            if (temporaryFlac != null && temporaryFlac.exists()) temporaryFlac.delete();
            for (File f : delivered) f.delete();
        }
    }

    private static File rename(File f, String name) {
        File to = new File(f.getParentFile(), "check-" + System.nanoTime() + "-" + name);
        return f.renameTo(to) ? to : f;
    }

    private static void copy(File file, OutputStream out) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            byte[] bytes = new byte[1 << 16];
            int size;
            while ((size = in.read(bytes)) > 0) out.write(bytes, 0, size);
        }
    }
}
