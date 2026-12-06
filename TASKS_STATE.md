# TASKS_STATE.md — Status Estafet Nightly Auto-Improve Relay

File ini adalah papan status estafet bersama untuk siklus **Nightly Autonomous Auto-Improve Relay** pada jendela aktif **00:00–06:00 WIB** (1 jadwal harian mulai **00:00 WIB**, **hard stop 06:00 WIB**, mendukung lanjutan otomatis & `/lanjut-build`) pada branch `auto-improve/nightly`.
Baca dan patuhi seluruh aturan pada [GEMINI.md](./GEMINI.md) sebelum memodifikasi kode atau mengubah status di file ini.

---

## METADATA SESI

- **Tanggal Sesi:** 2026-12-07
- **Branch Aktif:** `auto-improve/nightly`
- **Status Sesi:** `IN_PROGRESS` (Wave 1 — 6 item prioritas)
- **Agen Terakhir:** Nightly Autonomous (Orchestrator Neon)
- **Commit Terakhir:** `486a8c1 chore: keep single 00:00 schedule and add /lanjut-build slash skill`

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

---

## RINGKASAN HASIL MALAM INI

> *Bagian ini wajib diisi oleh **Agent 2** setelah seluruh item `[IN_PROGRESS]` / `[TODO]` selesai ditangani dan **Final Full Verification** (Rust + Android) lulus.*

- **Waktu Selesai:** `-`
- **Total Item:** `0` (`0 [DONE]`, `0 [SKIPPED]`, `0 [TODO]`)
- **Daftar Commit Malam Ini (`main..auto-improve/nightly`):**
  - `-`
- **Hasil Final Verification:**
  - `cargo clippy --all-targets -- -D warnings`: `-`
  - `cargo clippy --target aarch64-linux-android --lib --bin gamespace_cli -- -D warnings`: `-`
  - `cargo test`: `-`
  - `.\gradlew.bat testDebugUnitTest`: `-`
  - `.\gradlew.bat lintDebug`: `-`
  - `.\gradlew.bat assembleDebug`: `-`
- **Catatan & Rekomendasi Review Pagi Hari:**
  - `-`
