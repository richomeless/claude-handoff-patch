extension {
    name = "extensions/handoff.mpe"
}

android {
    namespace = "app.richomeless.claudehandoff.extension"
}

dependencies {
    // No AndroidX dependency: in Claude 1.261222.19 AndroidX Core's
    // FileProvider is R8-obfuscated to Lp7/d; and there is no
    // androidx.core.content.FileProvider class at runtime, so the extension
    // calls getUriForFile reflectively (see AndroidHandoffActions).
}
