package app.richomeless.claudehandoff.extension;

import java.util.List;

/**
 * Renders captured {@link HandoffEvent}s into a Markdown handoff document a
 * second Claude (different account/profile) can attach and continue from.
 *
 * <p>Rules that matter for an investigation handoff:
 * <ul>
 *   <li>Chronological order is preserved exactly as captured.</li>
 *   <li>Nothing is truncated, summarized, or deduplicated here. A single
 *       dropped line of tool output can be the whole evidence.</li>
 *   <li>Tool Request/Response bodies go in code fences longer than any
 *       backtick run inside them, so embedded fences cannot break out.</li>
 *   <li>A step index up front lets the receiving Claude scan the shape of
 *       the investigation before reading the full log.</li>
 * </ul>
 */
public final class HandoffMarkdown {

    private HandoffMarkdown() {
    }

    /**
     * @param title        conversation/session title, may be empty
     * @param exportedAt   human-readable export timestamp, may be empty
     * @param sourceLabel  e.g. "Claude 1.261222.19 (main user)", may be empty
     * @param events       events in chronological capture order
     */
    public static String render(String title, String exportedAt, String sourceLabel,
                                List<HandoffEvent> events) {
        StringBuilder out = new StringBuilder();
        out.append("# Handoff");
        if (!isBlank(title)) {
            out.append(" — ").append(title.trim());
        }
        out.append("\n\n");
        out.append("> This is a handoff from a previous Claude session whose quota ran out ")
                .append("mid-investigation. Continue the work from where it stopped. ")
                .append("Do not redo the investigation below: treat its findings, tool requests, ")
                .append("and tool outputs as established evidence, verify only what you must, ")
                .append("and pick up at the last step.\n\n");
        if (!isBlank(exportedAt)) {
            out.append("- Exported: ").append(exportedAt.trim()).append('\n');
        }
        if (!isBlank(sourceLabel)) {
            out.append("- Source: ").append(sourceLabel.trim()).append('\n');
        }
        if (!isBlank(exportedAt) || !isBlank(sourceLabel)) {
            out.append('\n');
        }

        appendIndex(out, events);

        out.append("## Full log (chronological)\n\n");
        int stepNumber = 0;
        for (HandoffEvent event : events) {
            switch (event.kind) {
                case USER_TEXT:
                    out.append("### User\n\n").append(ensureTrailingNewline(event.body)).append('\n');
                    break;
                case ASSISTANT_TEXT:
                    out.append("### Claude\n\n").append(ensureTrailingNewline(event.body)).append('\n');
                    break;
                case STEP:
                    stepNumber++;
                    out.append("### Step ").append(stepNumber);
                    if (!event.title.isEmpty()) {
                        out.append(": ").append(event.title);
                    }
                    out.append("\n\n");
                    if (!isBlank(event.body)) {
                        out.append(ensureTrailingNewline(event.body)).append('\n');
                    }
                    break;
                case SKILL_LOADED:
                    out.append("- Loaded skill: `").append(event.title).append("`\n\n");
                    break;
                case FAILURE:
                    out.append("### Failed");
                    if (!event.title.isEmpty()) {
                        out.append(": ").append(event.title);
                    }
                    out.append("\n\n");
                    if (!isBlank(event.body)) {
                        appendFenced(out, event.body, "");
                    }
                    break;
                case TOOL_REQUEST:
                    out.append("#### Request");
                    if (!event.title.isEmpty()) {
                        out.append(" — ").append(event.title);
                    }
                    out.append("\n\n");
                    appendFenced(out, event.body, event.language);
                    break;
                case TOOL_RESPONSE:
                    out.append("#### Response");
                    if (!event.title.isEmpty()) {
                        out.append(" — ").append(event.title);
                    }
                    out.append("\n\n");
                    appendFenced(out, event.body, event.language);
                    break;
                case ARTIFACT:
                    out.append("- Artifact");
                    if (!event.title.isEmpty()) {
                        out.append(": ").append(event.title);
                    }
                    if (!isBlank(event.body)) {
                        out.append(" — ").append(event.body.trim());
                    }
                    out.append("\n\n");
                    break;
                case NOTE:
                default:
                    if (!isBlank(event.body)) {
                        out.append(ensureTrailingNewline(event.body)).append('\n');
                    }
                    break;
            }
        }
        return out.toString();
    }

    private static void appendIndex(StringBuilder out, List<HandoffEvent> events) {
        int stepNumber = 0;
        StringBuilder index = new StringBuilder();
        for (HandoffEvent event : events) {
            if (event.kind == HandoffEvent.Kind.STEP) {
                stepNumber++;
                index.append(stepNumber).append(". ")
                        .append(event.title.isEmpty() ? "(untitled step)" : event.title)
                        .append('\n');
            } else if (event.kind == HandoffEvent.Kind.FAILURE) {
                index.append("- Failed: ")
                        .append(event.title.isEmpty() ? "(untitled)" : event.title)
                        .append('\n');
            } else if (event.kind == HandoffEvent.Kind.SKILL_LOADED) {
                index.append("- Loaded skill: ").append(event.title).append('\n');
            }
        }
        if (index.length() > 0) {
            out.append("## Step index\n\n").append(index).append('\n');
        }
    }

    /** Fence longer than the longest backtick run in the body (min 3). */
    static String fenceFor(String body) {
        int longest = 0;
        int run = 0;
        for (int i = 0; i < body.length(); i++) {
            if (body.charAt(i) == '`') {
                run++;
                longest = Math.max(longest, run);
            } else {
                run = 0;
            }
        }
        int length = Math.max(3, longest + 1);
        StringBuilder fence = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            fence.append('`');
        }
        return fence.toString();
    }

    private static void appendFenced(StringBuilder out, String body, String language) {
        String fence = fenceFor(body);
        out.append(fence).append(language).append('\n');
        out.append(ensureTrailingNewline(body));
        out.append(fence).append("\n\n");
    }

    private static String ensureTrailingNewline(String text) {
        return text.endsWith("\n") ? text : text + "\n";
    }

    private static boolean isBlank(String text) {
        return text == null || text.trim().isEmpty();
    }

    /** Safe file name for the exported document, e.g. for Downloads/share. */
    public static String fileNameFor(String title, String dateStamp) {
        String base = isBlank(title) ? "claude-handoff" : slug(title);
        if (base.isEmpty()) {
            base = "claude-handoff";
        }
        return isBlank(dateStamp) ? base + ".md" : base + "-" + dateStamp.trim() + ".md";
    }

    private static String slug(String title) {
        StringBuilder slug = new StringBuilder();
        boolean lastWasDash = true; // also trims leading dashes
        for (int i = 0; i < title.length() && slug.length() < 60; i++) {
            char c = Character.toLowerCase(title.charAt(i));
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                slug.append(c);
                lastWasDash = false;
            } else if (!lastWasDash) {
                slug.append('-');
                lastWasDash = true;
            }
        }
        int end = slug.length();
        while (end > 0 && slug.charAt(end - 1) == '-') {
            end--;
        }
        return slug.substring(0, end);
    }
}
