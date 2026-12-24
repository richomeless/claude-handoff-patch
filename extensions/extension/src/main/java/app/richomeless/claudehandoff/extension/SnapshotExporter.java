package app.richomeless.claudehandoff.extension;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.widget.Toast;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Android shell for the snapshot-cache export: locate Claude's
 * {@code acc_<account>_org_<org>_conversation_snapshots.db}, read one
 * conversation read-only, convert with {@link SnapshotConverter}, render
 * with {@link HandoffMarkdown}, and save to Downloads via
 * {@link AndroidHandoffActions}.
 *
 * <p>Everything is local and read-only: the database is opened with
 * {@link SQLiteDatabase#OPEN_READONLY} (WAL sidecars are read by SQLite
 * itself; nothing is checkpointed or written), no network, no quota use,
 * so export works after the account's quota is exhausted. The future menu
 * hook only needs {@link #exportConversation(Context, String)}.
 */
public final class SnapshotExporter {

    private static final String DB_SUFFIX = "_conversation_snapshots.db";

    private SnapshotExporter() {
    }

    /**
     * Entry point for the chat-menu hook: the injected click handler only
     * carries the conversation id, so the application Context is resolved
     * here via {@code ActivityThread.currentApplication()} (no Context is
     * captured by Claude's menu lambda). The database read, Markdown
     * render, and Downloads save run off the main thread; no share sheet
     * is shown, only a confirmation toast.
     */
    public static void exportConversation(String conversationId) {
        Context context = applicationContext();
        if (context == null) {
            return;
        }
        exportConversation(context, conversationId);
    }

    /**
     * Saves the handoff .md for the given conversation to Downloads, or
     * toasts why it could not. Work happens on a background thread.
     */
    public static void exportConversation(Context context, String conversationId) {
        Context appContext = context.getApplicationContext();
        new Thread(() -> {
            try {
                String markdown = buildMarkdown(appContext, conversationId);
                String stamp = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US)
                        .format(new Date());
                AndroidHandoffActions.saveMarkdownToDownloads(
                        appContext, HandoffMarkdown.fileNameFor(null, stamp), markdown);
            } catch (Exception e) {
                AndroidHandoffActions.toast(appContext,
                        "Export failed: " + e.getMessage(), Toast.LENGTH_LONG);
            }
        }, "claude-handoff-export").start();
    }

    /** Application Context without any captured Activity/Context. */
    private static Context applicationContext() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object application = activityThread
                    .getMethod("currentApplication").invoke(null);
            if (application instanceof Context) {
                return ((Context) application).getApplicationContext();
            }
        } catch (Exception ignored) {
            // Fall through to the second route.
        }
        try {
            Class<?> appGlobals = Class.forName("android.app.AppGlobals");
            Object application = appGlobals
                    .getMethod("getInitialApplication").invoke(null);
            if (application instanceof Context) {
                return ((Context) application).getApplicationContext();
            }
        } catch (Exception ignored) {
            // No context available; export silently does nothing.
        }
        return null;
    }

    /** Builds the handoff Markdown without saving (also handy for tests). */
    public static String buildMarkdown(Context context, String conversationId)
            throws Exception {
        File dbFile = findDatabase(context, conversationId);
        if (dbFile == null) {
            throw new IllegalStateException(
                    "Conversation not found in the local snapshot cache");
        }
        List<SnapshotConverter.RawMessage> messages = new ArrayList<>();
        String leafMessageId = null;
        SQLiteDatabase db = SQLiteDatabase.openDatabase(
                dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
        try {
            try (Cursor cursor = db.query("snapshot_headers",
                    new String[]{"leaf_message_id"},
                    "conversation_id = ?", new String[]{conversationId},
                    null, null, null)) {
                if (cursor.moveToFirst()) {
                    leafMessageId = cursor.getString(0);
                }
            }
            try (Cursor cursor = db.query("snapshot_messages",
                    new String[]{"message_id", "parent_message_id", "body"},
                    "conversation_id = ?", new String[]{conversationId},
                    null, null, null)) {
                while (cursor.moveToNext()) {
                    byte[] body = cursor.getBlob(2);
                    messages.add(new SnapshotConverter.RawMessage(
                            cursor.getString(0),
                            cursor.getString(1),
                            body == null ? "" : new String(body, StandardCharsets.UTF_8)));
                }
            }
        } finally {
            db.close();
        }
        if (messages.isEmpty()) {
            throw new IllegalStateException(
                    "No cached messages for this conversation yet");
        }
        List<SnapshotConverter.RawMessage> ordered =
                SnapshotConverter.orderMessages(messages, leafMessageId);
        List<HandoffEvent> events = SnapshotConverter.convert(ordered);
        String exportedAt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                .format(new Date());
        return HandoffMarkdown.render("", exportedAt,
                "Claude local snapshot cache", events);
    }

    /**
     * Finds the snapshots database containing this conversation. Several
     * acc/org files can coexist (account switches); each candidate is
     * opened read-only and probed via snapshot_headers.
     */
    private static File findDatabase(Context context, String conversationId) {
        File dir = context.getDatabasePath("placeholder").getParentFile();
        if (dir == null) {
            return null;
        }
        File[] files = dir.listFiles((d, name) -> name.endsWith(DB_SUFFIX));
        if (files == null) {
            return null;
        }
        File only = files.length == 1 ? files[0] : null;
        for (File file : files) {
            SQLiteDatabase db = null;
            try {
                db = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null,
                        SQLiteDatabase.OPEN_READONLY);
                try (Cursor cursor = db.query("snapshot_headers",
                        new String[]{"conversation_id"},
                        "conversation_id = ?", new String[]{conversationId},
                        null, null, null)) {
                    if (cursor.moveToFirst()) {
                        return file;
                    }
                }
            } catch (Exception ignored) {
                // Not a readable snapshots DB; keep looking.
            } finally {
                if (db != null) {
                    db.close();
                }
            }
        }
        // Single candidate but header missing (conversation never flushed a
        // header): still try it; buildMarkdown reports empty honestly.
        return only;
    }
}
