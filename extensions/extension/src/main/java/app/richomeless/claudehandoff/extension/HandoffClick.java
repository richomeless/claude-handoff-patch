package app.richomeless.claudehandoff.extension;

import java.lang.reflect.Field;

/**
 * Click handler for the injected "Export handoff" menu item.
 *
 * <p>Claude's menu items carry an obfuscated Kotlin {@code Function0}
 * ({@code Lq48/b;} in 1.261225.19, {@code invoke()Ljava/lang/Object;}).
 * Extension source cannot implement that interface at compile time, so the
 * patch adds the interface and a generated {@code invoke()} method to this
 * class at patch time; {@code invoke()} calls {@link #export()} and returns
 * {@code kotlin.Unit}. Keep this class, its constructor and {@link #export()}
 * public and unrenamed (extension proguard rules keep everything).
 *
 * <p>The constructor captures Claude's chat-menu state holder object
 * ({@code Lg14/c;} in 1.261225.19) rather than the conversation id string,
 * and the id is resolved lazily at tap time ({@code state.B.B}: id wrapper
 * field {@code B}, then its String field {@code B}). This keeps the menu
 * item unconditional: it is added even if the id is not populated yet at
 * composition time, and a resolution failure surfaces as an export error
 * toast instead of a silently missing menu item. A plain String id is also
 * accepted directly.
 */
public final class HandoffClick {

    private final Object stateOrId;

    public HandoffClick(Object stateOrId) {
        this.stateOrId = stateOrId;
    }

    /** Called by the patch-generated {@code invoke()} on menu tap. */
    public void export() {
        SnapshotExporter.exportConversation(resolveConversationId());
    }

    private String resolveConversationId() {
        Object value = stateOrId;
        // Walk state.B.B (id wrapper, then id String) reflectively; the
        // obfuscated field names are pinned to Claude 1.261225.19
        // (state holder Lg14/c, id wrapper Lf02/tn; both fields still named B).
        for (int depth = 0; depth < 2 && value != null && !(value instanceof String);
                depth++) {
            value = readFieldB(value);
        }
        return value instanceof String ? (String) value : null;
    }

    private static Object readFieldB(Object target) {
        try {
            Field field = target.getClass().getDeclaredField("B");
            field.setAccessible(true);
            return field.get(target);
        } catch (Exception e) {
            return null;
        }
    }
}
