# PureRustGameSpace (Xiaomi 11T / `agate`)

Rust-first Android rewrite of **Game Space (`com.agate.gamebooster`)** for rooted Xiaomi 11T (`agate`, `arm64-v8a`, Android 10+) devices.

## Release 2.0.2

[Signed ARM64 APK](https://github.com/Maksgsv/GameSpaceRust11T/releases/download/v2.0.2/GameSpace-v2.0.2-arm64-v8a-release.apk) · [SHA-256](https://github.com/Maksgsv/GameSpaceRust11T/releases/download/v2.0.2/GameSpace-v2.0.2-arm64-v8a-release.apk.sha256) · [Changelog and fix catalog](CHANGELOG.md)

Minimum SDK 29, target SDK 34. Kernel tuning requires root. Install over an existing version only when the package signatures match.

## Architecture

All core business logic, hardware control, persistent root shell, profile persistence, macro DSL execution, native touch multiplexing, telemetry parsing, and rotating logging live in a 4-crate Rust workspace, while Kotlin is strictly a thin Android Framework & Jetpack Compose Material 3 shell with **zero `libsu` dependency**.

- **`crates/gamespace-hardware`**: Xiaomi 11T (`agate`) kernel tuning (`uclamp`/`stune`/`cpufreq`, MediaTek PPM OSS + Lineage 4.19, FPSGO/GBE, `/proc/driver/thermal/*` + `mi_thermald`/`thermalloadalgod` control, charge-stop & battery floor hysteresis, `/dev/xiaomi-touch` ioctl presets, display refresh rate `60/90/120` Hz, boot-scoped snapshots & `revert_emergency.sh`, 10-slot `/dev/uinput` physical+virtual touch multiplexer, and `WatchdogDaemon`).
- **`crates/gamespace-core`**: Pure platform-independent Rust application core:
  - `config.rs`: Domain models, sanitizers, and atomic `JsonConfigStore` (`agate_config.json`) with one-time upgrade migration from legacy SharedPreferences.
  - `root_shell.rs`: Persistent interactive `su` root shell (separate stdout/stderr framing, 10s timeout, auto-reconnect, POSIX single-quote escaping) replacing `libsu`.
  - `macro_dsl.rs`: Full Macro DSL parser (`click`, `multiclick`, `slide`, `delay`, `loop`/`endloop`, `release`), 32 KiB/500-line/10k-op/300s budgets, and visual overlay projection.
  - `mapping.rs`: JSON v2 mapping profile store (+ v1 migration, canonical path containment, SHA-256 long-filename truncation, 2 MiB cap, `.corrupt.<ts>` backups, atomic `.tmp` writes) and display rotation coordinate transforms.
  - `touch_engine.rs`: Native multi-slot `TouchEngine` + `UinputPipeInjector` driving `uinput-daemon` on a dedicated serial IO thread with generation fencing and instant `Condvar` cancellation for `loop -1`.
  - `telemetry.rs`, `gyro.rs`, `detector.rs`, `bridge.rs`, `logger.rs`: SurfaceFlinger layer/latency/frame-dump FPS parser, 3-fail/60s JNI circuit breaker, 400 Hz gyro rate estimator & lock state machine, foreground game detector & `proc-check` parser, diagnostics/RAM cleaner, sidebar root tools, and 512 KiB rotating live logger + crash/capture bundle writer.
- **`crates/gamespace-cli`**: Root CLI executable (`gamespace_cli`, packaged as `app/src/main/jniLibs/arm64-v8a/libgamespace_cli.so`).
- **`crates/gamespace-jni`**: Panic-safe JNI cdylib (`gamespace_agate`, packaged as `app/src/main/jniLibs/arm64-v8a/libgamespace_agate.so`) exposing both the frozen 6-function `GameSpaceNative` contract and `RustCore`.
- **`app/`**: Thin Android `Application`, `MainActivity`, `BootReceiver`, `GameDetectorService`, `FloatingOverlayService`, `WindowManager` overlays, and full Material 3 Jetpack Compose Dashboard + Dual-Panel Sidebar UI (`applicationId = "com.agate.gamebooster"`).

## Build & Verification

### 1. Rust Host Tests, Lint & Host JNI DLL (for JVM JNI tests)
```powershell
cargo test --workspace
cargo clippy --workspace --all-targets -- -D warnings
cargo build -p gamespace-jni
```

### 2. Cross-Compile Release Native Binaries (`arm64-v8a`)
```powershell
$env:ANDROID_NDK_HOME = "$env:ANDROID_HOME\ndk\25.1.8937393"
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = "$env:ANDROID_NDK_HOME\toolchains\llvm\prebuilt\windows-x86_64\bin\aarch64-linux-android29-clang.cmd"
$env:RUSTFLAGS = "-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,--build-id=sha1"

cargo clippy --workspace --target aarch64-linux-android -- -D warnings
cargo build --release --target aarch64-linux-android -p gamespace-jni -p gamespace-cli

Copy-Item target\aarch64-linux-android\release\libgamespace_agate.so app\src\main\jniLibs\arm64-v8a\libgamespace_agate.so -Force
Copy-Item target\aarch64-linux-android\release\gamespace_cli app\src\main\jniLibs\arm64-v8a\libgamespace_cli.so -Force
```

### 3. Android Unit Tests (with real Rust JNI) & APK Build
```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```
