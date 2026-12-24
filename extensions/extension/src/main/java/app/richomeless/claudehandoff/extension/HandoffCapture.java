package app.richomeless.claudehandoff.extension;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory chronological capture buffer, keyed by conversation/session id.
 *
 * <p>The bytecode patch hooks the app's data layer (message/content-block
 * models as they are parsed or bound) and appends events here; the menu
 * action then renders the buffer for the open conversation. Capture must
 * happen before the UI collapses steps, because collapsed UI state is where
 * tool requests/responses get truncated or dropped.
 *
 * <p>Streaming: when the app re-emits a growing assistant message or tool
 * response, the hook should call {@link #replaceLast} for that event instead
 * of appending duplicates. Exact hook points depend on APK recon.
 */
public final class HandoffCapture {

    private static final Map<String, List<HandoffEvent>> BUFFERS = new ConcurrentHashMap<>();

    private HandoffCapture() {
    }

    public static void append(String conversationId, HandoffEvent event) {
        buffer(conversationId).add(event);
    }

    /** Replaces the most recent event of the same kind (streaming update). */
    public static void replaceLast(String conversationId, HandoffEvent event) {
        List<HandoffEvent> events = buffer(conversationId);
        synchronized (events) {
            for (int i = events.size() - 1; i >= 0; i--) {
                if (events.get(i).kind == event.kind) {
                    events.set(i, event);
                    return;
                }
            }
            events.add(event);
        }
    }

    public static List<HandoffEvent> snapshot(String conversationId) {
        List<HandoffEvent> events = BUFFERS.get(key(conversationId));
        if (events == null) {
            return Collections.emptyList();
        }
        synchronized (events) {
            return new ArrayList<>(events);
        }
    }

    public static void clear(String conversationId) {
        BUFFERS.remove(key(conversationId));
    }

    private static List<HandoffEvent> buffer(String conversationId) {
        return BUFFERS.computeIfAbsent(key(conversationId),
                k -> Collections.synchronizedList(new ArrayList<>()));
    }

    private static String key(String conversationId) {
        return conversationId == null || conversationId.isEmpty() ? "current" : conversationId;
    }
}
