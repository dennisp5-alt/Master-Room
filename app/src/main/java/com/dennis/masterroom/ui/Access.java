package com.dennis.masterroom.ui;

import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;

/**
 * Lasting read access to the song the user picked (Storage Access Framework). The picker's grant
 * ends with the process, so the song's grant is taken as persistable, using exactly the access the
 * picker granted, and only when the provider offers it. Only the current song is kept: every other
 * kept grant is given back, so grants never pile up. A grant can outlive its file, so restoring
 * checks the file can still be opened.
 */
final class Access {
    private Access() {}

    /** @param resultFlags the flags of the picker's result intent */
    static boolean keep(Context c, Uri uri, int resultFlags) {
        if (uri == null || (resultFlags & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) == 0) return false;
        int mode = resultFlags & Intent.FLAG_GRANT_READ_URI_PERMISSION;
        if (mode == 0) return false;
        try {
            c.getContentResolver().takePersistableUriPermission(uri, mode);
            return true;
        } catch (SecurityException e) {
            return false;
        }
    }

    /** Whether a kept read grant for this file exists. */
    static boolean held(Context c, Uri uri) {
        if (uri == null) return false;
        if (!"content".equals(uri.getScheme())) return true;
        try {
            for (UriPermission p : c.getContentResolver().getPersistedUriPermissions()) {
                if (p.getUri().equals(uri) && p.isReadPermission()) return true;
            }
        } catch (RuntimeException ignored) { }
        return false;
    }

    /** Gives back every kept grant except the one for keep (which may be null). */
    static void releaseAllBut(Context c, Uri keep) {
        try {
            for (UriPermission p : c.getContentResolver().getPersistedUriPermissions()) {
                if (p.getUri().equals(keep)) continue;
                int mode = (p.isReadPermission() ? Intent.FLAG_GRANT_READ_URI_PERMISSION : 0)
                        | (p.isWritePermission() ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0);
                try { c.getContentResolver().releasePersistableUriPermission(p.getUri(), mode); } catch (SecurityException ignored) { }
            }
        } catch (RuntimeException ignored) { }
    }

    /** Whether the file opens now. Off the main thread: a provider may be slow to answer. */
    static boolean readable(Context c, Uri uri) {
        try (AssetFileDescriptor f = c.getContentResolver().openAssetFileDescriptor(uri, "r")) {
            return f != null;
        } catch (Exception e) {
            return false;
        }
    }
}
