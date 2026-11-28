# SystemMonitor — R8 rules.
# The app is pure framework Java: no reflection on its own classes, no
# serialization, no JNI. Keep our class names anyway (cheap insurance,
# dex is tiny) while still allowing member shrinking/obfuscation.
# This also keeps ShellService's name, which Shizuku instantiates by
# class name in its own process.
-keep class com.systemmonitor.root.* { *; }
-keep class com.systemmonitor.root.** { *; }

# Shizuku API: binder plumbing, AIDL stubs and the provider are reached
# reflectively / by name across processes — keep them intact (small).
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-keep interface rikka.shizuku.** { *; }

# Keep line numbers out; strip verbose logging calls in release.
-assumenosideeffects class android.util.Log {
    public static *** v(...);
    public static *** d(...);
}
