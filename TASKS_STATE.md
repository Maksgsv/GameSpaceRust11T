# TASKS_STATE.md — Status Estafet Nightly Auto-Improve Relay

File ini adalah papan status estafet bersama untuk siklus **Nightly Autonomous Auto-Improve Relay** pada jendela aktif **00:00–06:00 WIB** (1 jadwal harian mulai **00:00 WIB**, **hard stop 06:00 WIB**, mendukung lanjutan otomatis & `/lanjut-build`) pada branch `auto-improve/nightly`.
Baca dan patuhi seluruh aturan pada [GEMINI.md](./GEMINI.md) sebelum memodifikasi kode atau mengubah status di file ini.

---

## METADATA SESI

- **Tanggal Sesi:** 2026-12-07
- **Branch Aktif:** `auto-improve/nightly`
- **Status Sesi:** `COMPLETED` (Wave 1–6 selesai 35/35 [DONE], 0 [SKIPPED]; Final Gate 6/6 EXIT 0)
- **Agen Terakhir:** Nightly Autonomous (Orchestrator Neon)
- **Commit Terakhir:** `45b42c7 fix(nightly): guard ThemeManager dynamic color crashes, MainActivity resume start, and DashboardScreen appContext`

---

## LEGENDA & ATURAN ANTREAN

- `[TODO]` : Item hasil audit yang siap dikerjakan.
- `[IN_PROGRESS]` : Item yang **sedang** dikerjakan saat ini (**maksimal 1 item** dalam 1 waktu).
- `[DONE]` : Perbaikan selesai, lolos verifikasi penuh (`GEMINI.md`), dan sudah di-commit secara atomik.
- `[SKIPPED]` : Gagal verifikasi 3x; kode percobaan sudah di-rollback (`git checkout -- .`) dan alasan teknis dicatat.

**Aturan Pengisian oleh Agent 1:**
1. Saat memulai malam baru, bersihkan antrean sesi malam sebelumnya dan isi **maksimal 6 item prioritas** (`N-01` s.d. `N-06`).
2. Urutkan dari prioritas paling kritis (`P0` → `P1` → `P2`).
3. Jangan mengerjakan item tanpa mengubah statusnya menjadi `[IN_PROGRESS]` terlebih dahulu.

---

## ANTREAN TUGAS MALAM INI

### [DONE] N-01 — Guard FloatingOverlayService initialization & overlay attach failures
- **Prioritas:** P0
- **Kategori:** Memory Leak | Error Handling
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/service/FloatingOverlayService.kt`
- **Temuan & Rencana Perbaikan:** `onCreate()` dapat keluar lebih awal saat izin `SYSTEM_ALERT_WINDOW` belum ada sehingga `lateinit` property belum diinisialisasi namun `onStartCommand`/`onConfigurationChanged`/helper dapat mengaksesnya. Selain itu `attachDualPanelWindow()` gagal melepas `ComposeView` saat `windowManager.addView` gagal dan meninggalkan `edgeHandleView` tersembunyi, serta korutin cleanup `onDestroy()` tidak menangkis exception non-pembatalan. Ditambahkan guard `isOverlayInitialized`, ubah `attachDualPanelWindow()` mengembalikan `Boolean` dengan cleanup `disposeComposition()` bila gagal, fallback `expandSidebar()`, serta pengamanan `CancellationException` dan `Exception` pada cleanup `onDestroy()`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): guard FloatingOverlayService init lifecycle and overlay attach failures` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-02 — Serialize GameDetectorService session transitions & harden watchdog
- **Prioritas:** P0
- **Kategori:** State Management
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/service/GameDetectorService.kt`, `app/src/test/java/com/agate/gamebooster/service/GameDetectorSessionTest.kt`
- **Temuan & Rencana Perbaikan:** `startGameSession()`, `attachPreTunedSession()`, dan `stopGameSession()` berjalan pada korutin tanpa mutex serialisasi sehingga transisi cepat keluar/masuk game dapat membuat `restoreDefaultMode()` berpacu dengan `applyExtremeMode()`. Selain itu `isThermalBypassTripped`/`consecutiveHotReadings` belum `@Volatile`, loop watchdog belum mengecek `isActive`, `notify()` belum menangkis `SecurityException`, dan cleanup `onDestroy()` belum dibungkus `try/catch`. Ditambahkan `SessionTransitionCoordinator` berbasis `Mutex`, proteksi `SecurityException`/`CancellationException`, `@Volatile` state thermal, dan 3 unit test di `GameDetectorSessionTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): serialize GameDetectorService session transitions and harden watchdog` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-03 — Close uinput pipe streams reliably & guard NaN touch coordinates
- **Prioritas:** P0
- **Kategori:** Memory Leak | Error Handling
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/mapping/UinputTouchInjector.kt`, `app/src/main/java/com/agate/gamebooster/mapping/TouchEngine.kt`, `app/src/test/java/com/agate/gamebooster/mapping/UinputCoordMappingTest.kt`, `app/src/test/java/com/agate/gamebooster/mapping/TouchEngineTest.kt`
- **Temuan & Rencana Perbaikan:** `UinputTouchInjector` dapat membocorkan `stdoutReader`, `daemonWriter`, dan pipe stream proses ketika startup timeout, error stderr, broken pipe, atau `shutdown()` gagal menulis. Selain itu `screenToRawPanelCoords`, `clampPx`, dan `toScreenPx` belum menyaring `NaN`/`Infinity` dan `panelW <= 1`. Seluruh stream sekarang ditutup aman pada drain thread, timeout `prepare()`, `shutdown()`, broken pipe, serta `destroyLocked()`, pembacaan stderr dibuat non-blocking terbatas, koordinat non-finite disanitasi di `UinputTouchInjector` & `TouchEngine`, dan unit test baru ditambahkan.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): close uinput pipe streams reliably and guard NaN touch coords` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-04 — Reject non-finite thermal readings & remove uinput hot-path allocation
- **Prioritas:** P1
- **Kategori:** Error Handling | UI/FPS
- **Stack:** Both
- **Target File:** `src/kernel/io.rs`, `src/kernel/mod.rs`, `src/jni/bridge.rs`, `src/kernel/uinput.rs`, `tests/kernel_tests.rs`
- **Temuan & Rencana Perbaikan:** `parse_thermal_zone_temp_c` dan `parse_battery_temp_c` masih meloloskan `NaN`/`inf`, `nativeReadTelemetry` tidak memfilter `is_finite()`, `read_gpu_load_pct()` bisa mengembalikan `None` saat `gpu_loading == 0`, dan `SlotMultiplexer::select_unified_slot` mengalokasikan `Box<dyn Iterator>` di hot path. Parser & JNI kini menolak/memfilter nilai non-finite, `read_gpu_load_pct()` mengembalikan `Some(0)`/`min(100)`, `select_unified_slot` memakai loop stack-only, dan ditambah test `test_non_finite_temp_strings_rejected_fail_closed`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): reject non-finite thermal readings and remove uinput hot-path alloc` | 6 perintah Rust (`clippy` host+ARM64, 20/20 `cargo test`) & Android (`testDebugUnitTest`, `lintDebug`, `assembleDebug`) -> EXIT 0

