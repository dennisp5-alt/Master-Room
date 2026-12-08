package com.dennis.masterroom.ui;

import com.dennis.masterroom.engine.Flac;
import com.dennis.masterroom.engine.Release;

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

    static void publish(Exporter export, File masterWav, File temporaryDir, String base,
                        Release.Info metadata, String report, ExportFormat format) throws IOException {
        publish(export, masterWav, temporaryDir, base, metadata, report, format, null);
    }

    /** v0.9: with a context, the published files are reopened and verified and the release report is added to the session report. */
    static void publish(Exporter export, File masterWav, File temporaryDir, String base,
                        Release.Info metadata, String report, ExportFormat format, ReleaseCheck.Context check) throws IOException {
        if (format == null) throw new IOException("No delivery format selected");
        File temporaryFlac = null;
        try {
            if (format.flac) {
                temporaryFlac = File.createTempFile("masterroom-lossless-", ".flac", temporaryDir);
                Flac.encode(masterWav, temporaryFlac, metadata);
                // Verify byte-for-byte equivalent decoded PCM and the FLAC integrity fields.
                Flac.verify(temporaryFlac, masterWav);
            }
            if (format.wav)
                export.add(base + "_24bit.wav", "audio/wav",
                        out -> Release.copyTagged(masterWav, out, metadata));
            if (format.flac) {
                final File verifiedFlac = temporaryFlac;
                export.add(base + "_24bit.flac", "audio/flac",
                        out -> copy(verifiedFlac, out));
            }
            if (check != null) report = report + "\n\n" + ReleaseCheck.run(masterWav, temporaryFlac, format, check);
            final byte[] reportBytes = report.getBytes(StandardCharsets.UTF_8);
            export.add(base + "_session.txt", "text/plain",
                    out -> out.write(reportBytes));
            export.publish();
        } catch (IOException | RuntimeException e) {
            export.abandon();
            throw e;
        } finally {
            if (temporaryFlac != null && temporaryFlac.exists()) temporaryFlac.delete();
        }
    }

    private static void copy(File file, OutputStream out) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            byte[] bytes = new byte[1 << 16];
            int size;
            while ((size = in.read(bytes)) > 0) out.write(bytes, 0, size);
        }
    }
}
