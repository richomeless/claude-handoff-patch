import app.richomeless.claudehandoff.extension.HandoffCapture;
import app.richomeless.claudehandoff.extension.HandoffEvent;
import app.richomeless.claudehandoff.extension.HandoffMarkdown;

import java.util.Arrays;
import java.util.List;

/** Plain-JVM checks for the exporter; run with javac/java, no framework. */
public final class HandoffMarkdownTest {

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError("FAILED: " + label);
        }
        System.out.println("ok - " + label);
    }

    public static void main(String[] args) {
        List<HandoffEvent> events = Arrays.asList(
                HandoffEvent.userText("Investigate the blur logic"),
                HandoffEvent.skillLoaded("file-reading"),
                HandoffEvent.failure("APK content check", "tool unavailable"),
                HandoffEvent.step("Trace blur conditions", "Checking how the haze blur setting is configured."),
                HandoffEvent.toolRequest("bash", "cd /home/claude/a && python3 y.py\n```\ninner fence\n```", "bash"),
                HandoffEvent.toolResponse("bash", "classes2.dex Lcom/x/compose/h;->a(...)I\nthreshold=35"),
                HandoffEvent.assistantText("Blur is gated by the memory threshold.")
        );

        String md = HandoffMarkdown.render("Blur investigation", "2026-12-24 16:43",
                "Claude 1.261222.19 (main user)", events);

        check(md.contains("Continue the work from where it stopped"), "handoff instruction header");
        check(md.contains("## Step index"), "step index present");
        check(md.contains("1. Trace blur conditions"), "step indexed");
        check(md.contains("Loaded skill: `file-reading`"), "skill captured");
        check(md.contains("### Failed: APK content check"), "failure captured");
        check(md.contains("#### Request — bash"), "request heading");
        check(md.contains("threshold=35"), "response body verbatim, not truncated");
        String log = md.substring(md.indexOf("## Full log"));
        check(log.indexOf("Investigate the blur") < log.indexOf("Trace blur conditions")
                && log.indexOf("Trace blur conditions") < log.indexOf("threshold=35"),
                "chronological order preserved");
        check(md.contains("````bash"), "fence lengthened past embedded fence");

        check("blur-investigation-20261224.md".equals(
                HandoffMarkdown.fileNameFor("Blur investigation!", "20261224")), "file name slug");
        check("claude-handoff.md".equals(HandoffMarkdown.fileNameFor("", "")), "file name fallback");

        HandoffCapture.append("c1", HandoffEvent.assistantText("partial"));
        HandoffCapture.replaceLast("c1", HandoffEvent.assistantText("partial, complete"));
        check(HandoffCapture.snapshot("c1").size() == 1
                && HandoffCapture.snapshot("c1").get(0).body.endsWith("complete"),
                "streaming replaceLast dedupes");
        HandoffCapture.clear("c1");

        System.out.println("\n--- sample export ---\n");
        System.out.println(md);
        System.out.println("ALL CHECKS PASSED");
    }
}
