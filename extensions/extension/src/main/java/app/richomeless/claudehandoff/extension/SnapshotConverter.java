package app.richomeless.claudehandoff.extension;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Converts Claude's local snapshot cache (ConversationCacheDatabase) into
 * {@link HandoffEvent}s. Pure Java: the Android layer only reads rows and
 * hands the raw {@code body} JSON strings here, so all mapping logic is
 * JVM-testable with synthetic fixtures.
 *
 * <p>Schema verified on device (Claude 1.261222.19, metadata-only queries,
 * 2026-12-24): {@code snapshot_messages.body} is UTF-8 JSON
 * {@code {format, id, parent_message_id, sender, index, is_complete,
 * was_dropped, stop_reason, created_at, input_mode, attachments, blocks,
 * folders}}. {@code format} is app-version-like and varies per message, so
 * parsing is tolerant: unknown fields and unknown block/content types are
 * preserved as note events with their raw JSON, never dropped, and nothing
 * is truncated.
 *
 * <p>Block shape: {@code {index, content:{type: rest|text|thinking|tool},
 * text?, summaries?, citations?}}. {@code rest} wraps a raw Anthropic API
 * block ({@code text|thinking|tool_use|tool_result|...}); {@code tool} is
 * the UI step layer (title/summary/state/kind). The two layers describe the
 * same tool call, so they are merged by toolUseId: the UI title/summary/
 * state rides on the step, and Request/Response print exactly once from
 * the raw layer.
 */
public final class SnapshotConverter {

    private SnapshotConverter() {
    }

    /** One row of snapshot_messages, body still raw JSON text. */
    public static final class RawMessage {
        public final String messageId;
        public final String parentMessageId;
        public final String bodyJson;

        public RawMessage(String messageId, String parentMessageId, String bodyJson) {
            this.messageId = messageId;
            this.parentMessageId = parentMessageId;
            this.bodyJson = bodyJson;
        }
    }

    /**
     * Orders messages chronologically: walk the parent chain back from the
     * leaf (the branch actually shown), then append any messages not on that
     * chain (e.g. edited branches) ordered by index/created_at so nothing
     * cached is silently lost. Without a usable leaf, everything falls back
     * to index/created_at order.
     */
    public static List<RawMessage> orderMessages(List<RawMessage> messages, String leafMessageId) {
        Map<String, RawMessage> byId = new HashMap<>();
        for (RawMessage message : messages) {
            if (message.messageId != null) {
                byId.put(message.messageId, message);
            }
        }
        List<RawMessage> chain = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String cursor = leafMessageId;
        while (cursor != null && byId.containsKey(cursor) && seen.add(cursor)) {
            RawMessage message = byId.get(cursor);
            chain.add(0, message);
            cursor = parentOf(message);
        }
        List<RawMessage> rest = new ArrayList<>();
        for (RawMessage message : messages) {
            if (message.messageId == null || !seen.contains(message.messageId)) {
                rest.add(message);
            }
        }
        rest.sort(Comparator
                .comparingLong((RawMessage m) -> bodyLong(m, "index", Long.MAX_VALUE))
                .thenComparingLong(m -> bodyLong(m, "created_at", Long.MAX_VALUE)));
        if (chain.isEmpty()) {
            return rest;
        }
        // Off-chain messages (alternate branches) go after the shown branch,
        // still in order, rather than being interleaved by guesswork.
        chain.addAll(rest);
        return chain;
    }

    private static String parentOf(RawMessage message) {
        if (message.parentMessageId != null && !message.parentMessageId.isEmpty()) {
            return message.parentMessageId;
        }
        Map<String, Object> body = tryParseObject(message.bodyJson);
        return MiniJson.stringField(body, "parent_message_id");
    }

    private static long bodyLong(RawMessage message, String key, long fallback) {
        return MiniJson.longField(tryParseObject(message.bodyJson), key, fallback);
    }

