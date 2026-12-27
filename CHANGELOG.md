# Changelog & Fix Catalog

All notable changes, release artifacts, and audited engineering fixes for **Game Space (Xiaomi 11T / `agate`)** are documented in this catalog.

---

## [v2.0.2](https://github.com/Maksgsv/GameSpaceRust11T/releases/tag/v2.0.2) - 2026-12-27

**Version:** `2.0.2-purerust-agate` (Rust workspace 2.0.2)

Game Space for Xiaomi 11T (`agate`) • Android 10+ • ARM64 • versionCode 7

### Changes since 2.0.1

- Dashboard counters, settings and RAM cleaner cards now observe Compose state instead of reading a one-time value during composition.
- Internal audio capture reports a clear error if Android denies access while creating the recorder.
- Desktop Rust tests no longer discover or write the host's live CPU frequency policies. Android keeps its device-specific CPU policy handling.

### Included since the previous GitHub release (v1.2.1)

- Four Rust crates now separate hardware access, application logic, CLI and JNI.
- Fixed partial thermal rollback, skipped PPM restoration writes, uclamp recovery and watchdog startup failures.
- Improved process detection after service restarts, recording cleanup, FPS timing and recovery of telemetry and multi-window settings.
- Game profile writes are atomic. Mapping drafts stay with their game and profile. Macro validation and preview use the same parse.

### Release verification

- 129 Rust tests and 123 Android JVM tests passed, including JNI integration. Clippy passed on the host and Android ARM64.
- The APK uses the same signing certificate as v1.2.1 and 2.0.1. Device testing covered 2.0.1 only.
- APK SHA-256 `105c7f5d318c370b31be9ec0685451183fc36b0651c4bbb752d4598203830161`

### Installation

Use the signed APK below to update an existing installation with a matching signing certificate. Root is required for kernel controls. Verify the download with the accompanying SHA-256 file. The source archives are for developers.

## 2.0.1 - 2026-12-27 (repository build, versionCode 6)

- Kept failed profile edits available for retry and blocked launch after a failed save. Applied all game settings in a single write and reused configuration snapshots and profile builders.
- Kept mapping drafts separate across games, rejected more than 48 nodes per profile and corrected Android 10 landscape touch dimensions.
- Restored remaining PPM policies after individual write failures. Preserved valid stock uclamp values and rolled back partially applied thermal changes.
- Added checks for manual launch and watchdog failures. Retried malformed process checks and resumed monitoring after empty service restarts.
- Persisted original multi-window settings for recovery across process death. Stopped telemetry changes if backup failed.
- Fixed start/stop races in the recorder, enforced a three-minute limit and used a monotonic clock for frame timing.
- The APK in commit `822ccc0` was tested on a Xiaomi 11T running Android 16. The subsequent CI fixes in `e1bf44a` are included in the v2.0.2 release.

---

## [v1.2.1] - 2026-12-07

**Version:** `1.2.1-rust-agate` (`versionCode = 4`, Rust `gamespace_agate = 1.2.1`)  
**Target ABI:** `arm64-v8a` | **Min SDK:** Android 10 (API 29) | **Target SDK:** Android 14 (API 34)

### Comprehensive Post-v1.2.0 Audit & Hardening Fixes (`40d8c3d`)

- **Rust Engine, Thermal/PPM Safety & Watchdog Daemon:**
  - Coupled PPM throttling policy toggles (`3`, `4`, `5`) to explicit thermal-bypass state (`lock_max_frequencies_with_thermal_bypass`, `apply_balanced_frequencies_with_thermal_bypass`), hardened thermal daemon pause/resume to target system-UID `mi_thermald`/`thermalloadalgod`, restored kernel thermal nodes (`sspm_thermal_throttle`, `clbcct`, `clabcct`, `clabcct_lcmoff`, `thermal_limit`) before `SIGCONT`, added live bypass detection (`is_bypass_active_live`) and `thermal_bypass.active` tracking, and restored thermal limits on battery over-temperature in `nativeTickSafetyMonitor`.
  - Hardened the detached Rust watchdog daemon (`src/guard/daemon.rs`) with an exclusive `flock` (`guard.lock`), `SIGTERM`/`SIGINT` signal handlers with interruptible sleep slices, OOM score protection (`-500`), PID+starttime+cmdline identity verification (`ProcessIdentity`) against PID reuse, and strict CLI validation (`--version`, overflow/bounds checks, state-dir-scoped baselines, and clean-baseline enforcement).
  - Hardened snapshot, display, touch, FPSGO, JNI, and sysfs I/O subsystems: expanded scalar stock defaults (`17` paths), allowed-path validation and shell-safe revert script quoting, per-state-dir display refresh rate baselines (`display_min_rr.baseline` and all 4 settings keys), `touch_snapshot.json` boot-ID validation with ordered fallback reset, balanced FPSGO profile table (`BALANCED_WRITES`), safe `u64` → `jlong` telemetry encoding with `catch_unwind` JNI guards, periodic thermal zone re-probing (`30 s`), and `O_NOFOLLOW`/`0o700`/`0o600` secure path enforcement (`ensure_secure_dir`).