### [DONE] N-05 — Reject non-finite floats & precompile regex in MacroScriptParser and JsonProfileManager
- **Prioritas:** P1
- **Kategori:** Error Handling | UI/FPS
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/mapping/MacroScriptParser.kt`, `app/src/main/java/com/agate/gamebooster/mapping/JsonProfileManager.kt`, `app/src/test/java/com/agate/gamebooster/mapping/MacroScriptParserTest.kt`, `app/src/test/java/com/agate/gamebooster/mapping/JsonProfileSerializationTest.kt`
- **Temuan & Rencana Perbaikan:** `MacroScriptParser` mengalokasikan `Regex("\\s+")` per baris dan menerima `NaN`/`Infinity` lewat `toFloatOrNull()`; `JsonProfileManager` mengalokasikan regex per akses file dan dapat melempar `JSONException` atau meloloskan `NaN` saat serialize/deserialize. Regex kini di-precompile (`WHITESPACE_REGEX`, `UNSAFE_FILENAME_REGEX`), koordinat non-finite ditolak di `MacroScriptParser` dan disanitasi di `JsonProfileManager`, serta ditambah unit test di kedua file test.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): reject non-finite floats in macro parser and JSON profile store` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-06 — Fix TelemetryCollector start/stop race & harden polling loop
- **Prioritas:** P1
- **Kategori:** State Management | UI/FPS | Error Handling
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/service/TelemetryCollector.kt`, `app/src/test/java/com/agate/gamebooster/service/TelemetryCollectorTest.kt`
- **Temuan & Rencana Perbaikan:** `stop()` memutasi state internal di main thread saat korutin `Dispatchers.IO` masih bisa berjalan, loop polling tidak menangkis exception non-pembatalan, `unwrapLayerName` mengalokasikan list & lambda setiap pemanggilan, kondisi `needsCliFallback` duplikat, dan nilai `statusJson` non-finite belum disanitasi. State per-sesi kini diisolasi dalam `SamplingState` lokal korutin `start()`, `stop()` hanya membatalkan job, loop sampling menangkis `Exception` non-pembatalan sambil melempar `CancellationException`, `unwrapLayerName` bebas alokasi list, nilai non-finite disanitasi, dan ditambah 4 unit test di `TelemetryCollectorTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): isolate TelemetryCollector per-run state and harden polling loop` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

---

### Wave 2 (Antrean Aktif)

### [DONE] N-07 — Harden Rust power fail-closed safety, atomic state persistence & uinput EINTR/OOM guards
- **Prioritas:** P0
- **Kategori:** Error Handling | State Management
- **Stack:** Rust
- **Target File:** `src/kernel/io.rs`, `src/kernel/power.rs`, `src/kernel/display.rs`, `src/kernel/snapshot.rs`, `src/kernel/touch.rs`, `src/guard/daemon.rs`, `src/kernel/uinput.rs`, `tests/kernel_tests.rs`
- **Temuan & Rencana Perbaikan:** `PowerController::tick_safety_monitor()` gagal fail-closed ketika kapasitas baterai tak terbaca saat charge-stop aktif; penulisan file state (`baseline.json`, `revert_emergency.sh`, `touch_snapshot.json`, `thermal_zones.cache`, `battery_floor.tripped`, `guard.*`, baseline display) memakai `fs::write` non-atomik; `DisplayController::restore_default_refresh_rate()` berhenti dini pada `?`; serta `uinput` daemon memperlakukan `EINTR` sebagai EOF dan membiarkan `stdin_buf` tumbuh tanpa batas. Ditambahkan `write_atomic_secure()` lintas seluruh state writer, `PowerSafetyConfig::sanitized()` + `evaluate_charge_stop_safety()` (fail-closed penuh pada capacity/temp error atau `NaN`), best-effort full restore display tanpa short-circuit, penanganan `EINTR` + `MAX_STDIN_LINE_BYTES` (8192B) di `run_uinput_daemon`, serta 3 test baru di `tests/kernel_tests.rs`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `feccd9a fix(nightly): harden Rust power fail-closed safety, atomic writes, and uinput EINTR` | `cargo clippy --all-targets -- -D warnings`, `cargo clippy --target aarch64-linux-android --lib --bin gamespace_cli -- -D warnings`, `cargo test` (6 + 17 = 23 passed) -> EXIT 0

### [DONE] N-08 — Move startup root binary init off Main thread & harden Activity root callback
- **Prioritas:** P0
- **Kategori:** UI/FPS | Error Handling | State Management
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/kernel/KernelTuner.kt`, `app/src/main/java/com/agate/gamebooster/GameBoosterApp.kt`, `app/src/main/java/com/agate/gamebooster/ui/MainActivity.kt`
- **Temuan & Rencana Perbaikan:** `KernelTuner.setAppContext()` memanggil `RustEngineBridge.ensureBinariesReady()` yang menjalankan I/O JNI + root shell blocking di Main thread saat startup `GameBoosterApp.onCreate()`. Selain itu callback `requestRootAsync` di `MainActivity` tidak mengecek lifecycle (`!isFinishing && !isDestroyed`) maupun memakai `applicationContext`, dan korutin `onRootAvailable` / `appScope` tidak menjaga `CancellationException`/exception startup. Panggilan `ensureBinariesReady()` dipindah ke `appScope.launch(Dispatchers.IO)` setelah root diperoleh di `GameBoosterApp`, `setAppContext()` hanya caching context, serta callback & korutin `MainActivity` dijaga lifecycle dan `CancellationException`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `ff82d39 fix(nightly): move startup root binary init off main thread and guard root callback` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-09 — Fix GyroBoostController HandlerThread leak, visibility & post-unlock ghost Hz
- **Prioritas:** P0
- **Kategori:** Memory Leak | State Management
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/kernel/GyroBoostController.kt`, `app/src/test/java/com/agate/gamebooster/kernel/GyroRateEstimatorTest.kt`
- **Temuan & Rencana Perbaikan:** Callback `SensorEventListener` singleton berbagi state `windowStartNs`/`sampleCount` tanpa sinkronisasi terhadap `unregisterListenerLocked()`, sehingga event yang telat datang setelah unlock atau register ulang dapat menimpa `_measuredHz` kembali menjadi nilai lama/ghost Hz, serta `registerListener` belum diproteksi `try/catch` atau pembersihan handler callback saat gagal/unregister. Logika estimasi diisolasi ke `GyroRateEstimator`, `GyroBoostController` kini memakai `@Volatile activeGeneration` + listener per-registrasi dengan proteksi `try/catch` & cleanup `removeCallbacksAndMessages(null)`/`quitSafely()`, serta ditambah 4 unit test di `GyroRateEstimatorTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): prevent GyroBoostController HandlerThread leak and stale post-unlock Hz` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-10 — Serialize DashboardStateHolder concurrent refreshes & harden launch/dialog state
- **Prioritas:** P1
- **Kategori:** State Management | Error Handling
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/ui/screens/dashboard/DashboardStateHolder.kt`, `app/src/main/java/com/agate/gamebooster/ui/screens/dashboard/DashboardDialogs.kt`, `app/src/test/java/com/agate/gamebooster/ui/screens/dashboard/DashboardStateHolderTest.kt`
- **Temuan & Rencana Perbaikan:** `refreshLibrary()`, `readMiniTelemetry()`, `toggleTelemetryShield()`, dan `refreshTouchProfiles()` dapat berjalan tumpang tindih dan menimpa UI state secara out-of-order; `auditTelemetry`/`cleanBackgroundApps` tidak menangkap exception non-pembatalan sehingga flag loading tersangkut atau scope crash; `launchGame()` dapat double-tap dan melempar exception ke UI jika launch intent gagal; serta `SidebarShortcutsDialog`/`AddGameDialog` bisa menulis/menimpa state secara out-of-order. Ditambahkan pembatalan job stale (`refreshLibraryJob`, `miniTelemetryJob`, `telemetryShieldJob`, `touchProfilesJob`, `launchJob`, `saveJob`), merge aman `refreshTouchProfiles`, sanitasi `isFinite()` mini telemetry, rollback tuning aman di `launchGame()`, recovery exception non-pembatalan, serta 4 unit test baru di `DashboardStateHolderTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): serialize DashboardStateHolder refreshes and harden launch/dialog state` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-11 — Fix TouchOverlayManager & MappingEditorUi leaks, attach rollback & zero-screen guard
- **Prioritas:** P1
- **Kategori:** Memory Leak | Error Handling | UI/FPS
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/mapping/TouchOverlayManager.kt`, `app/src/main/java/com/agate/gamebooster/mapping/MappingInspectorView.kt`, `app/src/main/java/com/agate/gamebooster/service/FloatingOverlayService.kt`
- **Temuan & Rencana Perbaikan:** `TouchOverlayManager.destroy()` meninggalkan `listener`, `liveMacroDrafts`, dan state mode aktif; kegagalan `windowManager.addView` di `attachEditCanvasWindow()` menyisakan referensi `connectionCanvas`/`editToolbar`/`inspectorView` dan state `isEditingMode = true`; `attachMovableNodeInspector()` bisa melempar `IllegalArgumentException` saat `screenW == 0`; `macroVisualCache` tidak memangkas entry node terhapus dan `opacity` non-finite belum dijaga; `MappingInspectorView` tidak melepas `resetClearRunnable` saat toolbar detach; dan `FloatingOverlayService` mengalokasikan `listOf(Rect(...))` tiap layout pass. Seluruh state & listener kini di-clear pada `destroy()` & gagal attach, koordinat picker & opacity non-finite disanitasi, `macroVisualCache` dipangkas saat node dihapus, toolbar melepas callback saat detach, serta gesture exclusion rect di-cache.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): fix TouchOverlayManager leaks, attach rollback, and toolbar callback cleanup` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-12 — Fix AppIconView stale icon / cancellation, NaN guards & UI/IO hot-path allocs
- **Prioritas:** P1
- **Kategori:** State Management | Error Handling | UI/FPS
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/ui/components/AppIconView.kt`, `app/src/main/java/com/agate/gamebooster/ui/screens/dashboard/AdvancedGameProfileDialog.kt`, `app/src/main/java/com/agate/gamebooster/ui/screens/dashboard/GamesTab.kt`, `app/src/main/java/com/agate/gamebooster/kernel/PowerController.kt`, `app/src/main/java/com/agate/gamebooster/kernel/RustEngineBridge.kt`, `app/src/main/java/com/agate/gamebooster/model/GameConfigManager.kt`, `app/src/main/java/com/agate/gamebooster/ui/screens/sidebar/SidebarPrimitives.kt`, `app/src/main/java/com/agate/gamebooster/kernel/SidebarToolsController.kt`, `app/src/main/java/com/agate/gamebooster/kernel/TelemetryAndBackgroundController.kt`, `app/src/test/java/com/agate/gamebooster/kernel/SafetySanitizationTest.kt`
- **Temuan & Rencana Perbaikan:** `AppIconView` menelan `CancellationException` di `loadOrGet` dan menyimpan bitmap lama saat `packageName`/`drawable` berubah; `AdvancedGameProfileDialog` tidak me-reset `remember` state saat `app.packageName` berganti; `GamesTab` mengalokasikan `PathEffect` berulang di `drawBehind`; nilai `Float.NaN`/`Infinity` dapat menembus `coerceIn` pada `PowerController`, `RustEngineBridge`, `GameConfigManager`, `SidebarPrimitives`, dan `SidebarToolsController`; `startScreenRecord`/`stopScreenRecord` belum tersinkronisasi; dan `TelemetryAndBackgroundController.getAvailableRamMb()` membaca seluruh `/proc/meminfo` ke list serta mengkompilasi regex setiap panggilan. Semua diperbaiki lengkap beserta `SafetySanitizationTest` (3 test baru).
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): fix AppIconView stale icon/cancellation, NaN guards, and hot-path allocs` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