    private static Map<String, Object> tryParseObject(String json) {
        try {
            return MiniJson.asObject(MiniJson.parse(json));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** UI-layer tool step metadata, keyed by toolUseId for merging. */
    private static final class ToolMeta {
        String title;
        String summary;
        String state;
        String kind;
        String name;
    }

    /**
     * Maps ordered raw messages to chronological handoff events.
     * Unparseable bodies are preserved verbatim as notes.
     */
    public static List<HandoffEvent> convert(List<RawMessage> orderedMessages) {
        List<Map<String, Object>> bodies = new ArrayList<>();
        for (RawMessage message : orderedMessages) {
            bodies.add(tryParseObject(message.bodyJson));
        }

        // Pre-scan: UI tool steps by toolUseId, and which ids have a raw
        // tool_use (so the UI layer merges instead of double-printing).
        Map<String, ToolMeta> metaByToolUseId = new HashMap<>();
        Set<String> rawToolUseIds = new HashSet<>();
        for (Map<String, Object> body : bodies) {
            for (Map<String, Object> block : blocksOf(body)) {
                Map<String, Object> content = MiniJson.asObject(block.get("content"));
                if (content == null) {
                    continue;
                }
                String type = MiniJson.stringField(content, "type");
                if ("tool".equals(type)) {
                    String id = MiniJson.stringField(content, "toolUseId");
                    if (id != null) {
                        ToolMeta meta = new ToolMeta();
                        meta.title = MiniJson.stringField(content, "title");
                        meta.summary = MiniJson.stringField(content, "summary");
                        meta.state = MiniJson.stringField(content, "state");
                        meta.kind = MiniJson.stringField(content, "kind");
                        meta.name = MiniJson.stringField(content, "name");
                        metaByToolUseId.put(id, meta);
                    }
                } else if ("rest".equals(type)) {
                    Map<String, Object> inner = MiniJson.asObject(content.get("block"));
                    if (inner != null && "tool_use".equals(MiniJson.stringField(inner, "type"))) {
                        String id = MiniJson.stringField(inner, "id");
                        if (id != null) {
                            rawToolUseIds.add(id);
                        }
                    }
                }
            }
        }

        List<HandoffEvent> events = new ArrayList<>();
        for (int i = 0; i < orderedMessages.size(); i++) {
            Map<String, Object> body = bodies.get(i);
            if (body == null) {
                events.add(HandoffEvent.note(
                        "_Unparseable cached message, preserved verbatim:_\n\n"
                                + orderedMessages.get(i).bodyJson));
                continue;
            }
            convertMessage(body, metaByToolUseId, rawToolUseIds, events);
        }
        return events;
    }

    private static List<Map<String, Object>> blocksOf(Map<String, Object> body) {
        List<Map<String, Object>> blocks = new ArrayList<>();
        if (body == null) {
            return blocks;
        }
        List<Object> raw = MiniJson.asArray(body.get("blocks"));
        if (raw == null) {
            return blocks;
        }
        for (Object item : raw) {
            Map<String, Object> block = MiniJson.asObject(item);
            if (block != null) {
                blocks.add(block);
            }
        }
        blocks.sort(Comparator.comparingLong(
                b -> MiniJson.longField(b, "index", Long.MAX_VALUE)));
        return blocks;
    }

    private static void convertMessage(Map<String, Object> body,
                                       Map<String, ToolMeta> metaByToolUseId,
                                       Set<String> rawToolUseIds,
                                       List<HandoffEvent> events) {
        boolean human = "human".equals(MiniJson.stringField(body, "sender"));

        List<Object> attachments = MiniJson.asArray(body.get("attachments"));
        if (attachments != null) {
            for (Object item : attachments) {
                events.add(attachmentEvent(item));
            }
        }

        for (Map<String, Object> block : blocksOf(body)) {
            convertBlock(block, human, metaByToolUseId, rawToolUseIds, events);
        }

        if (MiniJson.boolField(body, "was_dropped", false)) {
            events.add(HandoffEvent.note("_This cached message was marked dropped._"));
        }
        if (!MiniJson.boolField(body, "is_complete", true)) {
            events.add(HandoffEvent.note(
                    "_This cached message was incomplete when stored (possibly still streaming)._"));
        }
        String stopReason = MiniJson.stringField(body, "stop_reason");
        if (stopReason != null && !"end_turn".equals(stopReason)) {
            events.add(stopEvent(stopReason));
        }
    }

    private static HandoffEvent stopEvent(String stopReason) {
        switch (stopReason) {
            case "usage_limit":
                return HandoffEvent.failure("Stopped: usage limit reached",
                        "The previous session stopped here because its quota ran out. "
                                + "Continue from this point.");
            case "error":
                return HandoffEvent.failure("Stopped: error",
                        "The previous session stopped here with an error.");
            case "refusal":
                return HandoffEvent.failure("Stopped: refusal",
                        "The previous session stopped here with a refusal.");
            case "user_canceled":
                return HandoffEvent.note("_Stopped: canceled by the user._");
            default:
                return HandoffEvent.note("_Stopped: " + stopReason + "._");
        }
    }

    private static HandoffEvent attachmentEvent(Object item) {
        Map<String, Object> attachment = MiniJson.asObject(item);
        if (attachment == null) {
            return HandoffEvent.artifact("attachment", String.valueOf(item));
        }
        String name = firstNonBlank(
                MiniJson.stringField(attachment, "file_name"),
                MiniJson.stringField(attachment, "name"),
                MiniJson.stringField(attachment, "title"),
                MiniJson.stringField(attachment, "id"));
        String type = firstNonBlank(
                MiniJson.stringField(attachment, "file_type"),
                MiniJson.stringField(attachment, "type"),
                MiniJson.stringField(attachment, "media_type"),
                MiniJson.stringField(attachment, "mime_type"));
        StringBuilder reference = new StringBuilder();
        if (type != null) {
            reference.append('(').append(type).append(") ");
        }
        reference.append("original file not embedded in the cache export; "
                + "re-attach it if the work depends on it. Raw metadata: ")
                .append(MiniJson.stringify(attachment));
        return HandoffEvent.artifact(name == null ? "attachment" : name, reference.toString());
    }

    private static void convertBlock(Map<String, Object> block, boolean human,
                                     Map<String, ToolMeta> metaByToolUseId,
                                     Set<String> rawToolUseIds,
                                     List<HandoffEvent> events) {
        Map<String, Object> content = MiniJson.asObject(block.get("content"));
        String blockText = MiniJson.stringField(block, "text");
        if (content == null) {
            if (blockText != null && !blockText.isEmpty()) {
                events.add(textEvent(human, blockText));
            } else {
                events.add(unknownNote("block without content", block));
            }
            appendCitations(block, events);
            return;
        }
        String type = MiniJson.stringField(content, "type");
        if (type == null) {
            events.add(unknownNote("block with untyped content", block));
        } else {
            switch (type) {
                case "rest":
                    convertRestBlock(block, content, human, metaByToolUseId, events);
                    break;
                case "tool":
                    convertToolBlock(content, rawToolUseIds, events);
                    break;
                case "text":
                    if (blockText != null && !blockText.isEmpty()) {
                        addTextDeduped(events, human, blockText);
                    }
                    break;
                case "thinking":
                    appendThinkingSummaries(block, null, events);
                    break;
                default:
                    events.add(unknownNote("unknown content type \"" + type + "\"", block));
                    break;
            }
        }
        appendCitations(block, events);
    }

    private static void convertRestBlock(Map<String, Object> block,
                                         Map<String, Object> content, boolean human,
                                         Map<String, ToolMeta> metaByToolUseId,
                                         List<HandoffEvent> events) {
        Map<String, Object> inner = MiniJson.asObject(content.get("block"));
        if (inner == null) {
            events.add(unknownNote("rest block without inner block", block));
            return;
        }
        String type = MiniJson.stringField(inner, "type");
        if (type == null) {
            events.add(unknownNote("rest block with untyped inner block", block));
            return;
        }
        switch (type) {
            case "text": {
                String text = firstNonBlank(MiniJson.stringField(inner, "text"),
                        MiniJson.stringField(block, "text"));
                if (text != null && !text.isEmpty()) {
                    addTextDeduped(events, human, text);
                }
                appendCitations(inner, events);
                break;
            }
            case "thinking":
                appendThinkingSummaries(block, inner, events);
                break;
            case "tool_use":
                convertToolUse(inner, metaByToolUseId, events);
                break;
            case "tool_result":
                convertToolResult(inner, metaByToolUseId, events);
                break;
            default:
                events.add(unknownNote("unknown API block type \"" + type + "\"", block));
                break;
        }
    }

    private static void convertToolUse(Map<String, Object> inner,
                                       Map<String, ToolMeta> metaByToolUseId,
                                       List<HandoffEvent> events) {
        String name = MiniJson.stringField(inner, "name");
        String id = MiniJson.stringField(inner, "id");
        ToolMeta meta = id == null ? null : metaByToolUseId.get(id);

        String title = firstNonBlank(meta == null ? null : meta.title, name, "tool");
        StringBuilder summary = new StringBuilder();
        if (meta != null) {
            if (meta.summary != null && !meta.summary.isEmpty()) {
                summary.append(meta.summary);
            }
            StringBuilder tags = new StringBuilder();
            if (meta.kind != null) {
                tags.append(meta.kind);
            }
            if (meta.state != null) {
                if (tags.length() > 0) {
                    tags.append(" · ");
                }
                tags.append(meta.state);
            }
            if (name != null && !name.equals(title)) {
                if (tags.length() > 0) {
                    tags.append(" · ");
                }
                tags.append(name);
            }
            if (tags.length() > 0) {
                if (summary.length() > 0) {
                    summary.append('\n');
                }
                summary.append('_').append(tags).append('_');
            }
        }
        boolean skill = (meta != null && "SKILL".equals(meta.kind))
                || (name != null && name.toLowerCase().contains("skill"));
        if (skill) {
            events.add(HandoffEvent.skillLoaded(title));
        }
        events.add(HandoffEvent.step(title, summary.toString()));

        Object input = inner.get("input");
        String request;
        if (input == null) {
            request = "";
        } else if (input instanceof String) {
            request = (String) input;
        } else {
            request = MiniJson.stringify(input);
        }
        events.add(HandoffEvent.toolRequest(name == null ? "" : name, request, "json"));
    }

    private static void convertToolResult(Map<String, Object> inner,
                                          Map<String, ToolMeta> metaByToolUseId,
                                          List<HandoffEvent> events) {
        String toolUseId = MiniJson.stringField(inner, "tool_use_id");
        ToolMeta meta = toolUseId == null ? null : metaByToolUseId.get(toolUseId);
        String foundTitle = firstNonBlank(meta == null ? null : meta.title,
                MiniJson.stringField(inner, "name"));
        String title = foundTitle == null ? "" : foundTitle;
        boolean isError = MiniJson.boolField(inner, "is_error", false)
                || (meta != null && "ERROR".equals(meta.state));
        String response = flattenResultContent(inner.get("content"));
        if (isError) {
            events.add(HandoffEvent.failure(
                    title.isEmpty() ? "tool result" : title, response));
        } else {
            events.add(HandoffEvent.toolResponse(title, response));
        }
        // Preserve alternate renderings verbatim when the cache carries them;
        // their exact shape is not verified, so raw JSON is the honest form.
        for (String key : new String[]{"display_content", "structured_content"}) {
            Object extra = inner.get(key);
            if (extra != null && !(extra instanceof String && ((String) extra).isEmpty())) {
                events.add(HandoffEvent.note("_Tool result " + key
                        + " (raw, as stored):_\n\n" + MiniJson.stringify(extra)));
            }
        }
        appendCitations(inner, events);
    }

    /** tool_result content: string, or array of blocks; text verbatim. */
    private static String flattenResultContent(Object content) {
        if (content == null) {
            return "";
        }
        if (content instanceof String) {
            return (String) content;
        }
        List<Object> items = MiniJson.asArray(content);
        if (items == null) {
            return MiniJson.stringify(content);
        }
        StringBuilder out = new StringBuilder();
        for (Object item : items) {
            Map<String, Object> part = MiniJson.asObject(item);
            String text = part == null ? null : MiniJson.stringField(part, "text");
            if (text != null) {
                out.append(text);
            } else if (item instanceof String) {
                out.append((String) item);
            } else {
                if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') {
                    out.append('\n');
                }
                out.append(MiniJson.stringify(item)).append('\n');
            }
        }
        return out.toString();
    }

    /** UI tool layer with no raw counterpart: emit it standalone. */
    private static void convertToolBlock(Map<String, Object> content,
                                         Set<String> rawToolUseIds,
                                         List<HandoffEvent> events) {
        String id = MiniJson.stringField(content, "toolUseId");
        if (id != null && rawToolUseIds.contains(id)) {
            return; // merged onto the raw tool_use/tool_result pair
        }
        String title = firstNonBlank(MiniJson.stringField(content, "title"),
                MiniJson.stringField(content, "name"), "tool");
        String kind = MiniJson.stringField(content, "kind");
        String state = MiniJson.stringField(content, "state");
        if ("SKILL".equals(kind)) {
            events.add(HandoffEvent.skillLoaded(title));
        }
        StringBuilder summary = new StringBuilder();
        String summaryText = MiniJson.stringField(content, "summary");
        if (summaryText != null) {
            summary.append(summaryText);
        }
        if (kind != null || state != null) {
            if (summary.length() > 0) {
                summary.append('\n');
            }
            summary.append('_');
            if (kind != null) {
                summary.append(kind);
            }
            if (kind != null && state != null) {
                summary.append(" · ");
            }
            if (state != null) {
                summary.append(state);
            }
            summary.append('_');
        }
        events.add(HandoffEvent.step(title, summary.toString()));

        Object output = content.get("output");
        if (output != null) {
            String text = output instanceof String
                    ? (String) output : MiniJson.stringify(output);
            if (!text.isEmpty()) {
                if ("ERROR".equals(state)) {
                    events.add(HandoffEvent.failure(title, text));
                } else {
                    events.add(HandoffEvent.toolResponse(title, text));
                }
            }
        }
        Object display = content.get("display");
        if (display != null) {
            events.add(HandoffEvent.note("_Tool display data (raw, as stored):_\n\n"
                    + MiniJson.stringify(display)));
        }
        if (MiniJson.boolField(content, "isTruncated", false)) {
            events.add(HandoffEvent.note(
                    "_Note: the app marked this step's stored output as truncated._"));
        }
    }

    /**
     * Thinking is exported as its stored summaries, labeled as summaries.
     * Raw thinking text is only included if the cache actually stores it,
     * and is labeled as stored text, never presented as a summary.
     */
    private static void appendThinkingSummaries(Map<String, Object> block,
                                                Map<String, Object> inner,
                                                List<HandoffEvent> events) {
        List<String> summaries = new ArrayList<>();
        collectSummaries(block == null ? null : block.get("summaries"), summaries);
        if (inner != null) {
            collectSummaries(inner.get("summaries"), summaries);
        }
        for (String summary : summaries) {
            events.add(HandoffEvent.note("_Thinking summary:_ " + summary));
        }
        String thinking = inner == null ? null : MiniJson.stringField(inner, "thinking");
        if (thinking != null && !thinking.trim().isEmpty()) {
            events.add(HandoffEvent.note(
                    "_Thinking text as stored in the cache:_\n\n" + thinking));
        }
        if (summaries.isEmpty() && (thinking == null || thinking.trim().isEmpty())) {
            events.add(HandoffEvent.note(
                    "_Thinking step (no summary stored in the cache)._"));
        }
    }

    private static void collectSummaries(Object value, List<String> out) {
        List<Object> items = MiniJson.asArray(value);
        if (items == null) {
            String single = MiniJson.asString(value);
            if (single != null && !single.trim().isEmpty()) {
                out.add(single);
            }
            return;
        }
        for (Object item : items) {
            if (item instanceof String) {
                if (!((String) item).trim().isEmpty()) {
                    out.add((String) item);
                }
            } else {
                Map<String, Object> map = MiniJson.asObject(item);
                String text = map == null ? null : firstNonBlank(
                        MiniJson.stringField(map, "summary"),
                        MiniJson.stringField(map, "text"));
                if (text != null) {
                    out.add(text);
                } else if (item != null) {
                    out.add(MiniJson.stringify(item));
                }
            }
        }
    }

    private static void appendCitations(Map<String, Object> holder,
                                        List<HandoffEvent> events) {
        if (holder == null) {
            return;
        }
        Object citations = holder.get("citations");
        List<Object> items = MiniJson.asArray(citations);
        if (items == null || items.isEmpty()) {
            return;
        }
        StringBuilder out = new StringBuilder("_Citations (as stored):_\n");
        for (Object item : items) {
            Map<String, Object> citation = MiniJson.asObject(item);
            String url = citation == null ? null : firstNonBlank(
                    MiniJson.stringField(citation, "url"),
                    MiniJson.stringField(citation, "source"));
            String title = citation == null ? null
                    : MiniJson.stringField(citation, "title");
            if (url != null || title != null) {
                out.append("- ");
                if (title != null) {
                    out.append(title).append(' ');
                }
                if (url != null) {
                    out.append(url);
                }
                out.append('\n');
            } else {
                out.append("- ").append(MiniJson.stringify(item)).append('\n');
            }
        }
        events.add(HandoffEvent.note(out.toString()));
    }

    private static HandoffEvent textEvent(boolean human, String text) {
        return human ? HandoffEvent.userText(text) : HandoffEvent.assistantText(text);
    }

    /** UI text layer can repeat the raw text block; print it once. */
    private static void addTextDeduped(List<HandoffEvent> events, boolean human, String text) {
        if (!events.isEmpty()) {
            HandoffEvent last = events.get(events.size() - 1);
            HandoffEvent.Kind kind = human
                    ? HandoffEvent.Kind.USER_TEXT : HandoffEvent.Kind.ASSISTANT_TEXT;
            if (last.kind == kind && last.body.equals(text)) {
                return;
            }
        }
        events.add(textEvent(human, text));
    }

    private static HandoffEvent unknownNote(String what, Map<String, Object> raw) {
        return HandoffEvent.note("_Preserved " + what + " (raw, as stored):_\n\n"
                + MiniJson.stringify(raw));
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value;
            }
        }
        return null;
    }
}
