package app.richomeless.claudehandoff.extension;

/**
 * Click handler for the injected "Export handoff" menu item.
 *
 * <p>Claude's menu items carry an obfuscated Kotlin {@code Function0}
 * ({@code Lq20/b;} in 1.261222.19, {@code invoke()Ljava/lang/Object;}).
 * Extension source cannot implement that interface at compile time, so the
 * patch adds the interface and a generated {@code invoke()} method to this
 * class at patch time; {@code invoke()} calls {@link #export()} and returns
 * {@code kotlin.Unit}. Keep this class, its constructor and {@link #export()}
 * public and unrenamed (extension proguard rules keep everything).
 */
public final class HandoffClick {

    private final String conversationId;

    public HandoffClick(String conversationId) {
        this.conversationId = conversationId;
    }

    /** Called by the patch-generated {@code invoke()} on menu tap. */
    public void export() {
        SnapshotExporter.exportConversation(conversationId);
    }
}