---

### Wave 3 (Antrean Aktif)

### [DONE] N-13 — Track charge-stop restore errors, preserve dirty flag & remove uinput write_raw_events Vec alloc
- **Prioritas:** P0
- **Kategori:** Error Handling | UI/FPS | State Management
- **Stack:** Rust
- **Target File:** `src/kernel/mod.rs`, `src/kernel/uinput.rs`, `tests/kernel_tests.rs`
- **Temuan & Rencana Perbaikan:** `KernelManager::restore_default_mode()` mengabaikan error `disable_charge_stop()` dan tetap menghapus `tuning.active` walau langkah restore gagal; `mark_tuning_active` belum memakai `write_atomic_secure`; `try_acquire_grab` tidak membatasi iterasi drain; serta `write_raw_events` mengalokasikan `Vec<InputEvent>` di tiap frame sentuhan. Kini error `disable_charge_stop()` dilacak, `tuning.active` hanya dihapus jika `first_err.is_none()`, `write_atomic_secure` dipakai, grab drain dibatasi max 64 baca, `write_raw_events` memakai buffer stack `[InputEvent; 64]` untuk frame normal `<= 64` event, serta 2 test baru ditambahkan ke `tests/kernel_tests.rs`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): track charge-stop restore errors and eliminate uinput write_raw_events alloc` | `cargo clippy --all-targets -- -D warnings`, `cargo clippy --target aarch64-linux-android --lib --bin gamespace_cli -- -D warnings`, `cargo test` (6 + 19 = 25 passed) -> EXIT 0

### [DONE] N-14 — Harden GameDetectorService thermal NaN guard, monitor/watchdog loops & exitJob race
- **Prioritas:** P0
- **Kategori:** Error Handling | State Management
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/service/GameDetectorService.kt`, `app/src/test/java/com/agate/gamebooster/service/GameDetectorSessionTest.kt`
- **Temuan & Rencana Perbaikan:** `screenWakeSignal.receive()` bisa melempar `ClosedReceiveChannelException` saat `onDestroy()`, loop monitor & watchdog belum menangkap exception non-pembatalan, `recoverOrReconcileStartup()` belum diproteksi exception, perbandingan suhu thermal di watchdog belum mengecek `isFinite()`, dan `exitJob = null` pada akhir grace period dapat menimpa `exitJob` baru. Ditambahkan `isThermalReadingValid`/`isThermalThresholdExceeded`, `receiveCatching()`, proteksi `CancellationException`-safe di loop/startup/watchdog, guard identitas `exitJob`, serta unit test `thermalReadingValidatorsRejectNonFiniteAndEnforceThresholds`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): harden GameDetectorService thermal NaN guard, monitor loop, and exitJob` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-15 — Serialize FloatingOverlayService async jobs, prevent stuck RAM cleaner & harden post-destroy guards
- **Prioritas:** P0
- **Kategori:** State Management | Error Handling | Memory Leak
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/service/FloatingOverlayService.kt`
- **Temuan & Rencana Perbaikan:** `refreshLiveControlStateAsync`, `reloadShortcutsAsync`, `loadInitialMappingProfileAsync`, `handlePerfLevelChange`, `handleBypassToggle`, dan `handleToggleRecord` belum men-cancel/menjaga job paralel yang tumpang tindih maupun membersihkan job di `onDestroy()`, `handleCleanRam()` tidak mereset `isCleaningRam = false` saat terjadi exception, dan sejumlah `withContext(Dispatchers.Main)` / `collapseSidebar` belum mengecek `isOverlayInitialized`. Keenam job kini dilacak & dibatalkan bersih di `onDestroy()`, `handleCleanRam()` aman dari stuck loading flag, serta seluruh callback main/collapse dijaga `isOverlayInitialized`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): serialize FloatingOverlayService jobs, fix stuck RAM clean, and add destroy guards` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-16 — Guard TouchEngine post-destroy calls, nested hold loops & swipe step bounds
- **Prioritas:** P1
- **Kategori:** State Management | Error Handling
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/mapping/TouchEngine.kt`, `app/src/test/java/com/agate/gamebooster/mapping/TouchEngineTest.kt`
- **Temuan & Rencana Perbaikan:** `TouchEngine` tidak memiliki flag `isDestroyed` sehingga `prepareAsync`/`pauseInjection`/`onTriggerTouch`/`cancelAll` setelah `destroy()` tetap bisa menjadwalkan job atau menyentuh injector yang sudah mati; `hasImmediateHoldLoop` hanya memeriksa level teratas tanpa rekursi ke loop bersarang; `destroy()` tidak membersihkan `heldFlags`/`orderIndices`; dan `executeRawSwipeOnSlot` belum membatasi batas atas `steps`. Ditambahkan `AtomicBoolean isDestroyed` + idempoten `destroy()`, rekursi `hasImmediateHoldLoop`, cleanup `heldFlags`/`orderIndices`, batas `steps.coerceIn(4, 500)`, serta 2 unit test baru di `TouchEngineTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): guard TouchEngine post-destroy calls, nested hold loops, and swipe steps` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-17 — Fix UinputTouchInjector listener leak/overflow & empty profile/ID guards
- **Prioritas:** P1
- **Kategori:** Memory Leak | Error Handling | State Management
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/mapping/UinputTouchInjector.kt`, `app/src/main/java/com/agate/gamebooster/mapping/MappingModels.kt`, `app/src/main/java/com/agate/gamebooster/mapping/JsonProfileManager.kt`, `app/src/test/java/com/agate/gamebooster/mapping/JsonProfileSerializationTest.kt`, `app/src/test/java/com/agate/gamebooster/mapping/UinputCoordMappingTest.kt`
- **Temuan & Rencana Perbaikan:** `UinputTouchInjector.sendLine()` tidak melepas `DisplayListener` saat pipe daemon mati; `prepare()`/`destroyLocked()` menelan status `InterruptedException`; `parseReadyDimensions` rentan integer overflow jika nilai `Int.MAX_VALUE`; `GameMappingStore.activeProfile()` memanggil `.first()` pada list kosong; `deleteProfile()` tidak mengecek `remaining.isEmpty()`; dan JSON dengan `"id": ""` meloloskan ID kosong. Perbaiki seluruh guard beserta `parseReadyDimensionsOrNull` dan unit test baru di kedua kelas test.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): fix UinputTouchInjector listener leak/overflow and empty profile/ID guards` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-18 — Fix UsageMonitorHelper failed-root retry debounce & cap MacroScriptParser loop/line bounds
- **Prioritas:** P1
- **Kategori:** Error Handling | State Management
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/root/UsageMonitorHelper.kt`, `app/src/main/java/com/agate/gamebooster/mapping/MacroScriptParser.kt`, `app/src/test/java/com/agate/gamebooster/mapping/MacroScriptParserTest.kt`
- **Temuan & Rencana Perbaikan:** `UsageMonitorHelper.ensurePermissionsAndCleanLegacy()` tetap menyetel timestamp debounce `60 detik` meski root belum tersedia atau eksekusi shell gagal sehingga pemanggilan berikutnya terblokir; serta `MacroScriptParser.parse()` menerima jumlah baris tak terbatas dan `loop <count>` sangat besar tanpa batas wajar. Hanya perbarui debounce saat root aktif & eksekusi sukses, batasi `MAX_SCRIPT_LINES = 500` & `MAX_LOOP_COUNT = 1000`, serta tambah unit test di `MacroScriptParserTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): fix UsageMonitorHelper retry debounce and cap MacroScriptParser bounds` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### Wave 4 (Antrean Aktif)

### [DONE] N-19 — Harden Rust WatchdogDaemon heartbeat/PID safety, CLI restore snapshot ordering & TouchController snapshot retention
- **Prioritas:** P0
- **Kategori:** Error Handling | State Management
- **Stack:** Rust
- **Target File:** `src/guard/daemon.rs`, `src/bin/cli.rs`, `src/kernel/touch.rs`, `src/kernel/mod.rs`, `tests/kernel_tests.rs`
- **Temuan & Rencana Perbaikan:** `WatchdogDaemon::new` tidak menyaring `app_pid <= 1`, `run()` menyisakan `guard.heartbeat` saat keluar bersih via `guard.stop`, dan `heartbeat_age_secs` dapat langsung men-trip bila ada heartbeat sesi lama (`last_beat < started_mono`). Selain itu subcommand `restore` pada `fpsgo`/`ppm`/`uclamp` di `cli.rs` memanggil `ensure_snapshot()` sebelum restore, `uinput-daemon` menerima dimensi `<= 0`, `TouchController::restore_stock()` menghapus `touch_snapshot.json` meski ioctl gagal, dan `KernelManager::with_state_dir()` tidak meneruskan `state_dir` ke `TouchController`. Seluruhnya diperbaiki beserta `evaluate_heartbeat_age_secs` dan 2 unit test baru di `tests/kernel_tests.rs`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): harden Rust watchdog heartbeat/PID, CLI restore snapshot, and touch snapshot retention` | `cargo clippy --all-targets -- -D warnings`, `cargo clippy --target aarch64-linux-android --lib --bin gamespace_cli -- -D warnings`, `cargo test` (6 + 21 = 27 passed) -> EXIT 0

