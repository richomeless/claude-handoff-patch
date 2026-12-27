package app.richomeless.patches.shared

import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility

object Constants {
    /**
     * Claude by Anthropic. Only verified versions are declared: Claude is
     * almost fully R8-obfuscated, so fingerprints do not survive releases.
     * Play delivers split APKs, bundled as .apks for Morphe.
     * (Latest-version-only / .apks approach as documented in
     * ahmedyarub/morphe-patches' Claude compatibility notes; no code copied.)
     * Target version is the build verified by static dex analysis
     * on 2026-12-27 (previous target 1.261222.19 dropped: every pinned
     * obfuscated name shifted in this release).
     */
    val COMPATIBILITY_CLAUDE = Compatibility(
        name = "Claude",
        packageName = "com.anthropic.claude",
        apkFileType = ApkFileType.APKS,
        appIconColor = 0xD97757,
        targets = listOf(
            AppTarget(
                version = "1.261224.19",
                minSdk = 32
            )
        )
    )
}
