package app.richomeless.claudehandoff.extension;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

/**
 * Android shell around {@link HandoffMarkdown}: save/share the .md file
 * (primary route — survives main-user to work-user transfer and long logs)
 * and copy to clipboard (secondary, short chats only).
 *
 * <p>Everything is local: no network, no quota use, works after the
 * account's quota is exhausted.
 *
 * <p>Sharing reuses Claude's own FileProvider
 * ({@code WaitingFileProvider}, authority
 * {@code com.anthropic.claude.provider}, verified in 1.261222.19): its
 * paths XML covers {@code cache-path tmp/} and {@code files-path tmp/}, so
 * the .md is written under {@code cacheDir/tmp/} and no resource patch or
 * extra provider declaration is needed. AndroidX Core's FileProvider is
 * R8-obfuscated to {@code Lp7/d;} in that build (there is no
 * {@code androidx.core.content.FileProvider} class at runtime), so
 * {@code getUriForFile} is called reflectively, trying the obfuscated name
 * first and the AndroidX name as a fallback for other builds.
 */
public final class AndroidHandoffActions {

    /** Authority of Claude's WaitingFileProvider (1.261222.19). */
    static final String PROVIDER_AUTHORITY = "com.anthropic.claude.provider";

    private AndroidHandoffActions() {
    }

    /** Writes the handoff to cache/tmp and opens the system share sheet. */
    public static void shareMarkdown(Context context, String fileName, String markdown) {
        try {
            File dir = new File(context.getCacheDir(), "tmp");
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IllegalStateException("Could not create export directory");
            }
            File file = new File(dir, fileName);
            try (OutputStreamWriter writer = new OutputStreamWriter(
                    new FileOutputStream(file), StandardCharsets.UTF_8)) {
                writer.write(markdown);
            }
            Uri uri = getUriForFile(context, file);
            Intent intent = new Intent(Intent.ACTION_SEND)
                    .setType("text/markdown")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, fileName)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            // ClipData carries the URI grant through the chooser to the
            // finally chosen target on all Android versions.
            intent.setClipData(ClipData.newUri(
                    context.getContentResolver(), fileName, uri));
            Intent chooser = Intent.createChooser(intent, "Export handoff");
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (!(context instanceof Activity)) {
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(chooser);
        } catch (Exception e) {
            toast(context, "Export failed: " + e.getMessage(), Toast.LENGTH_LONG);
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

    /**
     * {@code FileProvider.getUriForFile} via reflection: obfuscated
     * {@code p7.d} in Claude 1.261222.19, AndroidX name as fallback.
     */
    private static Uri getUriForFile(Context context, File file) throws Exception {
        String[] classNames = {"p7.d", "androidx.core.content.FileProvider"};
        Exception last = null;
        for (String className : classNames) {
            try {
                Class<?> provider = Class.forName(className);
                Method method = provider.getMethod("getUriForFile",
                        Context.class, String.class, File.class);
                Object uri = method.invoke(null, context, PROVIDER_AUTHORITY, file);
                if (uri instanceof Uri) {
                    return (Uri) uri;
                }
                throw new IllegalStateException(
                        className + ".getUriForFile returned no Uri");
            } catch (Exception e) {
                last = e;
            }
        }
        throw new IllegalStateException(
                "FileProvider not found (tried p7.d and AndroidX)", last);
    }
}