- **Android Core, Root Shell, Session Lifecycle & Foreground Detection:**
  - Separated stdout/stderr in `RootManager` (adding `executeMerged` for `am start` diagnostics), coalesced concurrent `requestRootAsync` callers with a reactive `StateFlow<Boolean?>`, restricted verbose `libsu` logging to debuggable builds, added NUL-stripping POSIX shell quoting (`quoteShellArg`), and resolved the active Android user ID (`resolveCurrentUserId`) in `UsageMonitorHelper`.
  - Hardened JNI/CLI resilience and kernel controllers: added a `GameSpaceNative` direct-JNI circuit breaker (3 failures / 60 s cooldown) with JSON-line extraction (`extractLastJsonLine`), synchronized `KernelTuner` tuning state (`tuningStateLock`) and startup reconciliation guards, `PowerController` prefetched-status fail-closed enforcement, `DetachedGuardManager` Celsius unit helpers, `GyroBoostController` screen-interactive listener suspension, `TelemetryAndBackgroundController` persistent diagnostic-settings backup/restore (`__UNSET__` sentinel) with process-count delta tracking, and `SidebarToolsController` PID-tracked `screenrecord` lifecycle management.
  - Hardened `GameDetectorService`, `FloatingOverlayService`, `TelemetryCollector`, `GameConfigManager`, and `GameBoosterApp`: boot-ID + monotonic `elapsedRealtime` + wall-clock active-session validation, type-safe `SharedPreferences` readers (`safeGet*`), manual-launch grace re-probing, lockscreen awareness, explicit `specialUse` foreground service compatibility, live safety-threshold reloads (`ACTION_RELOAD_THRESHOLDS`), `LatestWinsSerialRunner` serialization for sidebar actions, predictive-back (`OnBackInvokedCallback`) handling, scoped SurfaceFlinger ERE patterns and frame-latency FPS parsing, and removal of static `GameBoosterApp.instance` with duplicate-start monitoring guard.
- **Touch Mapping, Macro Engine & Uinput Daemon:**
  - Hardened the Rust `/dev/uinput` multiplexer (`src/kernel/uinput.rs`) with cloned ABS-axis normalization, bounded `StdinLineFramer` oversized-line recovery, deferred grab backoff retries, 10-slot saturation and active tracking-ID collision avoidance, post-`SYN_DROPPED` cached-coordinate replay, empty `EV_SYN` suppression, and batch `QUIT` detection.
  - Hardened `UinputTouchInjector`, `TouchEngine`, `JsonProfileManager`, `MacroScriptParser`, `TouchOverlayManager`, and `MappingInspectorView`: root preflight and failure-cooldown backoff (`3 s`), graceful stdin-EOF → `SIGTERM` → destroy teardown, `daemonErrorFlow` UI surfacing, unified `HeldRemapSlot` and press/release job tracking, profile store size/count/length caps (`2 MiB`, `24` profiles, `48` nodes, `16` targets) with corrupt-file backups and collision-free filename hashing, macro UTF-8 byte/line/expanded-op/duration budgets (`32 KiB`, `512` chars/line, `10,000` ops, `300 s`), IME-aware movable inspector shifting, hardware back-key exit in edit mode, and visual macro overlay syncing.
