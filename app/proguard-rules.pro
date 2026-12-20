# Project-specific R8 optimization, obfuscation, and hardening rules.

# Flatten obfuscated package names and increase renaming aggressiveness to hinder reverse engineering.
-repackageclasses 'o'
-allowaccessmodification
-overloadaggressively
-optimizations !code/simplification/arithmetic,!code/simplification/cast,!field/*,!class/merging/*

# Strip verbose debug logs in release builds.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Preserve WebView JavaScript bridges used by AI Studio Web mode.
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Preserve FFmpegKit JNI entry points and native callbacks.
-keep class com.arthenica.ffmpegkit.** { *; }
-keep class com.arthenica.smartexception.** { *; }
-dontwarn com.arthenica.ffmpegkit.**

# Preserve AndroidX Media3 Transformer/Effect internals referenced reflectively.
-dontwarn androidx.media3.**

# OkHttp optional platform warnings.
-dontwarn okhttp3.internal.platform.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Preserve generic signatures/annotations only where required.
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# Preserve JNI bindings for the current WebRTC AEC3 and Silero/ONNX Runtime audio engines.
-keep class cn.enaium.webrtc.aec3.** { *; }
-keep class ai.onnxruntime.** { *; }
