extension {
    name = "extensions/handoff.mpe"
}

android {
    namespace = "app.richomeless.claudehandoff.extension"
}

dependencies {
    // FileProvider only. Compile-time only: Claude ships AndroidX Core, so the
    // class is present at runtime in the patched app and is not bundled here.
    // APK recon must confirm this; if absent, switch to implementation().
    compileOnly("androidx.core:core:1.13.1")
}