- **Jetpack Compose UI, Sidebar Overlay, State Management & Accessibility:**
  - Migrated dashboard state to a lifecycle-aware `DashboardViewModel` (`MainActivity`) preserving the selected tab across configuration changes with edge-to-edge rendering; unified `DashboardStateHolder` actions (root retry, library/shortcut persistence, global touch preview/commit, and battery/thermal safety limit updates) with root-availability gating.
  - Refactored `HardwareTuningTab`, `SettingsTab`, `GamesTab`, `DashboardDialogs`, `AdvancedGameProfileDialog`, `GameSidebarOverlay`, `LeftPerformancePanel`, `RightToolsPanel`, `ButtonMappingSubPanel`, and `SidebarPrimitives`: isolated live gyro Hz collection to narrow composables to avoid unnecessary parent recompositions, added thermal-bypass confirmation dialog and high-heat visual warnings, deduplicated app-picker dialogs, gated dynamic color strictly to Android 12+ (`ThemeManager.isDynamicColorSupported`), added `AppIconView.rasterizeCapped`, improved accessibility semantics (`Role.Switch`, `Role.Button`, `selectableGroup`, `contentDescription`, `stateDescription`), and added a monochrome adaptive launcher icon (`ic_launcher_monochrome.xml`).
- **Build, Signing, Lint, CI & Documentation:**
  - Validated all four release signing keys (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) plus keystore file existence in `app/build.gradle.kts`, added CI environment variable fallback (`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`), enforced explicit failure on release packaging tasks when unsigned (keeping debug/test/lint tasks functional without a keystore), and enabled APK Signature Scheme v3 (`enableV3Signing = true`).
  - Upgraded Android Gradle Plugin `8.2.2` → `8.3.2` (compatible with Gradle `8.5`) to resolve `ObsoleteLintCustomCheck` on `RuntimeIssueRegistry` and restore all 14 Compose runtime lint checks; bumped `core-ktx` (`1.13.1`) and `activity-compose` (`1.9.0`) within `compileSdk 34`; pinned `rust-version = "1.83"` in `Cargo.toml` and rebuilt both `arm64-v8a` native libraries (`libgamespace_agate.so`, `libgamespace_cli.so`) with 16 KB ELF `PT_LOAD` alignment and embedded SHA-1 build-ids.
  - Scoped JitPack in `settings.gradle.kts` to `com.github.topjohnwu.libsu`, tightened `app/proguard-rules.pro` (removing redundant broad `libsu` keep wildcards and keeping persisted `ActionMode` / `ColorPaletteMode` enums), removed unused `WAKE_LOCK` permission and set `BootReceiver` `android:exported="false"` in `AndroidManifest.xml`, pinned Gradle `8.5` `distributionSha256Sum`, set executable git mode (`100755`) on `gradlew`, added GitHub Actions CI (`.github/workflows/ci.yml`), expanded Rust and Android JVM unit test suites, and updated `README.md` with accurate permissions, toolchain requirements, safety ranges, 400 Hz Gyro Lock, and build instructions.

---

## [v1.2.0] - 2026-12-07

**Version:** `1.2.0-rust-agate` (`versionCode = 3`, Rust `gamespace_agate = 1.2.0`)  
**Target ABI:** `arm64-v8a` | **Min SDK:** Android 10 (API 29) | **Target SDK:** Android 14 (API 34)

### Features & Architecture Improvements

- **Session Persistence & Watchdog Resilience (`013cd24`):**
  - Hardened detached watchdog daemon lifecycle and startup restart grace handling (`src/guard/daemon.rs`, `src/kernel/io.rs`, `DetachedGuardManager.kt`, `GameDetectorService.kt`, `GameConfigManager.kt`, `RootManager.kt`).
  - Refined in-game floating overlay edge handle behavior (`FloatingOverlayService.kt`, `GameSidebarOverlay.kt`) and redesigned the dashboard Games carousel (`DashboardScreen.kt`).
- **Modular Dashboard & Sidebar Refactoring (`06b2e60`):**
  - Split monolithic `DashboardScreen.kt` and `GameSidebarOverlay.kt` into dedicated components and state holders: `DashboardStateHolder.kt`, `GamesTab.kt`, `HardwareTuningTab.kt`, `SettingsTab.kt`, `DashboardDialogs.kt`, `AdvancedGameProfileDialog.kt`, `AppIconView.kt`, `LeftPerformancePanel.kt`, `RightToolsPanel.kt`, `ButtonMappingSubPanel.kt`, and `SidebarPrimitives.kt`.
  - Expanded Android JVM unit test suites covering parsers, dashboard state serialization, and UI formatting.

