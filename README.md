# Game Space (Xiaomi 11T)

Game Space is a performance optimizer built for rooted Xiaomi 11T (`agate`) phones. It keeps frame rates steady and touch controls responsive during long gaming sessions, then restores stock kernel and charging settings when you close your game.

## Features

### Performance Modes
When a game opens, the app tunes CPU clusters (`uclamp`, PPM, FPSGO) cleanly and clears background limits so the game gets steady CPU time without sudden mid-match drops.

### Charge-Stop Thermal Protection
While playing on a charger, battery charging itself creates substantial extra heat. Charge-Stop pauses battery charging (`input_suspend`) during gameplay so the device runs without charging heat piling up. If the battery level drops to the protection floor (default **20%**, user-configurable **10–50%**), charging turns back on automatically fail-closed so your phone does not shut down mid-match.

### Touch Response Tuning
Adjusts touch sensitivity, tracking responsiveness, aim precision, edge rejection, and high-rate polling on the Xiaomi 11T touchscreen for faster reactions and steadier swipes.

### 400 Hz Gyroscope Lock
Optional zero-latency gyroscope polling lock (manual or session-scoped) that holds the hardware gyroscope at up to its maximum ~400 Hz sampling rate for steadier motion aiming, with automatic listener release when the game session ends.

### Temperature Safety Guard
Watches processor (SoC) and battery temperatures in the background. If either reaches safe limits (default **48°C** battery, user-configurable **45–55°C**; default **85°C** SoC, user-configurable **78–95°C**), if sensors fail repeatedly, or if the app is force-stopped while a game is boosted, a detached Rust watchdog daemon automatically restores all stock thermal limits and charging behavior.

### Automatic Game Detection
Starts performance tuning as soon as you open a game from your library. When you leave the game, it waits a short grace period in case you just checked a message, then restores your phone back to stock everyday settings to save battery.

### In-Game Floating Panel & Virtual Button Mapping
Adds a compact edge handle inside your games that slides out a dual-panel HUD showing live temperature, battery level, frame pacing, quick shortcuts, performance mode switches, Touch Tuning sliders, 400 Hz Gyro Lock toggle, and multi-profile virtual Button Mapping with a kernel-level `uinput` multi-touch multiplexer and text-based Macro editor.

## Requirements

- **Device & OS:** Xiaomi 11T (`agate`), `arm64-v8a`, Android 10+ (`minSdk 29`, `targetSdk 34`).
- **Root:** Magisk or KernelSU.
- **Permissions:**
  - **Usage Access** (`PACKAGE_USAGE_STATS`) — foreground game session detection without an Accessibility Service.
  - **Display Over Other Apps** (`SYSTEM_ALERT_WINDOW`) — in-game edge handle, dual-panel HUD, and touch-mapping overlay.
  - **Notifications** (`POST_NOTIFICATIONS`) — foreground service status and safety trip alerts on Android 13+.
  - **High Sampling Rate Sensors** (`HIGH_SAMPLING_RATE_SENSORS`) — hardware 400 Hz gyroscope lock above 200 Hz.
  - **Run at Startup** (`RECEIVE_BOOT_COMPLETED`) — boot/update recovery reconciliation and monitor restart.
  - Standard foreground service permissions (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`).

## Build From Source

### Prerequisites

- **JDK 17** with `JAVA_HOME` pointing to the JDK installation.
- **Android SDK** (platform API 34) with `ANDROID_HOME` set (or `sdk.dir` in local `local.properties`).
- **Android NDK r25b** (`25.1.8937393`) matching `minSdk 29` (use NDK r27+ if targeting API 35+).
- **Rust toolchain** `1.83+` (matching `rust-version = "1.83"` in `Cargo.toml` and `Cargo.lock` v4; current stable recommended) with the Android ARM64 target installed:
  ```sh
  rustup target add aarch64-linux-android
  ```

### 1. Cross-Compile Rust Native Library & CLI Daemon

Set `CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER` to your NDK r25b API-29 Clang wrapper and pass `RUSTFLAGS` for 16 KB ELF `PT_LOAD` alignment and an embedded SHA-1 build-id for provenance. (Alternatively, place the same linker and `rustflags` entries in a local, uncommitted `.cargo/config.toml` rather than hardcoding machine-specific paths.)

**Linux / macOS (`bash` / `zsh`):**
```sh
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/25.1.8937393"
# Replace linux-x86_64 with darwin-x86_64 on macOS
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang"
export RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,--build-id=sha1"

cargo build --release --locked --target aarch64-linux-android --lib --bin gamespace_cli
```

**Windows (PowerShell):**
```powershell
$env:ANDROID_NDK_HOME = "$env:ANDROID_HOME\ndk\25.1.8937393"
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = "$env:ANDROID_NDK_HOME\toolchains\llvm\prebuilt\windows-x86_64\bin\aarch64-linux-android29-clang.cmd"
$env:RUSTFLAGS = "-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,--build-id=sha1"

cargo build --release --locked --target aarch64-linux-android --lib --bin gamespace_cli
```

### 2. Stage Native Binaries for Android Packaging

Copy both artifacts into `app/src/main/jniLibs/arm64-v8a/` (`gamespace_cli` is named `libgamespace_cli.so` and extracted via `useLegacyPackaging = true` so root can execute it from `nativeLibraryDir`):

```sh
cp target/aarch64-linux-android/release/libgamespace_agate.so app/src/main/jniLibs/arm64-v8a/libgamespace_agate.so
cp target/aarch64-linux-android/release/gamespace_cli app/src/main/jniLibs/arm64-v8a/libgamespace_cli.so
```

### 3. Configure Release Signing (Release Builds Only)

Debug builds, unit tests, and lint run **without** a keystore. Release packaging tasks (`assembleRelease`, `bundleRelease`, `packageRelease`) fail explicitly if signing credentials are missing or incomplete instead of producing an unsigned APK.

Create a gitignored `keystore.properties` file in the repository root using this template (replace placeholders with your own keystore values; never commit secrets):

```properties
storeFile=release-keystore.jks
storePassword=CHANGE_ME_STORE_PASSWORD
keyAlias=CHANGE_ME_KEY_ALIAS
keyPassword=CHANGE_ME_KEY_PASSWORD
```

For CI pipelines, you can supply the same values via environment variables instead of `keystore.properties`:
`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD`.

### 4. Run Tests, Lint & Build APK

Use `./gradlew` on Linux/macOS or `.\gradlew.bat` on Windows:

```sh
# Rust tests & lint (host + Android target check)
cargo test --locked
cargo clippy --locked --all-targets -- -D warnings
cargo clippy --locked --target aarch64-linux-android --lib --bin gamespace_cli -- -D warnings

# Android unit tests & lint (no keystore required)
./gradlew testDebugUnitTest lintDebug

# Debug APK (no keystore required)
./gradlew assembleDebug

# Signed release APK (v2 + v3 signing; requires keystore.properties or CI env vars)
./gradlew assembleRelease
```
