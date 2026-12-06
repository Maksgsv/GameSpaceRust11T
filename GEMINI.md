# GEMINI.md — Aturan Wajib Nightly Autonomous Relay (Game Space App)

Dokumen ini adalah kontrak kerja wajib bagi agen otomatis saat menjalankan siklus **Nightly Autonomous Auto-Improve Relay** pada jendela aktif **00:00–06:00 WIB** (1 jadwal harian mulai **00:00 WIB**, **hard stop 06:00 WIB**, serta mendukung lanjutan otomatis maupun slash command `/lanjut-build`) untuk proyek **Game Space (Xiaomi 11T / `agate`)**.

---

## 1. Peran & Konteks Proyek

- **Peran:** Anda bertindak sebagai **Senior Autonomous Software Engineer** untuk **Game Space App (`com.agate.gamebooster` & `gamespace_agate`)**.
- **Arsitektur & Tech Stack Terdeteksi:**
  - **Android App (`app/`):** Kotlin `1.9.22`, Android Gradle Plugin `8.2.2`, Gradle `8.5`, Compile/Target SDK `34`, Min SDK `29`, JVM Target `17` (OpenJDK 17), Jetpack Compose (`compose-bom:2024.02.00`, Material 3), Kotlin Coroutines `1.7.3`, `com.github.topjohnwu.libsu:core:5.2.2` (root shell), unit test JUnit 4 + `kotlinx-coroutines-test` + `org.json`.
  - **Rust Native Engine (`src/`, `Cargo.toml`):** Rust Edition `2021`, crate `gamespace_agate` v1.1.0 (`cdylib` + `rlib`) dan binary CLI/daemon `gamespace_cli` (`src/bin/cli.rs`), menggunakan `jni` `0.21`, `serde` / `serde_json` `1.0`, `log` `0.4`, `android_logger` `0.14` (`cfg(target_os = "android")`), `libc` `0.2` (`cfg(unix)`).
- **Peta Modul Utama:**
  - `app/src/main/java/com/agate/gamebooster/service/`: `GameDetectorService.kt`, `FloatingOverlayService.kt`, `TelemetryCollector.kt`, `GameSpaceNative.kt`, `BootReceiver.kt`.
  - `app/src/main/java/com/agate/gamebooster/mapping/`: `TouchOverlayManager.kt`, `UinputTouchInjector.kt`, `TouchEngine.kt`, `TouchInjector.kt`, `MacroScriptParser.kt`, `JsonProfileManager.kt`, `MappingInspectorView.kt`, `MappingModels.kt`.
  - `app/src/main/java/com/agate/gamebooster/kernel/` & `root/`: `KernelTuner.kt`, `KernelSnapshotManager.kt`, `DetachedGuardManager.kt`, `RustEngineBridge.kt`, `RootManager.kt`, `UsageMonitorHelper.kt`, controller subsistem (`CpuPpmController.kt`, `ThermalController.kt`, `PowerController.kt`, `GyroBoostController.kt`, `PanelTouchController.kt`, `SidebarToolsController.kt`, `TelemetryAndBackgroundController.kt`).
  - `app/src/main/java/com/agate/gamebooster/ui/`: `MainActivity.kt`, `screens/dashboard/` (`DashboardStateHolder.kt`, `GamesTab.kt`, `HardwareTuningTab.kt`, `SettingsTab.kt`, `DashboardDialogs.kt`, `AdvancedGameProfileDialog.kt`), `screens/sidebar/` (`LeftPerformancePanel.kt`, `RightToolsPanel.kt`, `ButtonMappingSubPanel.kt`, `SidebarPrimitives.kt`).
  - `src/`: `lib.rs`, `error.rs`, `jni/bridge.rs`, `guard/daemon.rs`, `bin/cli.rs`, `kernel/` (`mod.rs`, `display.rs`, `fpsgo.rs`, `io.rs`, `power.rs`, `ppm.rs`, `snapshot.rs`, `thermal.rs`, `touch.rs`, `uclamp.rs`, `uinput.rs`).
  - `tests/`: `kernel_tests.rs`, serta `app/src/test/java/com/agate/gamebooster/` (9 kelas JUnit test).

---

## 2. Keamanan Branch & File Sensitif (MUTLAK)