---

### Fix Catalog (35 Verified Fixes — `807f25a`)

#### 1. Rust Kernel Engine, Safety & Watchdog Daemon (`FIX-01` .. `FIX-06`)

| ID | Priority | Category | Files | Summary |
| :--- | :--- | :--- | :--- | :--- |
| `FIX-01` | P1 | Error Handling \| Performance | `src/kernel/io.rs`, `src/kernel/mod.rs`, `src/kernel/uinput.rs`, `src/jni/bridge.rs` | Rejected non-finite (`NaN`/`inf`) thermal and battery strings in sysfs parsers and `nativeReadTelemetry`; fixed `read_gpu_load_pct()` returning `None` at `0%` load (`Some(0)`/`min(100)`); replaced `Box<dyn Iterator>` heap allocation in `SlotMultiplexer::select_unified_slot` with a stack-only loop. |
| `FIX-02` | P0 | Error Handling \| State Management | `src/kernel/io.rs`, `src/kernel/power.rs`, `src/kernel/display.rs`, `src/kernel/snapshot.rs`, `src/kernel/touch.rs`, `src/kernel/uinput.rs`, `src/guard/daemon.rs` | Enforced fail-closed `PowerController::tick_safety_monitor()` on unreadable capacity/temperature or `NaN` (`PowerSafetyConfig::sanitized()`, `evaluate_charge_stop_safety()`); switched all state/baseline/guard/snapshot writers to `write_atomic_secure()`; switched `DisplayController::restore_default_refresh_rate()` to best-effort full restore without `?` early return; handled `EINTR` and added `MAX_STDIN_LINE_BYTES` (8192B) cap in `run_uinput_daemon`. |
| `FIX-03` | P0 | Error Handling \| Performance \| State Management | `src/kernel/mod.rs`, `src/kernel/uinput.rs` | Tracked `disable_charge_stop()` restore errors in `KernelManager::restore_default_mode()` and preserved the `tuning.active` dirty flag via `write_atomic_secure()` when restore partially fails; bounded `try_acquire_grab` drain iterations (64 reads); eliminated `Vec<InputEvent>` heap allocations in `write_raw_events` via stack `[InputEvent; 64]` buffer for standard frames (`<= 64` events). |
| `FIX-04` | P0 | Error Handling \| State Management | `src/guard/daemon.rs`, `src/bin/cli.rs`, `src/kernel/touch.rs`, `src/kernel/mod.rs` | Filtered `app_pid <= 1` in `WatchdogDaemon::new`, removed `guard.heartbeat` on clean `guard.stop` exit, and ignored stale pre-start heartbeats (`evaluate_heartbeat_age_secs`); stopped CLI `restore` subcommands (`fpsgo`/`ppm`/`uclamp`) from overwriting snapshots before restoring; rejected non-positive `uinput-daemon` dimensions; retained `touch_snapshot.json` on ioctl restore failure and forwarded `state_dir` to `TouchController` in `KernelManager::with_state_dir()`. |
| `FIX-05` | P0 | Error Handling \| State Management \| Memory Safety | `src/kernel/uinput.rs` | Handled `EV_SYN/SYN_DROPPED` ghost-touch recovery via `recover_physical_after_syn_dropped`, bounded `phys_frame` growth (`MAX_PHYS_FRAME_EVENTS = 256`), filtered non-report `EV_SYN` events, and detached cleanly on fatal evdev read errors (`ENODEV`/`EIO`). |
| `FIX-06` | P0 | Error Handling \| State Management | `src/kernel/power.rs`, `src/kernel/uclamp.rs`, `src/kernel/snapshot.rs`, `src/kernel/thermal.rs`, `src/kernel/display.rs` | Validated battery capacity within `0..=100` (`parse_battery_capacity`); enforced fail-closed checks on `enable_charge_stop` and `tick_safety_monitor` when `input_suspend` or capacity is unreadable; sanitized corrupt `uclamp`/snapshot revert values (`sanitize_stock_uclamp`, `KernelSnapshot::safe_revert_value` never re-suspending charging); added full rollback on partial `disable_thermal_throttling` failures; enforced `ensure_secure_dir` in `DisplayController::capture_baseline_once`. |

#### 2. Android Kernel Controllers & Root Bridge (`FIX-07` .. `FIX-12`)

