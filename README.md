# Game Space (Xiaomi 11T)

Game Space is a performance optimizer built for rooted Xiaomi 11T phones. It keeps frame rates steady and touch controls responsive during long gaming sessions, then puts your phone back to stock settings when you close your game.

## Features

### Performance Modes
When a game opens, the app locks the processor clusters cleanly and clears background limits so the game gets steady CPU time without sudden mid-match drops.

### Charge-Stop Thermal Protection
While playing on a charger, battery charging itself creates a lot of extra heat. Charge-Stop pauses battery charging during gameplay so the device runs without charging heat piling up. If the battery level drops to 20%, charging turns back on automatically so your phone does not shut down mid-match.

### Touch Response Tuning
Adjusts touch sensitivity, tracking responsiveness, aim precision, edge rejection, and high-rate polling on the Xiaomi 11T touchscreen for faster reactions and steadier swipes.

### Temperature Safety Guard
Watches processor and battery temperatures in the background. If either reaches safe limits (48 C on the battery or 85 C on the processor), or if the app is force-stopped while a game is boosted, a background guard automatically restores all stock thermal limits and charging behavior.

### Automatic Game Detection
Starts performance tuning as soon as you open a game from your library. When you leave the game, it waits a short moment in case you just checked a message, then restores your phone back to normal everyday settings to save battery.

### In-Game Floating Panel & Virtual Button Mapping
Adds a compact edge handle inside your games that slides out a dual-panel HUD showing live temperature, battery level, frame pacing, quick shortcuts, performance mode switches, Touch Tuning sliders, and multi-profile virtual Button Mapping with a kernel-level `uinput` multi-touch multiplexer and text-based Macro editor.

## Requirements

This app is made specifically for the Xiaomi 11T (`agate`) with root access enabled through Magisk or KernelSU, along with **Usage Access** (`PACKAGE_USAGE_STATS`) and **Display Over Other Apps** (`SYSTEM_ALERT_WINDOW`) permissions so it can detect game sessions and show the in-game overlay without an Accessibility Service.

## Build From Source

1. Build the Rust JNI library and CLI/uinput daemon for ARM64 Android:
   ```sh
   cargo build --release --target aarch64-linux-android --lib --bin gamespace_cli
   ```
2. Copy `target/aarch64-linux-android/release/libgamespace_agate.so` and `target/aarch64-linux-android/release/gamespace_cli` (as `libgamespace_cli.so`) into `app/src/main/jniLibs/arm64-v8a/`.
3. Build the Android release APK:
   ```sh
   ./gradlew assembleRelease
   ```