### [DONE] N-20 — Enforce fail-closed charge-stop safety in PowerController & verify guard PID before root kill in RustEngineBridge
- **Prioritas:** P0
- **Kategori:** Error Handling | State Management
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/kernel/PowerController.kt`, `app/src/main/java/com/agate/gamebooster/kernel/RustEngineBridge.kt`, `app/src/main/java/com/agate/gamebooster/kernel/KernelTuner.kt`, `app/src/test/java/com/agate/gamebooster/kernel/SafetySanitizationTest.kt`
- **Temuan & Rencana Perbaikan:** `PowerController.checkAndEnforceFloor()` hanya mengecek `batNative in 0..100` pada jalur JNI tanpa memastikan `batTempNative` valid, serta jalur CLI fallback tidak fail-closed saat kapasitas atau suhu baterai tak terbaca ketika `chargeStop == true`. `RustEngineBridge.startGuardDaemon()` membunuh `OLD_PID` dari `guard.pid` secara buta tanpa verifikasi cmdline proses, dan `KernelTuner.applyExtremeMode()` memanggil `markTuningApplied()` sebelum `apply-json` berhasil serta belum menyaring refresh rate selain 60/90/120. Ditambahkan `shouldTripChargeStopFailClosed`, `buildStopOldGuardPidSnippet`, sanitasi refresh rate, dan 2 unit test baru di `SafetySanitizationTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): enforce fail-closed PowerController safety and verified guard PID kill` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-21 — Fix GameDetectorService multi-line `dumpsys` truncation & clock-skew freeze, and fix TelemetryCollector POSIX ERE regex + cross-game FPS state reset
- **Prioritas:** P0
- **Kategori:** State Management | Error Handling | UI/FPS
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/service/GameDetectorService.kt`, `app/src/main/java/com/agate/gamebooster/service/TelemetryCollector.kt`, `app/src/test/java/com/agate/gamebooster/service/GameDetectorParserTest.kt`, `app/src/test/java/com/agate/gamebooster/service/TelemetryCollectorTest.kt`
- **Temuan & Rencana Perbaikan:** `getForegroundWindowStateViaRoot()` memakai `readCommand()` yang memotong baris `mFocusedApp` di bawah `mCurrentFocus`, `queryLatestForegroundEvent()` membeku jika `lastEventTimestampMs > now` (clock skew), `handleForegroundTransition()` bisa menganggap `manualSessionPackage` bukan game, dan `TelemetryCollector` memakai `Regex.escape(pkg)` (`\Q...\E`) yang tidak valid di `grep -E` POSIX ERE serta tidak me-reset `lastFrameCount`/`lastSampleTimeMs` saat berpindah game. Seluruhnya diperbaiki beserta `computeUsageEventWindowStart`, `buildPosixEreSurfacePattern`, dan unit test baru di `GameDetectorParserTest` + `TelemetryCollectorTest`.
- **Status Percobaan:** 2/3
- **Commit & Verifikasi:** `fix(nightly): fix multi-line dumpsys focus read, clock-skew guard, and POSIX ERE FPS pattern` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-22 — Serialize FloatingOverlayService mapping store & hardware control jobs with atomic target-profile save
- **Prioritas:** P0
- **Kategori:** State Management | Error Handling
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/mapping/JsonProfileManager.kt`, `app/src/main/java/com/agate/gamebooster/service/FloatingOverlayService.kt`, `app/src/test/java/com/agate/gamebooster/mapping/JsonProfileSerializationTest.kt`
- **Temuan & Rencana Perbaikan:** Operasi `JsonProfileManager` di `FloatingOverlayService` berjalan tanpa `Mutex` sehingga pergantian profil atau edit/save dapat menimpa profil yang salah, dan `handleSaveMappingProfile()` memecah select + save menjadi dua operasi non-atomik. Selain itu `handleRefreshRateChange`, `handleGyroLockToggle`, dan `handleDndToggle` tidak men-cancel job lama serta beberapa korutin menangkap `Service` sebagai `Context` bukan `applicationContext` dan tidak menangkis `CancellationException`. Ditambahkan `updateProfileNodesInStore`/`saveNodesToProfile`, `mappingOpMutex`, job serialization, guard `applicationContext`, dan unit test baru di `JsonProfileSerializationTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): serialize FloatingOverlayService mapping/control jobs with atomic profile saves` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-23 — Guard DashboardStateHolder non-Supervisor scope, fix AddGameDialog/GameConfigManager lost-update race & TouchTuningControls NaN/drag-stuck bugs
- **Prioritas:** P1
- **Kategori:** State Management | Error Handling
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/model/GameConfigManager.kt`, `app/src/main/java/com/agate/gamebooster/ui/screens/dashboard/DashboardStateHolder.kt`, `app/src/main/java/com/agate/gamebooster/ui/screens/dashboard/DashboardDialogs.kt`, `app/src/main/java/com/agate/gamebooster/ui/screens/dashboard/HardwareTuningTab.kt`, `app/src/main/java/com/agate/gamebooster/ui/components/TouchTuningControls.kt`, `app/src/test/java/com/agate/gamebooster/ui/screens/dashboard/DashboardStateHolderTest.kt`, `app/src/test/java/com/agate/gamebooster/kernel/SafetySanitizationTest.kt`
- **Temuan & Rencana Perbaikan:** `DashboardStateHolder` memakai `rememberCoroutineScope()` non-Supervisor tanpa try/catch di banyak `launch` sehingga exception sementara membunuh scope UI; `AddGameDialog` + `GameConfigManager.setGameEnabled` rentan lost-update saat tap cepat; `HardwareTuningTab` menumpuk IO job tanpa cancel; dan `TouchTuningControls` belum menangkis `NaN` pada `snapToRange` serta bisa macet `isDragging = true`. Ditambahkan `launchGuarded` & guard `toggleGlobalHud`, `enabledGamesLock` + `setEnabledPackages`, serialisasi job & `applicationContext` pada dialog/tab, guard `NaN`/drag pada slider, serta unit test di `DashboardStateHolderTest` & `SafetySanitizationTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): harden DashboardStateHolder scope, AddGameDialog/HardwareTuningTab writes, and slider NaN safety` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-24 — Guard TouchOverlayManager/MappingEditorUi/SidebarSliderRow NaN & cache pruning, and harden BootReceiver
- **Prioritas:** P1
- **Kategori:** Error Handling | Memory Leak | UI/FPS
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/mapping/TouchOverlayManager.kt`, `app/src/main/java/com/agate/gamebooster/mapping/MappingInspectorView.kt`, `app/src/main/java/com/agate/gamebooster/ui/screens/sidebar/SidebarPrimitives.kt`, `app/src/main/java/com/agate/gamebooster/service/BootReceiver.kt`, `app/src/test/java/com/agate/gamebooster/kernel/SafetySanitizationTest.kt`
- **Temuan & Rencana Perbaikan:** `TouchOverlayManager` dan `MappingInspectorView` memanggil `.roundToInt()` pada koordinat/drag delta yang belum disaring `isFinite()`, `macroVisualCache` tidak dibersihkan saat node macro terakhir dihapus, `SidebarSliderRow` belum menjaga `widthPx <= 0` atau `NaN`, dan `BootReceiver.onReceive` belum melindungi `startForegroundService`/`UserManager` dengan `try/catch`. Ditambahkan `safeNormToPx`, pruning `macroVisualCache` di luar cabang macro, guard `isFinite()`/`ACTION_CANCEL`/`safeFinite`, `computeSliderValue`, `try/catch` di `BootReceiver`, serta 2 unit test baru di `SafetySanitizationTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): guard overlay/editor/slider NaN arithmetic, macro cache leak, and BootReceiver` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

---

### Wave 5 (Antrean Aktif)

### [DONE] N-25 — Harden uinput daemon against SYN_DROPPED ghost touches, unbounded phys_frame & fatal read errors
- **Prioritas:** P0
- **Kategori:** Error Handling | State Management | Memory Leak
- **Stack:** Rust
- **Target File:** `src/kernel/uinput.rs`
- **Temuan & Rencana Perbaikan:** `SlotMultiplexer::process_physical_frame()` dan `run_uinput_daemon()` belum menangani `EV_SYN/SYN_DROPPED` maupun membekukan frame hingga `SYN_REPORT` berikutnya, sehingga kehilangan event kernel evdev dapat meninggalkan jari fisik macet (ghost touches). Selain itu `phys_frame` dapat tumbuh tanpa batas jika `SYN_REPORT` tertinggal, `EV_SYN` non-report ikut diteruskan mentah, dan error read fatal (`ENODEV`/`EIO`) pada physical fd hanya diperlakukan seperti break sementara. Ditambahkan penanganan `SYN_DROPPED`, `MAX_PHYS_FRAME_EVENTS`, filter `(EV_SYN, _)`, pemulihan slot fisik aman via `recover_physical_after_syn_dropped`, detaching bersih saat error fatal, serta 2 test baru di `uinput.rs`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): handle evdev SYN_DROPPED, cap phys_frame, and detach on fatal read error` | `cargo clippy --all-targets -- -D warnings`, `cargo clippy --target aarch64-linux-android --lib --bin gamespace_cli -- -D warnings`, `cargo test` (8 + 21 = 29 passed) -> EXIT 0