| ID | Priority | Category | Files | Summary |
| :--- | :--- | :--- | :--- | :--- |
| `FIX-07` | P0 | UI/FPS \| Error Handling \| State Management | `GameBoosterApp.kt`, `KernelTuner.kt`, `MainActivity.kt` | Moved blocking `RustEngineBridge.ensureBinariesReady()` JNI/root I/O off the Main thread into `appScope.launch(Dispatchers.IO)` after root grant; kept `KernelTuner.setAppContext()` non-blocking; guarded `MainActivity` root callback lifecycle (`!isFinishing && !isDestroyed`), switched to `applicationContext`, and preserved `CancellationException`. |
| `FIX-08` | P0 | Memory Leak \| State Management | `GyroBoostController.kt` | Fixed `HandlerThread` leak and stale post-unlock ghost Hz readings by extracting `GyroRateEstimator`, tagging registrations with `@Volatile activeGeneration`, wrapping `registerListener` in `try/catch`, and calling `removeCallbacksAndMessages(null)`/`quitSafely()` on unregister. |
| `FIX-09` | P1 | Error Handling \| State Management \| Memory Leak | `GyroBoostController.kt` | Guarded null `HandlerThread.looper` before `Handler(looper)`, added atomic lock request rollback (`GyroLockRequests`) synchronized with `_isManualLockEnabled`, cleared `sensorManager = null` on `unregisterListenerLocked()`, and clamped `safeWindowNs >= 1`. |
| `FIX-10` | P1 | Error Handling \| State Management | `UsageMonitorHelper.kt` | Updated the 60-second permission check debounce timestamp in `ensurePermissionsAndCleanLegacy()` only when root is active and shell execution succeeds. |
| `FIX-11` | P0 | Error Handling \| State Management | `PowerController.kt`, `RustEngineBridge.kt`, `KernelTuner.kt` | Enforced fail-closed `PowerController.checkAndEnforceFloor()` across both JNI and CLI fallback paths (`shouldTripChargeStopFailClosed`); verified `guard.pid` cmdline before root kill (`buildStopOldGuardPidSnippet`); deferred `KernelTuner.markTuningApplied()` until after `apply-json` succeeds. |
| `FIX-12` | P0 | Error Handling \| State Management | `RustEngineBridge.kt`, `PowerController.kt`, `KernelTuner.kt` | Fixed shell operator precedence in `ensureBinariesReady()` with subshell grouping (`buildPrepareStateDirCommand`) so `|| true` never masks directory/permission failures; enforced `appPid > 1` in `startGuardDaemon`; enforced fail-closed `PowerController` handling on null status JSON or invalid capacity; validated refresh rates (`sanitizeRefreshRate` for `60`/`90`/`120` Hz) in `KernelTuner`. |

#### 3. Background Services, Game Detection & Telemetry (`FIX-13` .. `FIX-22`)

