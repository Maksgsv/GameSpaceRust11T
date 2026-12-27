# Keep JNI native bridges & Rust-Core entrypoints
-keep class com.agate.gamebooster.service.GameSpaceNative { *; }
-keep class com.agate.gamebooster.nativecore.RustCore { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep enums serialized by name across JNI / JSON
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

# Keep root app_process entrypoints invoked directly via CLASSPATH=apk
-keep class com.agate.gamebooster.recorder.RootScreenRecorderMain {
    public static void main(java.lang.String[]);
}
-keep class com.agate.gamebooster.floating.RootVirtualDisplayInputDaemon {
    public static void main(java.lang.String[]);
}