### [DONE] N-26 — Fix TouchEngine permanent slot leaks on injector exceptions, remap overwrite & macroProgramCache growth
- **Prioritas:** P0
- **Kategori:** Memory Leak | State Management | Error Handling
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/mapping/TouchEngine.kt`, `app/src/test/java/com/agate/gamebooster/mapping/TouchEngineTest.kt`
- **Temuan & Rencana Perbaikan:** `releaseSlotIfCurrent()` dan `MacroOp.MultiClick` `finally` tidak membungkus `freeSlot` dengan `try/finally`, sehingga exception dari `TouchInjector` membuat virtual slot di `slotInUse` bocor permanen. Selain itu overwrite `heldRemapSlots` tidak melepas pasangan lama, `macroProgramCache` tidak dibatasi ukurannya, serta `MacroOp.Delay`/`Slide` tidak memiliki guard durasi defensif. Ditambahkan helper `releaseSlotPairAsync` & `launchRemapTargetDown`, `try/finally` + guard `CancellationException` di seluruh path `injector`, pembatasan cache `MAX_MACRO_CACHE_ENTRIES = 64`, clamp defensif durasi, serta test `freesSlotsWhenInjectorThrowsOnUp` di `TouchEngineTest`.
- **Status Percobaan:** 2/3
- **Commit & Verifikasi:** `fix(nightly): guarantee TouchEngine slot release on injector errors and cap macro cache` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-27 — Harden UinputTouchInjector monotonic timeout, EOF exit, DisplayListener rollback & dead-daemon cleanup
- **Prioritas:** P0
- **Kategori:** Memory Leak | State Management | Error Handling
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/mapping/UinputTouchInjector.kt`, `app/src/test/java/com/agate/gamebooster/mapping/UinputCoordMappingTest.kt`
- **Temuan & Rencana Perbaikan:** `UinputTouchInjector.prepare()` memakai `System.currentTimeMillis()` yang rentan pergeseran jam dinding, tetap polling 15ms saat EOF `readLine() == null`, tidak membatalkan `DisplayListener`/stream writer saat gagal di `catch`, dan `sendLine()` dengan `autoStart=false` membiarkan daemon mati + `DisplayListener` tidak dibersihkan. Ditambahkan `readReadyLineWithTimeout` berbasis `nanoTime()` & stop EOF langsung, `cleanupDeadDaemonLocked()`, rollback penuh di `catch`, pembersihan `mainHandler`, guard API 29 metrics, serta 2 test baru di `UinputCoordMappingTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): harden UinputTouchInjector monotonic timeout, EOF exit, and dead-daemon cleanup` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-28 — Guard GyroBoostController null looper, rollback failed lock requests & clear SensorManager
- **Prioritas:** P1
- **Kategori:** Error Handling | State Management | Memory Leak
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/kernel/GyroBoostController.kt`, `app/src/test/java/com/agate/gamebooster/kernel/GyroRateEstimatorTest.kt`
- **Temuan & Rencana Perbaikan:** `syncHardwareRegistrationLocked()` langsung memanggil `Handler(thread.looper)` tanpa null-check `looper`, `setManualLock`/`startGameSession`/`setGameSessionLock` menyimpan flag aktif meski registrasi sensor gagal sehingga status UI desync, `unregisterListenerLocked()` belum mengosongkan `sensorManager`, dan `GyroRateEstimator` belum menjaga `windowNs <= 0`. Ditambahkan null-check `looper`, kelas terisolasi `GyroLockRequests` dengan rollback atomik + sinkronisasi `_isManualLockEnabled`, cleanup `sensorManager = null`, guard `safeWindowNs`, serta 2 unit test baru di `GyroRateEstimatorTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): guard GyroBoostController null looper and rollback failed lock requests` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-29 — Harden AppIconView recycled/zero-dim BitmapDrawable, intrinsicless icons, bounds restore & appContext
- **Prioritas:** P1
- **Kategori:** Error Handling | Memory Leak | UI/FPS
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/ui/components/AppIconView.kt`, `app/src/test/java/com/agate/gamebooster/kernel/SafetySanitizationTest.kt`
- **Temuan & Rencana Perbaikan:** `AppIconView` menangkap `Context` UI bukan `applicationContext` ke `loadOrGet`, `rasterizeCapped` tidak memeriksa `bitmap == null` / `isRecycled` / dimensi `<= 0` pada `BitmapDrawable`, fallback drawable tanpa `intrinsicWidth`/`intrinsicHeight` (`<= 0`) menciut jadi 1x1 piksel akibat `coerceAtLeast(1)`, dan `setBounds` memutasi `Drawable` bersama tanpa mengembalikan bounds semula. Ditambahkan helper `computeCappedIconDimensions`, pemakaian `applicationContext`, validasi `isRecycled`/ukuran, pemulihan `prevBounds` di `try/finally`, serta test `appIconComputeCappedDimensionsHandlesIntrinsiclessAndOversizedIcons` di `SafetySanitizationTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): harden AppIconView recycled bitmap, intrinsicless icon sizing, and appContext` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-30 — Bound MacroScriptParser line allocation & harden SidebarToolsController screenshot/screenrecord/am-start checks
- **Prioritas:** P1
- **Kategori:** UI/FPS | Error Handling | State Management
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/mapping/MacroScriptParser.kt`, `app/src/main/java/com/agate/gamebooster/kernel/SidebarToolsController.kt`, `app/src/test/java/com/agate/gamebooster/mapping/MacroScriptParserTest.kt`, `app/src/test/java/com/agate/gamebooster/kernel/SafetySanitizationTest.kt`
- **Temuan & Rencana Perbaikan:** `MacroScriptParser.parse()` memanggil `script.lines()` secara eager sebelum memangkas ke `MAX_SCRIPT_LINES`; sementara `SidebarToolsController` belum memverifikasi ukuran > 0 byte pada `screencap` (`FLAG_SECURE`), belum mengirim fallback `pkill -TERM` jika `screenrecord` tetap berjalan, dan hanya mengecek `startsWith("Error:")` pada output `am start`. Diubah ke `lineSequence().take(MAX_SCRIPT_LINES + 1)`, cek `-s` screenshot + cleanup file kosong, eskalasi stop `screenrecord`, helper `hasAmStartSucceeded`, serta unit test baru di `MacroScriptParserTest` & `SafetySanitizationTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): bound MacroScriptParser line allocation and harden SidebarToolsController checks` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

---

### Wave 6 (Antrean Aktif)

### [DONE] N-31 — Harden Rust PowerController, UclampManager, KernelSnapshot, ThermalController & DisplayController fail-closed safety invariants
- **Prioritas:** P0
- **Kategori:** Error Handling | State Management
- **Stack:** Rust
- **Target File:** `src/kernel/power.rs`, `src/kernel/uclamp.rs`, `src/kernel/snapshot.rs`, `src/kernel/thermal.rs`, `src/kernel/display.rs`, `tests/kernel_tests.rs`
- **Temuan & Rencana Perbaikan:** `read_battery_capacity` masih menerima angka `> 100`, `enable_charge_stop` tidak memastikan `disable_charge_stop` saat pembacaan kapasitas gagal ketika suspended, `tick_safety_monitor` gagal fail-closed ketika `input_suspend` tak terbaca pada node yang didukung, `UclampManager::restore_stock` / `KernelSnapshot::revert_all` belum menyaring nilai baseline/snapshot korup (misalnya `"max"` atau `input_suspend="1"`), `ThermalController::disable_thermal_throttling` gagal setengah jalan tanpa rollback penuh, dan `DisplayController::capture_baseline_once` belum memakai `ensure_secure_dir`. Ditambahkan `parse_battery_capacity`, guard fail-closed power, `sanitize_stock_uclamp`, `safe_revert_value`, rollback penuh thermal, `ensure_secure_dir`, serta 2 test integrasi di `tests/kernel_tests.rs`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): enforce Rust battery capacity range, uclamp/snapshot safe revert, and thermal rollback` | `cargo clippy --all-targets -- -D warnings`, `cargo clippy --target aarch64-linux-android --lib --bin gamespace_cli -- -D warnings`, `cargo test` (8 + 23 = 31 passed) -> EXIT 0

