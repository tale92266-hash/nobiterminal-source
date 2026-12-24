package com.termux.app.nobi;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;

import androidx.annotation.Nullable;

/**
 * v31.12: "External Storage" drawer shortcut — file-manager style
 * Add Storage. First tap opens the system folder picker
 * (ACTION_OPEN_DOCUMENT_TREE); the chosen tree URI is kept with a
 * persistable read+write grant and saved here, so later taps reopen
 * the same folder without asking again.
 *
 * A SAF tree URI is not a shell path, so the real filesystem path is
 * derived from the document id when the provider is the system
 * external-storage provider ("primary:Download" ->
 * /storage/emulated/0/Download, "1234-5678:DCIM" ->
 * /storage/1234-5678/DCIM). Providers without a real path (cloud
 * drives etc.) return null and the caller says so honestly instead
 * of pretending the terminal can cd there.
 */
public final class NobiExternalStorage {

    private static final String PREFS_NAME = "nobi_external_storage";
    private static final String KEY_URI = "tree_uri";
    private static final String KEY_NAME = "display_name";
    private static final String KEY_PATH = "real_path";

    private static final String EXTERNAL_STORAGE_AUTHORITY =
        "com.android.externalstorage.documents";

    private NobiExternalStorage() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    @Nullable
    public static String savedTreeUri(Context context) {
        return prefs(context).getString(KEY_URI, null);
    }

    @Nullable
    public static String savedDisplayName(Context context) {
        return prefs(context).getString(KEY_NAME, null);
    }

    @Nullable
    public static String savedRealPath(Context context) {
        return prefs(context).getString(KEY_PATH, null);
    }

    public static boolean hasSavedFolder(Context context) {
        String uri = savedTreeUri(context);
        return uri != null && !uri.isEmpty();
    }

    public static void save(Context context, Uri treeUri,
                            @Nullable String displayName,
                            @Nullable String realPath) {
        prefs(context).edit()
            .putString(KEY_URI, treeUri.toString())
            .putString(KEY_NAME, displayName)
            .putString(KEY_PATH, realPath)
            .apply();
    }

    public static void clear(Context context) {
        prefs(context).edit().clear().apply();
    }

    /**
     * Take the persistable read+write grant offered by the picker
     * result, so the shortcut survives reboots. Falls back to
     * read-only if the provider offered nothing writable.
     */
    public static void takePersistablePermission(Context context,
                                                 Intent resultData,
                                                 Uri treeUri) {
        int flags = resultData.getFlags()
            & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if (flags == 0) {
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        }
        try {
            context.getContentResolver()
                .takePersistableUriPermission(treeUri, flags);
        } catch (SecurityException e) {
            try {
                context.getContentResolver().takePersistableUriPermission(
                    treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException ignored) {
            }
        }
    }

    /** True while the saved persistable grant is still held. */
    public static boolean hasPersistedPermission(Context context, Uri treeUri) {
        try {
            for (UriPermission permission
                    : context.getContentResolver().getPersistedUriPermissions()) {
                if (treeUri.equals(permission.getUri())
                        && permission.isReadPermission()) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** Release the persistable grant (shortcut removed / replaced). */
    public static void releasePersistedPermission(Context context, Uri treeUri) {
        try {
            context.getContentResolver().releasePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) {
        }
    }

    /** Folder display name from the provider, or null. */
    @Nullable
    public static String queryDisplayName(Context context, Uri treeUri) {
        Cursor cursor = null;
        try {
            String documentId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri documentUri = DocumentsContract
                .buildDocumentUriUsingTree(treeUri, documentId);
            cursor = context.getContentResolver().query(documentUri,
                new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        return null;
    }

    /**
     * Real filesystem path for a picked tree, or null when the
     * provider has no shell-visible path. Only the system
     * external-storage provider (internal storage + SD/USB volumes)
     * and raw-path document ids map to a real path.
     */
    @Nullable
    public static String deriveRealPath(Uri treeUri) {
        try {
            String documentId = DocumentsContract.getTreeDocumentId(treeUri);
            if (documentId == null) return null;
            if (documentId.startsWith("raw:")) {
                String raw = documentId.substring(4);
                return raw.startsWith("/") ? raw : null;
            }
            if (!EXTERNAL_STORAGE_AUTHORITY.equals(treeUri.getAuthority())) {
                return null;
            }
            int colon = documentId.indexOf(':');
            if (colon < 0) return null;
            String volume = documentId.substring(0, colon);
            String relative = documentId.substring(colon + 1);
            String base;
            if ("primary".equalsIgnoreCase(volume)) {
                base = Environment.getExternalStorageDirectory()
                    .getAbsolutePath();
            } else if ("home".equalsIgnoreCase(volume)) {
                base = Environment.getExternalStorageDirectory()
                    .getAbsolutePath() + "/Documents";
            } else {
                base = "/storage/" + volume;
            }
            if (relative.isEmpty()) return base;
            return base + "/" + relative;
        } catch (Exception e) {
            return null;
        }
    }
}
