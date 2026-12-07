# libsu:core:5.2.2 ships its own consumer proguard.txt (including debug-log stripping
# and Shell$Initializer / RootService keep rules); avoid overly broad wildcard keeps.

# Preserve JNI bridge entry points and native method signatures matching libgamespace_agate.so.
-keep class com.agate.gamebooster.service.GameSpaceNative { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# Preserve serialized enum constant names and valueOf/values lookups across JSON/SharedPreferences.
-keep enum com.agate.gamebooster.mapping.ActionMode {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep enum com.agate.gamebooster.ui.theme.ColorPaletteMode {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
