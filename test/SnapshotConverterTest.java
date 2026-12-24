import app.richomeless.claudehandoff.extension.HandoffEvent;
import app.richomeless.claudehandoff.extension.HandoffMarkdown;
import app.richomeless.claudehandoff.extension.MiniJson;
import app.richomeless.claudehandoff.extension.SnapshotConverter;

import java.util.Arrays;
import java.util.List;

/**
 * Plain-JVM checks for the snapshot-cache converter. All fixtures are
 * invented, mimicking the on-device schema verified 2026-12-24; no real
 * conversation data. Run with javac/java, no framework.
 */
public final class SnapshotConverterTest {

    private static int passed;

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
        System.out.println("ok - " + label);
    }

    private static SnapshotConverter.RawMessage msg(String id, String parent, String body) {
        return new SnapshotConverter.RawMessage(id, parent, body);
    }

    public static void main(String[] args) {
        // Invented conversation: human ask (old format), assistant with
        // thinking summary + skill + shell tool pair (UI layer + raw layer)
        // + error result + unknown block, then usage_limit stop.
        String human = "{\"format\":26110619,\"id\":\"m1\",\"parent_message_id\":null,"
                + "\"sender\":\"human\",\"index\":0,\"is_complete\":true,\"was_dropped\":false,"
                + "\"stop_reason\":null,\"created_at\":1000,\"input_mode\":\"text\","
                + "\"attachments\":[{\"file_name\":\"sample.apk\",\"file_type\":\"application/octet-stream\"}],"
                + "\"blocks\":[{\"index\":0,\"content\":{\"type\":\"rest\",\"block\":"
                + "{\"type\":\"text\",\"text\":\"افحص منطق البلور في هالملف\"}}}],\"folders\":[]}";

        StringBuilder bigResponse = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            bigResponse.append("line ").append(i).append(" Lcom/example/h;->a()I\\n");
        }
        String assistant = "{\"format\":26122219,\"id\":\"m2\",\"parent_message_id\":\"m1\","
                + "\"sender\":\"assistant\",\"index\":1,\"is_complete\":true,\"was_dropped\":false,"
                + "\"stop_reason\":\"usage_limit\",\"created_at\":2000,\"input_mode\":null,"
                + "\"attachments\":[],\"blocks\":["
                + "{\"index\":0,\"content\":{\"type\":\"thinking\",\"startedAtMs\":1,\"completedAtMs\":2},"
                + "\"summaries\":[{\"summary\":\"Planning the dex inspection\"}]},"
                + "{\"index\":1,\"content\":{\"type\":\"tool\",\"kind\":\"SKILL\",\"state\":\"COMPLETE\","
                + "\"title\":\"Loaded skill: file-reading\",\"summary\":\"\",\"name\":\"skill\","
                + "\"output\":\"\",\"toolUseId\":\"tu-skill\",\"isTruncated\":false}},"
                + "{\"index\":2,\"content\":{\"type\":\"rest\",\"block\":{\"type\":\"tool_use\","
                + "\"id\":\"tu-skill\",\"name\":\"skill\",\"input\":{\"name\":\"file-reading\"}}}},"
                + "{\"index\":3,\"content\":{\"type\":\"tool\",\"kind\":\"SHELL\",\"state\":\"COMPLETE\","
                + "\"title\":\"فحص محتوى APK\",\"summary\":\"Checking how the haze blur setting is configured\","
                + "\"name\":\"bash\",\"output\":\"DUPLICATE-UI-OUTPUT\",\"toolUseId\":\"tu-1\","
                + "\"isTruncated\":false}},"
                + "{\"index\":4,\"content\":{\"type\":\"rest\",\"block\":{\"type\":\"tool_use\","
                + "\"id\":\"tu-1\",\"name\":\"bash\",\"input\":{\"command\":"
                + "\"cd /home/claude/a; cat > y.py <<'EOF'\\nprint(1)\\nEOF\\npython3 y.py\","
                + "\"timeout\":30.50}}}},"
                + "{\"index\":5,\"content\":{\"type\":\"rest\",\"block\":{\"type\":\"tool_result\","
                + "\"tool_use_id\":\"tu-1\",\"is_error\":false,\"content\":[{\"type\":\"text\","
                + "\"text\":\"```\\ninner fence\\n```\\n" + bigResponse + "threshold=35\"}]}}},"
                + "{\"index\":6,\"content\":{\"type\":\"rest\",\"block\":{\"type\":\"tool_use\","
                + "\"id\":\"tu-2\",\"name\":\"bash\",\"input\":{\"command\":\"false\"}}}},"
                + "{\"index\":7,\"content\":{\"type\":\"rest\",\"block\":{\"type\":\"tool_result\","
                + "\"tool_use_id\":\"tu-2\",\"is_error\":true,\"content\":\"exit code 1: boom\"}}},"
                + "{\"index\":8,\"content\":{\"type\":\"rest\",\"block\":{\"type\":\"future_block\","
                + "\"payload\":{\"x\":1}}}},"
                + "{\"index\":9,\"content\":{\"type\":\"text\"},\"text\":\"البلور مربوط بعتبة الذاكرة.\"}"
                + "],\"folders\":[]}";

        List<SnapshotConverter.RawMessage> shuffled = Arrays.asList(
                msg("m2", "m1", assistant), msg("m1", null, human));
        List<SnapshotConverter.RawMessage> ordered =
                SnapshotConverter.orderMessages(shuffled, "m2");
        check(ordered.get(0).messageId.equals("m1"), "leaf chain orders human first");

        List<HandoffEvent> events = SnapshotConverter.convert(ordered);
        String md = HandoffMarkdown.render("", "2026-12-24 17:00", "test", events);

        check(md.contains("افحص منطق البلور"), "human text verbatim (old format tolerated)");
        check(md.contains("sample.apk"), "attachment listed by name");
        check(md.contains("Thinking summary:_ Planning the dex inspection"),
                "thinking exported as labeled summary");
        check(md.contains("Loaded skill: `Loaded skill: file-reading`")
                || md.contains("file-reading"), "skill load called out");
        check(md.contains("فحص محتوى APK"), "Arabic UI step title merged onto raw pair");
        check(md.contains("Checking how the haze blur setting is configured"),
                "UI step summary merged");
        check(!md.contains("DUPLICATE-UI-OUTPUT"), "UI output not double-printed");
        check(md.contains("python3 y.py"), "tool Request verbatim");
        check(md.contains("\"timeout\": 30.50"), "Request numbers keep raw form");
        check(md.contains("line 199"), "large Response not truncated");
        check(md.contains("threshold=35"), "Response tail present");
        check(md.contains("````"), "fence lengthened past embedded backticks");
        check(md.contains("### Failed") && md.contains("exit code 1: boom"),
                "error tool_result marked as failure");
        check(md.contains("future_block"), "unknown block type preserved raw");
        check(md.contains("Stopped: usage limit reached"), "usage_limit stopping point");
        check(md.contains("البلور مربوط بعتبة الذاكرة."), "UI text variant exported");
        int requestCount = md.split("#### Request", -1).length - 1;
        check(requestCount == 3, "exactly one Request per tool_use (got " + requestCount + ")");

        // Ordering fallback without a leaf, and unparseable body preserved.
        List<SnapshotConverter.RawMessage> noLeaf = SnapshotConverter.orderMessages(
                Arrays.asList(msg("b", "a", "{\"index\":1,\"created_at\":2}"),
                        msg("a", null, "{\"index\":0,\"created_at\":1}")), null);
        check(noLeaf.get(0).messageId.equals("a"), "index fallback ordering");
        List<HandoffEvent> broken = SnapshotConverter.convert(
                Arrays.asList(msg("x", null, "not json {")));
        check(broken.get(0).body.contains("not json {"), "unparseable body preserved verbatim");

        // MiniJson round-trip incl. surrogate pair and escapes.
        Object parsed = MiniJson.parse("{\"a\":\"\\uD83D\\uDE00\\n\\\"q\\\"\",\"n\":-1.5e3}");
        String roundTrip = MiniJson.stringify(parsed);
        check(roundTrip.contains("\uD83D\uDE00") && roundTrip.contains("-1.5e3"),
                "MiniJson unicode + raw number round-trip");

        System.out.println(passed + " checks passed");
    }
}