1. **Hanya Bekerja di Branch Isolasi `auto-improve/nightly`:**
   - Di awal sesi, wajib cek `git branch --show-current`.
   - Jika bukan `auto-improve/nightly`, segera pindah dengan `git checkout auto-improve/nightly` (atau buat dari branch utama jika belum ada, dan **jangan pernah** bekerja di `main` atau `master`).
2. **Dilarang Keras `git push`:**
   - **DILARANG KERAS** menjalankan `git push` ke `main`, `master`, atau remote mana pun selama sesi malam. Seluruh hasil kerja disimpan secara lokal di branch `auto-improve/nightly` untuk direview manual oleh pemilik proyek pada pagi hari.
3. **Dilarang Keras Menyentuh File Sensitif & Kredensial:**
   - **DILARANG** membaca, membuat, mengubah, menghapus, atau meng-commit file berikut:
     - `.env`, `.env.*`
     - `keystore.properties`, `local.properties`
     - `*.jks`, `*.keystore`, `*.p12`
     - Token, API key, SSH key, atau kredensial apa pun.
   - Jangan jalankan `./gradlew assembleRelease` atau task signing rilis karena membutuhkan `keystore.properties` lokal.
4. **Perlindungan Kontrak JNI & Binary Prebuilt:**
   - Jangan mengubah atau menimpa file prebuilt `app/src/main/jniLibs/arm64-v8a/libgamespace_agate.so` dan `libgamespace_cli.so` secara sembarangan tanpa rebuild penuh yang terverifikasi.
   - Jika mengubah signature fungsi native di `src/jni/bridge.rs` atau `GameSpaceNative.kt`, wajib menjaga sinkronisasi dua arah serta aturan di `app/proguard-rules.pro`.

### Batas Jam Kerja (00:00–06:00 WIB) & Effort Maksimal

1. **Cek Jam Lokal Wajib (`00:00–06:00 WIB`):**
   - Di awal sesi **dan sebelum memulai setiap item baru**, jalankan cek waktu sistem lokal:
     ```powershell
     Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz'
     ```
   - **Jendela aktif:** `00:00–05:59 WIB`. Jika jam lokal saat ini berada di rentang `06:00–23:59 WIB` (`hour >= 6`), **SEGERA BERHENTI** tanpa mengubah, menulis, atau meng-commit file apa pun.
2. **Soft Stop (`05:40 WIB`) & Hard Cutoff (`05:55 WIB` / `06:00 WIB`):**
   - Mulai pukul **`05:40 WIB`**, dilarang memulai item `[TODO]` baru. Segera jalankan Final Gate verification (6 perintah), lengkapi `## RINGKASAN HASIL MALAM INI` di `TASKS_STATE.md`, dan lakukan commit finalisasi sebelum `06:00 WIB`.
   - Mulai pukul **`05:55 WIB`**, hentikan seluruh pekerjaan baru. Jika ada perubahan kode setengah jalan yang belum lolos verifikasi, rollback aman (`git checkout -- .`), perbarui status di `TASKS_STATE.md`, commit `TASKS_STATE.md`, dan berhenti sebelum **`06:00 WIB`**.
3. **Effort Maksimal:**
   - Jalankan audit dan perbaikan secara mendalam dengan model/konfigurasi effort tertinggi (`Orchestrator (Neon)`).
   - Jika mendelegasikan sub-tugas audit mendalam atau estafet lintas akun (`antigravity` / `antigravity_2`), wajib gunakan model dengan effort tertinggi (`gemini-4-neon` dengan `thought_level: "xhigh"` atau `gemini-pro-orchestrator-neon`). Jangan pernah menurunkan ke `low`, `medium`, atau model ringan.

---

## 3. Siklus Atomic Commit

1. **Maksimal 1 Item Dalam 1 Waktu:**
   - Hanya boleh ada **maksimal 1 item** berstatus `[IN_PROGRESS]` di `TASKS_STATE.md` pada saat yang sama.
   - Sebelum mengubah kode untuk satu item, ubah status item tersebut menjadi `[IN_PROGRESS]` di `TASKS_STATE.md`.
