# Proguard rules for GameBoosterAgate

# Keep libsu classes
-keep class com.topjohnwu.superuser.** { *; }
-keep interface com.topjohnwu.superuser.** { *; }

# Keep native methods & Rust JNI bridge
-keep class com.agate.gamebooster.service.GameSpaceNative { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