| ID | Priority | Category | Files | Summary |
| :--- | :--- | :--- | :--- | :--- |
| `FIX-13` | P0 | Memory Leak \| Error Handling | `FloatingOverlayService.kt` | Added `isOverlayInitialized` lifecycle guards against uninitialized `lateinit` views; updated `attachDualPanelWindow()` to return `Boolean` with `disposeComposition()` rollback and `expandSidebar()` fallback on attach failures; guarded non-cancellation exceptions in `onDestroy()` cleanup. |
| `FIX-14` | P0 | State Management | `GameDetectorService.kt` | Serialized `startGameSession()`, `attachPreTunedSession()`, and `stopGameSession()` with a `Mutex`-backed `SessionTransitionCoordinator`; marked thermal state flags `@Volatile`; checked `isActive` inside watchdog loops; guarded `notify()` against `SecurityException` and wrapped `onDestroy()` cleanup in `try/catch`. |
| `FIX-15` | P1 | State Management \| UI/FPS \| Error Handling | `TelemetryCollector.kt` | Eliminated start/stop races by isolating per-run state in a local `SamplingState`; caught non-cancellation polling exceptions while rethrowing `CancellationException`; eliminated list/lambda allocation in `unwrapLayerName`; sanitized non-finite `statusJson` metrics; removed duplicate `needsCliFallback` branch. |
| `FIX-16` | P0 | Error Handling \| State Management | `GameDetectorService.kt` | Added `NaN`/non-finite thermal validators (`isThermalReadingValid`/`isThermalThresholdExceeded`); switched `screenWakeSignal.receive()` to `receiveCatching()`; wrapped monitor/watchdog/startup recovery loops with `CancellationException`-safe error guards; added `exitJob` identity guard at grace-period end. |
| `FIX-17` | P0 | State Management \| Error Handling \| Memory Leak | `FloatingOverlayService.kt` | Tracked and serialized overlapping async control/refresh jobs (`refreshLiveControlStateAsync`, `reloadShortcutsAsync`, `loadInitialMappingProfileAsync`, `handlePerfLevelChange`, `handleBypassToggle`, `handleToggleRecord`) and canceled them cleanly on `onDestroy()`; ensured `isCleaningRam = false` resets in `finally`; guarded main-thread and collapse callbacks with `isOverlayInitialized`. |
| `FIX-18` | P0 | State Management \| Error Handling \| UI/FPS | `GameDetectorService.kt`, `TelemetryCollector.kt` | Fixed multi-line root `dumpsys` truncation that dropped `mFocusedApp`; recovered UsageStats polling across forward clock skew (`computeUsageEventWindowStart`); preserved `manualSessionPackage` as active game focus; replaced invalid `\Q...\E` regex escaping with POSIX ERE `buildPosixEreSurfacePattern`; reset `lastFrameCount`/`lastSampleTimeMs` on game switch. |
| `FIX-19` | P0 | State Management \| Error Handling | `FloatingOverlayService.kt`, `JsonProfileManager.kt` | Serialized all `JsonProfileManager` operations with `mappingOpMutex` and added atomic `updateProfileNodesInStore`/`saveNodesToProfile` saves; canceled stale hardware control jobs (`handleRefreshRateChange`, `handleGyroLockToggle`, `handleDndToggle`); bound service coroutines to `applicationContext` and preserved `CancellationException`. |
| `FIX-20` | P1 | Error Handling | `BootReceiver.kt` | Wrapped `UserManager` unlock checks and `startForegroundService` calls inside defensive `try/catch` blocks. |
| `FIX-21` | P0 | Error Handling \| State Management \| Memory Leak | `GameDetectorService.kt` | Replaced blind-sensor counter resets with fail-closed `ThermalSafetyTracker` (trips after 2 consecutive hot readings or 3 consecutive invalid/blind sensor readings); stored and cleared `orientationHandler` callbacks on destroy; wrapped `stopService` in `stopOverlayServiceSafely`. |
| `FIX-22` | P1 | State Management \| Memory Leak \| Error Handling | `FloatingOverlayService.kt` | Deferred `markTuningApplied()` in `handleBypassToggle` until after `actualActive` confirmation and reconciled toggle UI state on errors; passed `applicationContext` to `TelemetryCollector`, `setMediaMuted`, and `setVolumeFraction`; sanitized slider flows (`handleBrightnessChange`, `handleVolumeChange`) for `isFinite()` and valid bounds. |

#### 4. Virtual Touch Mapping, Uinput Injector & Macro Engine (`FIX-23` .. `FIX-30`)

