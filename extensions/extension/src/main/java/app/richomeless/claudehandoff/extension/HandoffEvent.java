package app.richomeless.claudehandoff.extension;

/**
 * One chronological event captured from a Claude conversation or Claude Code
 * session at the data layer, before the UI collapses or truncates it.
 *
 * <p>Pure Java on purpose: no Android types, so the exporter is unit-testable
 * on a plain JVM and the Android bridge stays a thin shell around it.
 */
public final class HandoffEvent {

    public enum Kind {
        USER_TEXT,
        ASSISTANT_TEXT,
        STEP,          // a titled investigation step, with its summary line
        SKILL_LOADED,  // e.g. "Loaded skill: file-reading"
        FAILURE,       // a failed step/tool, kept verbatim
        TOOL_REQUEST,  // command/script/arguments exactly as sent
        TOOL_RESPONSE, // tool output exactly as returned
        ARTIFACT,      // file/artifact reference produced in the session
        NOTE
    }

    public final Kind kind;
    /** Step/tool title, may be empty. */
    public final String title;
    /** Body text. Never truncated by the exporter. */
    public final String body;
    /** Optional language hint for code fences (e.g. "bash"), may be empty. */
    public final String language;

    private HandoffEvent(Kind kind, String title, String body, String language) {
        this.kind = kind;
        this.title = title == null ? "" : title.trim();
        this.body = body == null ? "" : body;
        this.language = language == null ? "" : language.trim();
    }

    public static HandoffEvent userText(String body) {
        return new HandoffEvent(Kind.USER_TEXT, "", body, "");
    }

    public static HandoffEvent assistantText(String body) {
        return new HandoffEvent(Kind.ASSISTANT_TEXT, "", body, "");
    }

    public static HandoffEvent step(String title, String summary) {
        return new HandoffEvent(Kind.STEP, title, summary, "");
    }

    public static HandoffEvent skillLoaded(String name) {
        return new HandoffEvent(Kind.SKILL_LOADED, name, "", "");
    }

    public static HandoffEvent failure(String title, String detail) {
        return new HandoffEvent(Kind.FAILURE, title, detail, "");
    }

    public static HandoffEvent toolRequest(String title, String request, String language) {
        return new HandoffEvent(Kind.TOOL_REQUEST, title, request, language);
    }

    public static HandoffEvent toolResponse(String title, String response) {
        return new HandoffEvent(Kind.TOOL_RESPONSE, title, response, "");
    }

    public static HandoffEvent artifact(String title, String reference) {
        return new HandoffEvent(Kind.ARTIFACT, title, reference, "");
    }

    public static HandoffEvent note(String body) {
        return new HandoffEvent(Kind.NOTE, "", body, "");
    }
}
