package app.richomeless.patches.claude.handoff

import app.morphe.patcher.patch.bytecodePatch
import app.richomeless.patches.shared.Constants.COMPATIBILITY_CLAUDE

/**
 * Adds a one-tap, fully local "Export handoff" action to a normal Claude
 * conversation (primary target; Claude Code session support is secondary). The export is a Markdown file with the
 * full chronological log (user/assistant text, step titles + summaries,
 * loaded skills, failures, and every tool Request with its full Response),
 * so a second Claude account can attach it and continue the work after the
 * first account's quota runs out. No network, no quota use.
 *
 * STATUS: skeleton. The extension (capture buffer, Markdown renderer,
 * share/clipboard actions) is implemented; the bytecode hooks below need
 * fingerprints from decompiling Claude 1.261222.19. Do not invent them.
 */
@Suppress("unused")
val exportHandoffPatch = bytecodePatch(
    name = "Export handoff",
    description = "Adds an Export handoff action that saves the full conversation/session " +
        "log (including tool requests and responses) as a Markdown file, locally, " +
        "so another Claude account can continue the work.",
    default = true
) {
    compatibleWith(COMPATIBILITY_CLAUDE)

    extendWith("extensions/handoff.mpe")

    execute {
        // TODO(recon) Hook 1 (PRIMARY) — capture in a normal tool-using
        // chat: find where message content blocks (text / tool_use /
        // tool_result / step summaries) are parsed or bound for display,
        // feeding HandoffCapture.append/replaceLast. The reference example
        // for this patch is a normal conversation, not a Claude Code cloud
        // session; code-session capture is a later, secondary surface
        // (existing patches show it is a separate menu/data path).
        //
        // TODO(recon) Hook 2 — menu: add "Export handoff" to the chat
        // overflow menu (code-session menu later), invoking
        // AndroidHandoffActions.shareMarkdown / copyMarkdown with
        // HandoffMarkdown.render(...) over HandoffCapture.snapshot(id).
        //
        // TODO(recon) Hook 3 — resources: FileProvider declaration +
        // file_paths for the share intent, and the menu label string.
        //
        // Until fingerprints exist this patch intentionally does nothing
        // rather than matching the wrong obfuscated method.
    }
}