| ID | Priority | Category | Files | Summary |
| :--- | :--- | :--- | :--- | :--- |
| `FIX-23` | P0 | Memory Leak \| Error Handling | `UinputTouchInjector.kt`, `TouchEngine.kt` | Guaranteed stream cleanup (`stdoutReader`, `daemonWriter`, process pipes) across drain thread, `prepare()` timeouts, `shutdown()`, broken pipes, and `destroyLocked()` with bounded non-blocking stderr drain; filtered `NaN`/`Infinity` and `panelW <= 1` in coordinate transforms. |
| `FIX-24` | P1 | Error Handling \| Performance | `MacroScriptParser.kt`, `JsonProfileManager.kt` | Precompiled `WHITESPACE_REGEX` and `UNSAFE_FILENAME_REGEX`; rejected non-finite coordinates in `MacroScriptParser` and sanitized non-finite floats / handled `JSONException` safely in `JsonProfileManager`. |
| `FIX-25` | P1 | Memory Leak \| Error Handling \| UI/FPS | `TouchOverlayManager.kt`, `MappingInspectorView.kt`, `FloatingOverlayService.kt` | Cleared listeners, drafts, and active mode state in `TouchOverlayManager.destroy()`; rolled back `attachEditCanvasWindow()` references and `isEditingMode` when `addView` fails; guarded `screenW == 0` in `attachMovableNodeInspector()`; sanitized picker coords and non-finite opacity; pruned `macroVisualCache` on node deletion; removed `resetClearRunnable` callbacks on toolbar detach; cached gesture exclusion rects. |
| `FIX-26` | P1 | State Management \| Error Handling | `TouchEngine.kt` | Added `AtomicBoolean isDestroyed` with idempotent `destroy()` and post-destroy guards on `prepareAsync`/`pauseInjection`/`onTriggerTouch`/`cancelAll`; checked nested loops recursively in `hasImmediateHoldLoop`; cleared `heldFlags`/`orderIndices` on destroy; bounded swipe steps (`4..500`). |
| `FIX-27` | P1 | Memory Leak \| Error Handling \| State Management | `UinputTouchInjector.kt`, `MappingModels.kt`, `JsonProfileManager.kt` | Unregistered `DisplayListener` when pipe writes fail; preserved thread interrupt flag on `InterruptedException`; prevented `Int.MAX_VALUE` overflow via `parseReadyDimensionsOrNull`; guarded empty mapping profile lists and blank profile IDs (`activeProfile()`, `deleteProfile()`, JSON deserialization). |
| `FIX-28` | P1 | Error Handling \| Safety | `MacroScriptParser.kt` | Enforced script resource caps (`MAX_SCRIPT_LINES = 500`, `MAX_LOOP_COUNT = 1000`). |
| `FIX-29` | P0 | Memory Leak \| State Management \| Error Handling | `TouchEngine.kt` | Guaranteed virtual slot release via `try/finally` even when `TouchInjector` throws (`releaseSlotPairAsync`, `launchRemapTargetDown`), freed overwritten remap slot pairs, capped `macroProgramCache` (`MAX_MACRO_CACHE_ENTRIES = 64`), and clamped `MacroOp.Delay`/`Slide` durations. |
| `FIX-30` | P0 | Memory Leak \| State Management \| Error Handling | `UinputTouchInjector.kt`, `MacroScriptParser.kt` | Converted `UinputTouchInjector.prepare()` readiness wait (`readReadyLineWithTimeout`) to monotonic `System.nanoTime()` with immediate EOF exit, full `catch` and `cleanupDeadDaemonLocked()` cleanup (`DisplayListener`, `mainHandler`), and API 29 display metrics guard; updated `MacroScriptParser` to lazy `lineSequence().take(MAX_SCRIPT_LINES + 1)`. |

#### 5. Dashboard UI, Sidebar Tools & Theme Safety (`FIX-31` .. `FIX-35`)

| ID | Priority | Category | Files | Summary |
| :--- | :--- | :--- | :--- | :--- |
| `FIX-31` | P1 | State Management \| Error Handling | `DashboardStateHolder.kt`, `DashboardDialogs.kt` | Canceled stale overlapping refresh/telemetry/shield/profile/launch/save jobs; merged `refreshTouchProfiles` safely; sanitized mini telemetry `isFinite()` values; rolled back tuning cleanly if `launchGame()` intent fails; prevented out-of-order writes in `SidebarShortcutsDialog`/`AddGameDialog`. |
| `FIX-32` | P1 | State Management \| Error Handling \| UI/FPS | `AppIconView.kt`, `AdvancedGameProfileDialog.kt`, `GamesTab.kt`, `PowerController.kt`, `RustEngineBridge.kt`, `GameConfigManager.kt`, `SidebarPrimitives.kt`, `SidebarToolsController.kt`, `TelemetryAndBackgroundController.kt` | Propagated `CancellationException` and prevented stale bitmap assignments in `AppIconView`; reset dialog `remember` state on `app.packageName` changes; cached `GamesTab` `PathEffect`; sanitized `NaN`/`Infinity` inputs before `coerceIn`; synchronized `startScreenRecord`/`stopScreenRecord`; streamed `/proc/meminfo` without full-file list or per-call regex allocations. |
| `FIX-33` | P1 | State Management \| Error Handling \| Memory Leak | `GameConfigManager.kt`, `DashboardStateHolder.kt`, `DashboardDialogs.kt`, `HardwareTuningTab.kt`, `TouchTuningControls.kt`, `TouchOverlayManager.kt`, `MappingInspectorView.kt`, `SidebarPrimitives.kt` | Protected non-Supervisor `DashboardStateHolder` scope via `launchGuarded` and guarded `toggleGlobalHud`; synchronized `GameConfigManager` enabled-game updates (`enabledGamesLock`, `setEnabledPackages`); serialized `HardwareTuningTab` IO jobs with `applicationContext`; hardened sliders and mapping editors (`safeNormToPx`, `computeSliderValue`, `isFinite()`, `ACTION_CANCEL` drag reset, `macroVisualCache` pruning). |
| `FIX-34` | P1 | Error Handling \| Memory Leak \| UI/FPS | `AppIconView.kt`, `SidebarToolsController.kt` | Used `applicationContext` for `AppIconView.loadOrGet`, rejected `bitmap == null`/recycled/zero-dimension `BitmapDrawable`, sized intrinsicless drawables cleanly via `computeCappedIconDimensions`, and restored `prevBounds` in `try/finally`; verified non-empty `screencap -s` output (+ empty-file cleanup), added `pkill -TERM` escalation when stopping `screenrecord`, and validated `am start` output via `hasAmStartSucceeded`. |
| `FIX-35` | P1 | Error Handling \| Memory Leak \| State Management | `ThemeManager.kt`, `Theme.kt`, `MainActivity.kt`, `DashboardScreen.kt` | Guarded `dynamicDarkColorScheme(context)` against OEM resource crashes with preset fallback; keyed `GameBoosterTheme` `remember(colorMode, context)`; gated `MainActivity.onResume` startup monitor with `!GameDetectorService.isRunning`; passed `applicationContext` to `AndroidDashboardDataSource` and `HardwareTuningTab`. |

