# Optimized update-compatible APK

The Android Compatible Release workflow builds with `-PcompatRelease=true` and publishes a verified APK as a separate GitHub prerelease. It uses Release R8/resource shrinking and is non-debuggable, while intentionally retaining the installed debug application's package `com.oai.geminilivetranslate.debug` and versionCode 10202 (versionName 1.2.2-release).

The existing stable debug/public test certificate (SHA-256 `85e27156c4557de4f35b6ebe771dd426f108182894219ff3b6dbed607a230c95`) is checked before building and verified against the APK afterwards. No replacement or additional keystore is created. An installed APK with the same package, certificate and an equal or lower versionCode can normally be updated in place; Android will reject a different signer or a downgrade. Moving from a debuggable APK to a non-debuggable APK also disables debugger/run-as access.

This compatibility build is intended for existing test installations, not trusted private production signing: the stable test private key is publicly accessible. For production use, the existing Android Signed Release workflow and private Secrets remain separate.

Run from Actions > Android Compatible Release > Run workflow, or push changes to the dedicated `release/compatible-apk` branch. Local build command: `./gradlew -PcompatRelease=true testReleaseUnitTest lintRelease assembleRelease`. The workflow must pass APK and signing verification before publishing.
