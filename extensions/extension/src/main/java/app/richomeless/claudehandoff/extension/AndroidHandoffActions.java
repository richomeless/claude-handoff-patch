package app.richomeless.claudehandoff.extension;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

/**
 * Android shell around {@link HandoffMarkdown}: save/share the .md file
 * (primary route — survives main-user to work-user transfer and long logs)
 * and copy to clipboard (secondary, short chats only).
 *
 * <p>Everything is local: no network, no quota use, works after the
 * account's quota is exhausted.
 *
 * <p>NOTE: needs a FileProvider declared in the patched app (resource patch)
 * with authority {@code <package>.claudehandoff.fileprovider}; that wiring is
 * part of the APK recon step, see STATUS.md.
 */
public final class AndroidHandoffActions {

    private AndroidHandoffActions() {
    }

    /** Writes the handoff to cache and opens the system share sheet. */
    public static void shareMarkdown(Activity activity, String fileName, String markdown) {
        try {
            File dir = new File(activity.getCacheDir(), "claude-handoff");
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IllegalStateException("Could not create export directory");
            }
            File file = new File(dir, fileName);
            try (OutputStreamWriter writer = new OutputStreamWriter(
                    new FileOutputStream(file), StandardCharsets.UTF_8)) {
                writer.write(markdown);
            }
            Uri uri = FileProvider.getUriForFile(
                    activity,
                    activity.getPackageName() + ".claudehandoff.fileprovider",
                    file);
            Intent intent = new Intent(Intent.ACTION_SEND)
                    .setType("text/markdown")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, fileName)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(Intent.createChooser(intent, "Export handoff"));
        } catch (Exception e) {
            Toast.makeText(activity, "Export failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** Copies the handoff text; may not cross Android user/profile boundaries. */
    public static void copyMarkdown(Context context, String markdown) {
        ClipboardManager clipboard =
                (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) {
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("Claude handoff", markdown));
        Toast.makeText(context, "Handoff copied", Toast.LENGTH_SHORT).show();
    }
}
