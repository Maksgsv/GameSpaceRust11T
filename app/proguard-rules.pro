-keep class com.topjohnwu.superuser.** { *; }
-keep interface com.topjohnwu.superuser.** { *; }

-keep class com.agate.gamebooster.service.GameSpaceNative { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