### [DONE] N-32 — Fix RustEngineBridge state-dir shell precedence & appPid > 1, fail-closed PowerController & KernelTuner refresh-rate sanitization
- **Prioritas:** P0
- **Kategori:** Error Handling | State Management
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/kernel/RustEngineBridge.kt`, `app/src/main/java/com/agate/gamebooster/kernel/PowerController.kt`, `app/src/main/java/com/agate/gamebooster/kernel/KernelTuner.kt`, `app/src/test/java/com/agate/gamebooster/kernel/SafetySanitizationTest.kt`
- **Temuan & Rencana Perbaikan:** `ensureBinariesReady()` menuliskan `&& rm ... || true` tanpa subshell sehingga `|| true` menutupi kegagalan `mkdir`/`chmod`/`chown`; `startGuardDaemon` masih menerima `appPid == 1`; `PowerController.setBypassCharging` dan `checkAndEnforceFloor` belum fail-closed saat kapasitas tidak valid atau JSON status null; dan `KernelTuner.setDisplayRefreshRate` belum menyaring nilai refresh rate selain `60`/`90`/`120`. Ditambahkan `buildPrepareStateDirCommand`, guard `appPid > 1`, fail-closed `PowerController`, helper `sanitizeRefreshRate`, serta 2 test baru di `SafetySanitizationTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): fix RustEngineBridge shell grouping, fail-closed PowerController, and refresh rate validation` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-33 — Harden GameDetectorService thermal safety net fail-closed on blind sensors, reuse orientationHandler & guard stopService
- **Prioritas:** P0
- **Kategori:** Error Handling | State Management | Memory Leak
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/service/GameDetectorService.kt`, `app/src/test/java/com/agate/gamebooster/service/GameDetectorParserTest.kt`
- **Temuan & Rencana Perbaikan:** `startSafetyNetWatchdog()` me-reset counter panas jika kedua sensor suhu terbaca invalid/NaN berulang kali sehingga thermal bypass tetap aktif dalam kondisi buta sensor; `startOrientationSync()` mengalokasikan `Handler(Looper.getMainLooper())` baru tanpa pembersihan; dan panggilan `stopService()` belum dilindungi `try/catch`. Ditambahkan `ThermalSafetyTracker` (trip setelah 2 pembacaan panas atau 3 pembacaan buta berturut-turut), field `orientationHandler` + `removeCallbacksAndMessages(null)`, guard `stopService` via `stopOverlayServiceSafely`, serta test `thermalSafetyTrackerTripsOnTwoHotReadingsAndThreeBlindReadings` di `GameDetectorParserTest`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): fail-closed GameDetectorService thermal safety on blind sensors and clean orientation handler` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-34 — Fix FloatingOverlayService premature markTuningApplied, bypass error state recovery, appContext & NaN slider flow guards
- **Prioritas:** P1
- **Kategori:** State Management | Memory Leak | Error Handling
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/service/FloatingOverlayService.kt`
- **Temuan & Rencana Perbaikan:** `handleBypassToggle` memanggil `markTuningApplied()` sebelum `setBypassCharging` sukses dan tidak menyinkronkan ulang status tombol saat exception; `TelemetryCollector`, `setMediaMuted`, dan `setVolumeFraction` menerima `Service` `this` bukan `applicationContext`; serta `handleBrightnessChange`/`handleVolumeChange` meneruskan nilai slider sebelum menyaring `isFinite()`/rentang. Diterapkan `applicationContext`, pemindahan `markTuningApplied` setelah `actualActive`, rekonsiliasi state saat error, dan sanitasi flow slider.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): guard FloatingOverlayService bypass markTuningApplied, NaN slider flows, and appContext` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### [DONE] N-35 — Guard ThemeManager dynamic color OEM crashes, MainActivity resume start & DashboardScreen appContext
- **Prioritas:** P1
- **Kategori:** Error Handling | Memory Leak | State Management
- **Stack:** Android
- **Target File:** `app/src/main/java/com/agate/gamebooster/ui/theme/ThemeManager.kt`, `app/src/main/java/com/agate/gamebooster/ui/theme/Theme.kt`, `app/src/main/java/com/agate/gamebooster/ui/MainActivity.kt`, `app/src/main/java/com/agate/gamebooster/ui/screens/DashboardScreen.kt`
- **Temuan & Rencana Perbaikan:** `ThemeManager.buildM3DarkColorScheme` memanggil `dynamicDarkColorScheme(context)` tanpa `try/catch` menghadapi bug resource OEM; `GameBoosterTheme` meng-cache `remember(colorMode)` tanpa kunci `context`; `MainActivity.onResume` memicu `startMonitoring` tanpa cek `!GameDetectorService.isRunning`; dan `DashboardScreen` meneruskan `Context` Activity ke `AndroidDashboardDataSource` & `HardwareTuningTab`. Ditambahkan fallback preset aman, key `remember(colorMode, context)`, cek `!GameDetectorService.isRunning`, dan `applicationContext`.
- **Status Percobaan:** 1/3
- **Commit & Verifikasi:** `fix(nightly): guard ThemeManager dynamic color crashes, MainActivity resume start, and DashboardScreen appContext` | `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` -> EXIT 0

### Template Format Item (Salin untuk setiap item `N-01` .. `N-06`)

```markdown
### [TODO] N-01 — <Judul Singkat Masalah>
- **Prioritas:** P0 | P1 | P2
- **Kategori:** Memory Leak | UI/FPS | State Management | Error Handling
- **Stack:** Android | Rust | Both
- **Target File:** `<path/ke/file.kt atau .rs>` (baris terkait)
- **Temuan & Rencana Perbaikan:** <deskripsi bug/leak/lag yang terverifikasi + rencana perbaikan ringkas>
- **Status Percobaan:** 0/3
- **Commit & Verifikasi:** `-`
```

---

## LOG ESTAFET (AGENT 1 -> AGENT 2)

| Waktu (WIB) | Agen | Aksi / Progress | Status Working Tree | Catatan Handoff |
| :--- | :--- | :--- | :--- | :--- |
| Setup Awal | Setup | Inisialisasi `auto-improve/nightly`, `GEMINI.md`, `TASKS_STATE.md`, `NIGHTLY_SETUP_GUIDE.md`, `.agents/skills/lanjut-build/SKILL.md` | Clean | Siap untuk jadwal tunggal `00:00–06:00 WIB` dan `/lanjut-build` |
| 2026-12-07 01:32 WIB | Nightly Autonomous | Rencana Wave 1 (6 item prioritas: `N-01` s/d `N-06`) diisi ke `TASKS_STATE.md` | Clean | Memulai eksekusi Wave 1 (`00:00–06:00 WIB`) |
| 2026-12-07 02:04 WIB | Nightly Autonomous | Wave 1 selesai 6/6 `[DONE]`, lolos 6 verifikasi Final Gate | Clean | Waktu `< 05:00 WIB`; lanjut perencanaan audit Wave 2 |
| 2026-12-07 02:11 WIB | Nightly Autonomous | Rencana Wave 2 (6 item prioritas: `N-07` s.d. `N-12`) diisi ke `TASKS_STATE.md` | Clean | Memulai eksekusi Wave 2 (`00:00–06:00 WIB`) |
| 2026-12-07 02:40 WIB | Nightly Autonomous | Wave 2 selesai 6/6 `[DONE]`, total 12/12 `[DONE]`, lolos 6 verifikasi Final Gate | Clean | Waktu `02:40 WIB < 05:00 WIB`; siap review/audit Wave 3 |
| 2026-12-07 02:44 WIB | Nightly Autonomous | Rencana Wave 3 (6 item prioritas: `N-13` s.d. `N-18`) diisi ke `TASKS_STATE.md` | Clean | Memulai eksekusi Wave 3 (`00:00–06:00 WIB`) |
| 2026-12-07 03:10 WIB | Nightly Autonomous | Wave 3 selesai 6/6 `[DONE]`, total 18/18 `[DONE]`, lolos 6 verifikasi Final Gate | Clean | Waktu `03:10 WIB < 05:00 WIB`; siap review/audit Wave 4 |
| 2026-12-07 03:27 WIB | Nightly Autonomous | Rencana Wave 4 (6 item prioritas: `N-19` s.d. `N-24`) diisi ke `TASKS_STATE.md` | Clean | Memulai eksekusi Wave 4 (`00:00–06:00 WIB`) |
| 2026-12-07 04:00 WIB | Nightly Autonomous | Wave 4 selesai 6/6 `[DONE]`, total 24/24 `[DONE]`, lolos 6 verifikasi Final Gate | Clean | Waktu `04:00 WIB < 05:00 WIB`; siap review/audit Wave 5 |
| 2026-12-07 04:06 WIB | Nightly Autonomous | Rencana Wave 5 (6 item prioritas: `N-25` s/d `N-30`) diisi ke `TASKS_STATE.md` | Clean | Memulai eksekusi Wave 5 (`00:00–06:00 WIB`) |
| 2026-12-07 04:39 WIB | Nightly Autonomous | Wave 5 selesai 6/6 `[DONE]`, total 30/30 `[DONE]`, lolos 6 verifikasi Final Gate | Clean | Waktu `04:39 WIB < 05:00 WIB`; siap review/audit Wave 6 |
| 2026-12-07 04:46 WIB | Nightly Autonomous | Rencana Wave 6 (5 item prioritas: `N-31` s/d `N-35`) diisi ke `TASKS_STATE.md` | Clean | Memulai eksekusi Wave 6 (`00:00–06:00 WIB`) |
| 2026-12-07 05:13 WIB | Nightly Autonomous | Wave 6 selesai 5/5 `[DONE]`, total 35/35 `[DONE]`, lolos 6/6 Final Gate; sesi difinalisasi `COMPLETED` | Clean | Seluruh perubahan tersimpan lokal di `auto-improve/nightly` (tanpa `git push`) untuk review pagi |

---

## RINGKASAN HASIL MALAM INI

> *Difinalisasi setelah Final Gate Wave 6 (`05:13 WIB`) dengan seluruh 35 item `[DONE]` dan 6/6 pemeriksaan resmi `EXIT 0`.*

- **Waktu Selesai Final:** `2026-12-07 05:13 WIB`
- **Total Item (Wave 1 + Wave 2 + Wave 3 + Wave 4 + Wave 5 + Wave 6):** `35` (`35 [DONE]`, `0 [SKIPPED]`, `0 [TODO]`)
- **Daftar Commit Perbaikan (`main..auto-improve/nightly`):**
  - **Wave 1 (`N-01`..`N-06`):**
    - `0f69233` `fix(nightly): guard FloatingOverlayService init lifecycle and overlay attach failures` (`N-01`)
    - `82780c9` `fix(nightly): serialize GameDetectorService session transitions and harden watchdog` (`N-02`)
    - `c0f6c77` `fix(nightly): close uinput pipe streams reliably and guard NaN touch coords` (`N-03`)
    - `6e047a7` `fix(nightly): reject non-finite thermal readings and remove uinput hot-path alloc` (`N-04`)
    - `e78975a` `fix(nightly): reject non-finite floats in macro parser and JSON profile store` (`N-05`)
    - `78c33a7` `fix(nightly): isolate TelemetryCollector per-run state and harden polling loop` (`N-06`)
  - **Wave 2 (`N-07`..`N-12`):**
    - `feccd9a` `fix(nightly): harden Rust power fail-closed safety, atomic writes, and uinput EINTR` (`N-07`)
    - `ff82d39` `fix(nightly): move startup root binary init off main thread and guard root callback` (`N-08`)
    - `abaf666` `fix(nightly): prevent GyroBoostController HandlerThread leak and stale post-unlock Hz` (`N-09`)
    - `3592362` `fix(nightly): serialize DashboardStateHolder refreshes and harden launch/dialog state` (`N-10`)
    - `5dcf140` `fix(nightly): fix TouchOverlayManager leaks, attach rollback, and toolbar callback cleanup` (`N-11`)
    - `d4bc694` `fix(nightly): fix AppIconView stale icon/cancellation, NaN guards, and hot-path allocs` (`N-12`)
  - **Wave 3 (`N-13`..`N-18`):**
    - `6ecc6b7` `fix(nightly): track charge-stop restore errors and eliminate uinput write_raw_events alloc` (`N-13`)
    - `0365362` `fix(nightly): harden GameDetectorService thermal NaN guard, monitor loop, and exitJob` (`N-14`)
    - `dc8e7c4` `fix(nightly): serialize FloatingOverlayService jobs, fix stuck RAM clean, and add destroy guards` (`N-15`)
    - `874baf2` `fix(nightly): guard TouchEngine post-destroy calls, nested hold loops, and swipe steps` (`N-16`)
    - `ca9dd3c` `fix(nightly): fix UinputTouchInjector listener leak/overflow and empty profile/ID guards` (`N-17`)
    - `808bc77` `fix(nightly): fix UsageMonitorHelper retry debounce and cap MacroScriptParser bounds` (`N-18`)
  - **Wave 4 (`N-19`..`N-24`):**
    - `56ccb69` `fix(nightly): harden Rust watchdog heartbeat/PID, CLI restore snapshot, and touch snapshot retention` (`N-19`)
    - `7cb2e69` `fix(nightly): enforce fail-closed PowerController safety and verified guard PID kill` (`N-20`)
    - `74b8f6a` `fix(nightly): fix multi-line dumpsys focus read, clock-skew guard, and POSIX ERE FPS pattern` (`N-21`)
    - `c103385` `fix(nightly): serialize FloatingOverlayService mapping/control jobs with atomic profile saves` (`N-22`)
    - `ae5f123` `fix(nightly): harden DashboardStateHolder scope, AddGameDialog/HardwareTuningTab writes, and slider NaN safety` (`N-23`)
    - `7575f8b` `fix(nightly): guard overlay/editor/slider NaN arithmetic, macro cache leak, and BootReceiver` (`N-24`)
  - **Wave 5 (`N-25`..`N-30`):**
    - `1a44a38` `fix(nightly): handle evdev SYN_DROPPED, cap phys_frame, and detach on fatal read error` (`N-25`)
    - `ace2311` `fix(nightly): guarantee TouchEngine slot release on injector errors and cap macro cache` (`N-26`)
    - `70d2d9c` `fix(nightly): harden UinputTouchInjector monotonic timeout, EOF exit, and dead-daemon cleanup` (`N-27`)
    - `4f7fa4c` `fix(nightly): guard GyroBoostController null looper and rollback failed lock requests` (`N-28`)
    - `0d042ec` `fix(nightly): harden AppIconView recycled bitmap, intrinsicless icon sizing, and appContext` (`N-29`)
    - `ae35332` `fix(nightly): bound MacroScriptParser line allocation and harden SidebarToolsController checks` (`N-30`)
  - **Wave 6 (`N-31`..`N-35`):**
    - `94884e5` `fix(nightly): enforce Rust battery capacity range, uclamp/snapshot safe revert, and thermal rollback` (`N-31`)
    - `bc1335d` `fix(nightly): fix RustEngineBridge shell grouping, fail-closed PowerController, and refresh rate validation` (`N-32`)
    - `42e85fb` `fix(nightly): fail-closed GameDetectorService thermal safety on blind sensors and clean orientation handler` (`N-33`)
    - `6d05f76` `fix(nightly): guard FloatingOverlayService bypass markTuningApplied, NaN slider flows, and appContext` (`N-34`)
    - `45b42c7` `fix(nightly): guard ThemeManager dynamic color crashes, MainActivity resume start, and DashboardScreen appContext` (`N-35`)
- **Hasil Final Verification (Wave 6 Final Gate — 6 Perintah Resmi):**
  - `cargo clippy --all-targets -- -D warnings`: `EXIT 0`
  - `cargo clippy --target aarch64-linux-android --lib --bin gamespace_cli -- -D warnings`: `EXIT 0`
  - `cargo test`: `EXIT 0` (`31 passed; 0 failed` — 8 unit + 23 integration)
  - `.\gradlew.bat testDebugUnitTest`: `EXIT 0`
  - `.\gradlew.bat lintDebug`: `EXIT 0`
  - `.\gradlew.bat assembleDebug`: `EXIT 0`
- **Catatan & Rekomendasi Review Pagi Hari:**
  - Audit penuh seluruh basis kode Rust (`src/`) dan Android (`app/src/main/`) melalui 6 gelombang selesai (`35` perbaikan terverifikasi, `0 [SKIPPED]`), mencakup fail-closed power/thermal/uclamp/snapshot invariants, `uinput-daemon` `SYN_DROPPED`/`EINTR`/`phys_frame` bounds, `TouchEngine` slot safety, `UinputTouchInjector` monotonic readiness & cleanup, `GyroBoostController` null looper & rollback, `GameDetectorService` blind-sensor safety net, `FloatingOverlayService` serialized mapping & bypass state recovery, `AppIconView` recycled/intrinsicless bitmap guards, `ThemeManager`/`MainActivity`/`DashboardScreen` lifecycle & `applicationContext` hardening, serta sanitasi `NaN`/parsing bounds.
  - Seluruh commit berada lokal di branch `auto-improve/nightly` tanpa `git push`. Untuk review diff terhadap `main`, jalankan `git diff main..auto-improve/nightly` atau `git log --oneline main..auto-improve/nightly`. Prebuilt JNI libraries di `app/src/main/jniLibs/arm64-v8a/` tidak diubah dan `assembleRelease` tidak dijalankan.
