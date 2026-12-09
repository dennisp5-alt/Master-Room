package com.dennis.masterroom.ui;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.FilterOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Saves a set of files to Download/Master Room as one unit. Each file is written as a pending
 * MediaStore entry, so nothing half-written is ever visible to other apps. Its size on storage is
 * checked against the bytes written before anything is published, and only when every file in the
 * set is complete are they all published together. If any part fails, every entry this save made
 * is removed again; earlier saves are never touched, because each save makes new entries.
 */
final class Exporter {
    /** Writes one file's bytes. */
    interface Writer { void write(OutputStream out) throws IOException; }

    static final String FOLDER = "Download/Master Room";
    private final ContentResolver resolver;
    private final Uri collection;
    private final String folder;
    private final List<Uri> made = new ArrayList<>();
    private final List<String> names = new ArrayList<>();
    private boolean done;

    Exporter(ContentResolver resolver) { this(resolver, MediaStore.Downloads.EXTERNAL_CONTENT_URI, FOLDER); }

    Exporter(ContentResolver resolver, Uri collection, String folder) {
        this.resolver = resolver; this.collection = collection; this.folder = folder;
    }

    /** Writes one file of the set, still hidden. Throws with a plain reason, after removing it. */
    Uri add(String name, String mime, Writer writer) throws IOException {
        if (done) throw new IllegalStateException("already finished");
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri;
        try {
            uri = resolver.insert(collection, v);
        } catch (RuntimeException e) {
            throw new IOException("Could not save " + name + ": the Download folder is not available", e);
        }
        if (uri == null) throw new IOException("Could not save " + name + ": the Download folder is not available");
        made.add(uri);
        names.add(name);
        long wrote;
        try (OutputStream raw = resolver.openOutputStream(uri, "w")) {
            if (raw == null) throw new IOException("Could not save " + name + ": the file could not be opened for writing");
            Counting out = new Counting(new java.io.BufferedOutputStream(raw, 1 << 16));
            writer.write(out);
            out.flush();
            wrote = out.count;
        } catch (IOException | RuntimeException e) {
            throw explained(name, e);
        }
        long stored = sizeOf(uri);
        if (stored >= 0 && stored != wrote) throw new IOException("Could not save " + name + ": only " + stored + " of " + wrote + " bytes reached storage");
        if (wrote == 0) throw new IOException("Could not save " + name + ": nothing was written");
        return uri;
    }

    /** Publishes every file of the set at once. */
    void publish() throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.IS_PENDING, 0);
        for (int i = 0; i < made.size(); i++) {
            int rows;
            try {
                rows = resolver.update(made.get(i), v, null, null);
            } catch (RuntimeException e) {
                throw new IOException("Could not finish saving " + names.get(i), e);
            }
            if (rows != 1) throw new IOException("Could not finish saving " + names.get(i));
        }
        done = true;
    }

    /** Removes every entry this save made. Called when any part failed; harmless after publish. */
    void abandon() {
        if (done) return;
        for (Uri u : made) {
            try { resolver.delete(u, null, null); } catch (RuntimeException ignored) { }
        }
        made.clear();
        names.clear();
        done = true;
    }

    List<Uri> uris() { return new ArrayList<>(made); }

    /** v0.9.1: copies a still-pending entry of this save back out, byte for byte, so the delivered file itself can be verified. */
    File readBack(Uri uri, File dir, String suffix) throws IOException {
        File out = File.createTempFile("masterroom-delivered-", suffix, dir);
        try (java.io.InputStream in = resolver.openInputStream(uri); java.io.OutputStream o = new java.io.FileOutputStream(out)) {
            if (in == null) throw new IOException("The saved file could not be opened again");
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        } catch (IOException | RuntimeException e) {
            out.delete();
            throw e instanceof IOException ? (IOException) e : new IOException(e.getMessage(), e);
        }
        return out;
    }

    private long sizeOf(Uri uri) {
        try (ParcelFileDescriptor fd = resolver.openFileDescriptor(uri, "r")) {
            return fd == null ? -1 : fd.getStatSize();
        } catch (IOException | RuntimeException e) {
            return -1;
        }
    }

    static IOException explained(String name, Exception e) {
        String m = String.valueOf(e.getMessage());
        if (m.contains("ENOSPC") || m.contains("No space") || m.contains("EDQUOT"))
            return new IOException("Not enough free storage to save " + name + ". Free some space and save again; nothing was kept from this save", e);
        if (e instanceof IOException && m.startsWith("Could not save")) return (IOException) e;
        return new IOException("Could not save " + name + " (" + m + "). Nothing was kept from this save", e);
    }

    private static final class Counting extends FilterOutputStream {
        long count;
        Counting(OutputStream out) { super(out); }
        @Override public void write(int b) throws IOException { out.write(b); count++; }
        @Override public void write(byte[] b, int off, int len) throws IOException { out.write(b, off, len); count += len; }
    }
}