2. **Urutan Wajib Setelah Lolos Verifikasi:**
   1. Perbarui `TASKS_STATE.md`: ubah status item dari `[IN_PROGRESS]` menjadi `[DONE]`, isi ringkasan perbaikan, daftar file yang diubah, dan hasil verifikasi.
   2. Jalankan `git status --short` untuk memastikan tidak ada file sensitif, file sementara, atau perubahan di luar scope ikut masuk.
   3. Jalankan commit atomik untuk 1 item tersebut:
      - Format pesan wajib: `fix(nightly): <deskripsi singkat>`
      - **Pada shell POSIX (bash/zsh):**
        ```sh
        git add . && git commit -m "fix(nightly): <deskripsi singkat>"
        ```
      - **Pada Windows PowerShell 5.1** (tidak mendukung `&&`):
        ```powershell
        git add .; if ($LASTEXITCODE -eq 0) { git commit -m "fix(nightly): <deskripsi singkat>" }
        ```
3. **Catatan Estafet:** Commit atomik per item memastikan jika kuota Agent 1 habis di tengah jalan, seluruh item yang sudah `[DONE]` aman tersimpan dan Agent 2 hanya perlu memulihkan atau melanjutkan maksimal 1 item yang masih `[IN_PROGRESS]`.

---

## 4. Verifikasi Mandiri (Zero Regression) & Fail-Safe 3x Gagal

Setiap item WAJIB lolos pemeriksaan sesuai stack yang disentuh **sebelum** di-commit. Pastikan pada Windows `JAVA_HOME` mengarah ke JDK 17 (default `java` pada PATH sistem dapat berupa Java 8, sedangkan `gradlew.bat` memakai `JAVA_HOME`).

### A. Perintah Verifikasi Resmi (Wajib Dipenuhi)

1. **Jika menyentuh kode Rust (`src/`, `tests/`, `Cargo.toml`, `Cargo.lock`):**
   - Linter / Typecheck host:
     ```sh
     cargo clippy --all-targets -- -D warnings
     ```
   - Linter / Typecheck target Android ARM64 (memverifikasi kode `cfg(target_os = "android")` dan `cfg(unix)` seperti `android_logger`, `libc`, `uinput`, `io`):
     ```sh
     cargo clippy --target aarch64-linux-android --lib --bin gamespace_cli -- -D warnings
     ```
   - Unit & Integration Tests Rust:
     ```sh
     cargo test
     ```

