package com.dennis.masterroom.ui;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.FilterOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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
    private final Map<String, Uri> reserved = new HashMap<>();
    private boolean done;

    Exporter(ContentResolver resolver) { this(resolver, MediaStore.Downloads.EXTERNAL_CONTENT_URI, FOLDER); }

    Exporter(ContentResolver resolver, Uri collection, String folder) {
        this.resolver = resolver; this.collection = collection; this.folder = folder;
    }

    /**
     * v0.9.5: claims names for a whole set of files before anything is written. When any name is already
     * used in the folder, the whole set moves to the next free version together: song_24bit_v1.wav,
     * song_24bit_v1.flac and song_session_v1.txt, then _v2 and so on, instead of the phone adding a
     * number after the extension. Returns the names the set will have, in the same order.
     */
    List<String> reserve(List<String> wanted, List<String> mimes) throws IOException {
        if (done) throw new IllegalStateException("already finished");
        Set<String> taken = existingNames();
        for (int version = 0; version < 1000; version++) {
            List<String> tryNames = new ArrayList<>();
            boolean free = true;
            for (String n : wanted) {
                String named = versioned(n, version);
                tryNames.add(named);
                if (taken.contains(named.toLowerCase(Locale.ROOT))) free = false;
            }
            if (!free) continue;
            List<Uri> got = new ArrayList<>();
            boolean clash = false;
            for (int i = 0; i < tryNames.size() && !clash; i++) {
                Uri uri = insert(tryNames.get(i), mimes.get(i));
                got.add(uri);
                String actual = nameOf(uri);
                // A file this app cannot see (from another app, or before a reinstall) still holds the name:
                // the phone renamed this entry. Give the names back and try the next version.
                if (actual != null && !actual.equals(tryNames.get(i))) clash = true;
            }
            if (clash) {
                for (Uri u : got) { made.remove(u); try { resolver.delete(u, null, null); } catch (RuntimeException ignored) { } }
                for (String n : tryNames) { names.remove(n); taken.add(n.toLowerCase(Locale.ROOT)); }
                continue;
            }
            for (int i = 0; i < tryNames.size(); i++) reserved.put(tryNames.get(i), got.get(i));
            return tryNames;
        }
        throw new IOException("Could not save: every version name from 1 to 999 is already used in " + folder);
    }

    /** name.ext with _vN before the extension; version 0 is the name unchanged. */
    static String versioned(String name, int version) {
        if (version == 0) return name;
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? name + "_v" + version : name.substring(0, dot) + "_v" + version + name.substring(dot);
    }

    /** The names already in the folder that this app can see, in lower case. Empty when it cannot ask. */
    private Set<String> existingNames() {
        Set<String> out = new HashSet<>();
        try {
            Bundle q = new Bundle();
            q.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, MediaStore.MediaColumns.RELATIVE_PATH + "=? OR " + MediaStore.MediaColumns.RELATIVE_PATH + "=?");
            q.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, new String[]{folder + "/", folder});
            if (Build.VERSION.SDK_INT >= 30) q.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE);
            try (Cursor c = resolver.query(pending(collection), new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, q, null)) {
                if (c != null) while (c.moveToNext()) { String n = c.getString(0); if (n != null) out.add(n.toLowerCase(Locale.ROOT)); }
            }
        } catch (RuntimeException ignored) {
            // Not able to list: the check after each entry is made still catches a name in use.
        }
        return out;
    }

    /** The name the phone gave an entry, or null when it cannot say. */
    private String nameOf(Uri uri) {
        try {
            Bundle q = new Bundle();
            if (Build.VERSION.SDK_INT >= 30) q.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE);
            try (Cursor c = resolver.query(pending(uri), new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, q, null)) {
                return c != null && c.moveToFirst() ? c.getString(0) : null;
            }
        } catch (RuntimeException e) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static Uri pending(Uri uri) { return Build.VERSION.SDK_INT == 29 ? MediaStore.setIncludePending(uri) : uri; }

    private Uri insert(String name, String mime) throws IOException {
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
        return uri;
    }

    /** Writes one file of the set, still hidden, into its reserved entry or a new one. Throws with a plain reason, after removing it. */
    Uri add(String name, String mime, Writer writer) throws IOException {
        if (done) throw new IllegalStateException("already finished");
        Uri uri = reserved.remove(name);
        if (uri == null) uri = insert(name, mime);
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
