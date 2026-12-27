# Claude Handoff Patch

A [Morphe](https://morphe.software) patch for the Claude Android app
(`com.anthropic.claude`) that adds a one-tap **Export handoff** action.

> **Status: prerelease.** The patch adds an **Export handoff** item to the
> conversation overflow menu (not gated on the employee/internal flag),
> reads the conversation from Claude's local snapshot cache, and saves the
> Markdown file automatically to the Downloads folder (no share sheet),
> with a toast confirming the saved file name. It is pinned to Claude
> `1.261225.19` and fails loudly on a build whose obfuscation differs.
> Device-verified on 2026-12-24 via root mount: in v1.0.0-dev.3 the menu
> item appeared and tapping it produced the handoff `.md` (through the
> share sheet); the automatic Downloads save replaces the share sheet in
> the next prerelease and still needs its own on-device test.

## Why

If you run Claude under two accounts (for example Android's main user and
work user), the first account's quota can run out in the middle of a long
investigation, and the second Claude has to start from zero. Claude has no
"export this conversation" button, and account data export is not available
from the Android app.

This patch exports the full session log locally — no network, no quota use,
so it works after the quota is exhausted — as a Markdown file you can attach
to a chat with the second account and say "continue".

The export keeps, in chronological order:

- your messages and Claude's replies
- investigation step titles and summaries
- loaded skills and failed steps
- every tool **Request** (commands/scripts) and its full **Response** output,
  verbatim and untruncated
- a step index up front, and a header telling the receiving Claude to
  continue from the last step instead of redoing the investigation

Tapping **Export handoff** saves `claude-handoff-YYYYMMDD-HHMM.md`
straight to Downloads — attach that file in the second account's chat.
The `.md` file is the reliable route for long logs and for moving between
Android users/profiles.

## Supported version

- Claude `1.261225.19` (minSdk 32). The previous target `1.261224.19`
  is no longer supported: the menu builder, item factory, item and
  divider obfuscated names shifted in the `1.261225.19` release, so the
  patch now targets that build only. If patching fails saying Morphe is
  using a cached previous Claude build, clear Morphe Manager's cache and
  re-select the installed app, then patch again.
  Claude is heavily R8-obfuscated, so only verified versions are declared compatible; expect a patch update per
  Claude release. Play delivers Claude as split APKs (base +
  `split_config.arm64_v8a` + `split_config.xxhdpi` on the reference device)
  — give Morphe the splits bundled as an `.apks` file.

The primary target is a **normal Claude conversation with tools** (step
titles, tool requests/responses); Claude Code cloud-session export is a
secondary, later surface.

## Install

1. Add this repository as a patch source in Morphe Manager:

   <a href="https://morphe.software/add-source?github=richomeless/claude-handoff-patch">
     <img src=".github/assets/add-to-morphe.svg" alt="Add to Morphe" height="48">
   </a>

   Or manually add `https://github.com/richomeless/claude-handoff-patch`.
2. Patch Claude with **Export handoff** enabled.
3. **Use Morphe's Root mount mode.** A normally patched build is signed with
   a different key and Claude sign-in can break; root mount bind-mounts the
   patched APK over the stock install, so Android still sees Anthropic's
   original package, certificate, and data.

## 🩹 Patches list

<!-- PATCHES_START -->
> **[v1.0.0-dev.9](https://github.com/richomeless/claude-handoff-patch/releases/tag/v1.0.0-dev.9)**&nbsp;&nbsp;&middot;&nbsp;&nbsp;`dev`&nbsp;&nbsp;&middot;&nbsp;&nbsp;**1 patch** across **1 app**&nbsp;&nbsp;&middot;&nbsp;&nbsp;[Full details](PATCHES.md)

| # | App | Patches | Version | Package |
|---|---|---|---|---|
| 1 | [**Claude**](PATCHES.md#claude-comanthropicclaude) | 1 | `1.261225.19` | [`com.anthropic.claude`](https://play.google.com/store/apps/details?id=com.anthropic.claude) |
<!-- PATCHES_END -->

## Privacy

The export is generated entirely on your device, saved to Downloads, and
only leaves the device when you send the file yourself. It contains everything in the session — including
commands and tool outputs — so read it before sharing it anywhere public.

## Building

- Run `./gradlew :patches:buildAndroid` (JDK 21).
- The built patches `.mpp` file is found in `patches/build/libs/patches-*.mpp`.
- Exporter logic checks (plain JVM, no framework): compile
  `extensions/extension/src/main/java/app/richomeless/claudehandoff/extension/Handoff*.java`
  together with `test/HandoffMarkdownTest.java` and run `HandoffMarkdownTest`.

## License

GPL-3.0-or-later, as with the Morphe patches template. See [LICENSE](LICENSE)
and [NOTICE](NOTICE). Not affiliated with Anthropic or Morphe.