---

### Verification (`v1.2.0`)

- **Rust Static Analysis & Tests:**
  - `cargo clippy --all-targets -- -D warnings`: `EXIT 0`
  - `cargo clippy --target aarch64-linux-android --lib --bin gamespace_cli -- -D warnings`: `EXIT 0`
  - `cargo test`: **31 passed; 0 failed** (`8` unit tests + `23` integration tests)
- **Android Build, Lint & Unit Tests:**
  - `.\gradlew.bat testDebugUnitTest --rerun-tasks`: **73 passed; 0 failed; 0 skipped** across **13** test suites
  - `.\gradlew.bat lintDebug`: `EXIT 0`
  - Rebuilt ARM64 native libraries: `libgamespace_agate.so` (`491,144` bytes) & `libgamespace_cli.so` (`544,968` bytes)
- **Physical Device Verification (`Xiaomi 11T / agate`, verified prior to version bump):**
  - End-to-end validation of Rust CLI/kernel subsystems (`status --json`, `reconcile 0`, `charge-stop on/off`, `apply-json` + `restore`, `uinput-daemon`), Dashboard tabs, hardware 400 Hz Gyro Lock (`413 Hz` active → `0 Hz` released), `FloatingOverlayService` + `DualSidebarOverlay` live telemetry, stock baseline restore, and 0 crashes/ANRs in logcat.

---

## [v1.1.0] - 2026-12-06

**Version:** `1.1.0-rust-agate` (`versionCode = 2`)

- Propagated custom battery protection floor (`10–50%`) and battery thermal cutoff (`45–55°C`) across `apply-json`, `charge-stop`, and JNI `nativeTickSafetyMonitor`, with auto-disengage of `input_suspend` on activation refusal.
- Honored `fpsgo_off` in Balanced mode, Eco baseline restore + refresh rate support, `__UNSET__` display refresh rate sentinel preservation, strict CLI argv watchdog matching, and `uinput` physical slot release without dropping virtual slots.
- Added kernel-level `/dev/uinput` multi-touch mapping, multi-profile JSON mapping store, macro parser, Material 3 UI migration, `BootReceiver`, session-scoped 400 Hz gyroscope lock, and root foreground fallback polling.

---

## [v1.0.0] - 2026-11-24

**Version:** `1.0.0` (`versionCode = 1`, initial tagged hardware-verified release; historical tag tracked Rust source and prebuilt `app-releses.apk` without `app/` source)

- Initial public release of the 100% Rust hardware optimization, sysfs/devfreq tuning, thermal/charge-stop safety guard, detached watchdog daemon, and Kotlin Jetpack Compose dashboard verified on physical Xiaomi 11T (`agate`).
