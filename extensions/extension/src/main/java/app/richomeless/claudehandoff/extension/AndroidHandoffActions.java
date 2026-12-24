package app.richomeless.claudehandoff.extension;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.widget.Toast;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Android shell around {@link HandoffMarkdown}: save the .md file straight
 * to the Downloads folder (primary route — survives main-user to work-user
 * transfer and long logs) and copy to clipboard (secondary, short chats
 * only).
 *
 * <p>Everything is local: no network, no quota use, works after the
 * account's quota is exhausted.
 *
 * <p>Saving goes through the MediaStore Downloads collection
 * ({@code MediaStore.Downloads}, API 29+; Claude's minSdk is 32), so no
 * storage permission is needed and no share sheet is shown. The row is
 * inserted with {@code IS_PENDING=1}, written, then published with
 * {@code IS_PENDING=0}; on failure the pending row is deleted so no empty
 * file is left behind. If a file with the same name already exists,
 * MediaStore renames the new one (e.g. {@code name (1).md}) instead of
 * overwriting, and the toast reports the actual saved name.
 */
public final class AndroidHandoffActions {

    private AndroidHandoffActions() {
    }

    /**
     * Saves the handoff .md to Downloads and toasts the saved file name.
     * No share sheet; failures toast the reason and leave no partial file.
     */
    public static void saveMarkdownToDownloads(
            Context context, String fileName, String markdown) {
        ContentResolver resolver = context.getContentResolver();
        Uri uri = null;
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "text/markdown");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            uri = resolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                throw new IllegalStateException(
                        "MediaStore refused the Downloads entry");
            }
            try (OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) {
                    throw new IllegalStateException(
                            "Could not open the Downloads file for writing");
                }
                out.write(markdown.getBytes(StandardCharsets.UTF_8));
            }
            ContentValues publish = new ContentValues();
            publish.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(uri, publish, null, null);
            toast(context, "Saved to Downloads: " + savedName(resolver, uri, fileName),
                    Toast.LENGTH_LONG);
        } catch (Exception e) {
            if (uri != null) {
                try {
                    resolver.delete(uri, null, null);
                } catch (Exception ignored) {
                    // Best effort: do not mask the original failure.
                }
            }
            toast(context, "Export failed: " + e.getMessage(), Toast.LENGTH_LONG);
        }
    }

    /** Actual display name after insert (MediaStore may rename on collision). */
    private static String savedName(ContentResolver resolver, Uri uri, String fallback) {
        try (Cursor cursor = resolver.query(uri,
                new String[]{MediaStore.MediaColumns.DISPLAY_NAME},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isEmpty()) {
                    return name;
                }
            }
        } catch (Exception ignored) {
            // Fall back to the requested name.
        }
        return fallback;
    }

    /** Copies the handoff text; may not cross Android user/profile boundaries. */
    public static void copyMarkdown(Context context, String markdown) {
        ClipboardManager clipboard =
                (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) {
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("Claude handoff", markdown));
        toast(context, "Handoff copied", Toast.LENGTH_SHORT);
    }

    /** Toasts safely from any thread (export runs off the main thread). */
    static void toast(Context context, String message, int duration) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Toast.makeText(context, message, duration).show();
        } else {
            new Handler(Looper.getMainLooper()).post(
                    () -> Toast.makeText(context, message, duration).show());
        }
    }
}