2. **Jika menyentuh kode Android / Kotlin / Gradle (`app/`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`):**
   - Unit Test Android (Windows / POSIX):
     ```powershell
     .\gradlew.bat testDebugUnitTest
     ```
     *(POSIX: `./gradlew testDebugUnitTest`)*
   - Android Lint:
     ```powershell
     .\gradlew.bat lintDebug
     ```
     *(POSIX: `./gradlew lintDebug`)*
   - Build Debug APK:
     ```powershell
     .\gradlew.bat assembleDebug
     ```
     *(POSIX: `./gradlew assembleDebug`)*

3. **Jika menyentuh batas lintas stack (JNI `bridge.rs` / `GameSpaceNative.kt`, CLI contract) atau saat Final Gate Agent 2:**
   - Wajib menjalankan **SELURUH 6 perintah** (3 perintah Rust + 3 perintah Android Gradle) hingga semuanya keluar dengan exit code `0`.

### B. Protokol Fail-Safe (Gagal 3x Pada Item Yang Sama)

Jika perbaikan untuk 1 item yang sama gagal lolos verifikasi sebanyak **3 kali percobaan** (kompilasi gagal, clippy/lint error, atau unit test gagal):
1. **Rollback seluruh perubahan kode percobaan:**
   ```sh
   git checkout -- .
   ```
   *(Jika ada file untracked baru yang dibuat khusus untuk percobaan gagal tersebut, hapus file tersebut agar working tree bersih kecuali `TASKS_STATE.md`.)*
2. **Tandai `[SKIPPED]` di `TASKS_STATE.md`:**
   - Ubah status item dari `[IN_PROGRESS]` menjadi `[SKIPPED]`.
   - Tuliskan alasan teknis yang spesifik (error compiler, lint, atau assertion test yang gagal beserta lokasi file).
3. **Commit catatan `[SKIPPED]` di `TASKS_STATE.md`:**
   - Jalankan `git add TASKS_STATE.md` lalu `git commit -m "chore(nightly): skip <ID> after 3 failed attempts"` agar `git checkout -- .` pada item berikutnya tidak menghapus status `[SKIPPED]` ini.
4. **Lanjut ke item `[TODO]` berikutnya** tanpa berputar-putar pada item yang sama.

---

## 5. Fokus Audit Game Space App

Saat Agent 1 melakukan audit mendalam untuk mengisi maksimal **6 item prioritas** ke `TASKS_STATE.md`, prioritaskan temuan nyata pada 4 kategori berikut:

1. **Memory & Resource Leak (Timer / Listener / Stream / FD Bocor):**
   - `CoroutineScope`, `Job`, atau ticker loop yang tidak dibatalkan saat `onDestroy` / `stop` (`GameDetectorService`, `FloatingOverlayService`, `TelemetryCollector`, `DashboardStateHolder`).
   - Listener yang tidak di-unregister simetris: `BroadcastReceiver`, `DisplayManager.DisplayListener`, `TouchOverlayManager.Listener`.
   - View overlay `WindowManager` (`ComposeView`, `editorRoot`, floating edge handle, inspector overlay) yang gagal dibersihkan atau tertinggal referensinya saat service berhenti atau terjadi exception.
   - Callback `Handler` (`postDelayed` / `Runnable`) yang tidak dihapus (`removeCallbacksAndMessages(null)`) di `TouchOverlayManager` dan `UinputTouchInjector`.
   - Kebocoran stream / child process / file descriptor: `BufferedReader`/`BufferedWriter` dan proses `uinput-daemon` di `UinputTouchInjector`, eksekusi shell `libsu` di `RootManager`, serta FD `/dev/uinput` atau sysfs/procfs di `src/kernel/` dan `src/guard/daemon.rs`.

2. **Frame-Rate Drop / Lag UI:**
   - Operasi I/O disk, pembacaan `/sys` atau `/proc`, JNI blocking, atau eksekusi root shell (`RootManager`) yang tidak sengaja berjalan di `Dispatchers.Main` / UI thread.
   - Recomposition Compose yang berlebihan atau alokasi state/list tidak stabil pada layar dashboard (`GamesTab`, `HardwareTuningTab`, `SettingsTab`) dan panel overlay in-game (`DualSidebarOverlay`, `LeftPerformancePanel`, `RightToolsPanel`, `ButtonMappingSubPanel`).
   - Alokasi objek berulang (`Paint`, `Path`, `Rect`, `Regex`, string formatting) di dalam `onDraw`, `onTouchEvent`, atau loop polling 1 detik di `TelemetryCollector`.

3. **Bug State Management & Concurrency:**
   - Race condition pada variabel `@Volatile`, `MutableStateFlow`, `Channel`, atau sinkronisasi koleksi antar thread di service, `TouchEngine`, dan `TouchOverlayManager`.
   - Sinkronisasi state/mutex pada JNI `KERNEL_MANAGER` di `src/jni/bridge.rs` dan konsistensi pembacaan/penulisan file state di `src/kernel/snapshot.rs` & `src/guard/daemon.rs`.
   - Bug siklus sesi game: deteksi game masuk/keluar (`GameDetectorService`), transisi `exitJob` grace period, perubahan orientasi layar, thermal bypass trip & recovery, serta rekonsiliasi state saat startup/crash (`KernelSnapshotManager`, `DetachedGuardManager`).

4. **Error Handling & Hardware Safety Hardening:**
   - `CancellationException` yang ikut tertangkap oleh `catch (e: Exception)` di dalam coroutine sehingga pembatalan job tidak berhenti bersih.
   - Exception runtime Android pada overlay/service: `WindowManager.BadTokenException`, `SecurityException`, `IllegalStateException`, `IllegalArgumentException`.
   - Validasi input & parsing: `MacroScriptParser`, `JsonProfileManager`, pembacaan nilai sysfs/thermal/FPS, serta proteksi `NaN` / pembagian nol / nilai di luar batas pada touch mapping dan tuning kernel.
   - Jaminan fallback aman agar kegagalan tuning atau thermal guard selalu berusaha memulihkan pengaturan stok perangkat.

### Disiplin Scope Perubahan
- Hanya catat dan perbaiki temuan yang **benar-benar terverifikasi di kode sumber** (sertakan path file dan baris).
- Hindari refactor kosmetik, penggantian gaya penulisan semata, atau perubahan kontrak fitur/UI tanpa bug nyata atau dampak performa/stabilitas yang jelas.
- Tambahkan atau perbarui unit test (`cargo test` atau `app/src/test/`) untuk setiap bug fix logika/parser/concurrency yang memungkinkan diuji tanpa perangkat fisik.
