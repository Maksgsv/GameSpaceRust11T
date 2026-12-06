# NIGHTLY_SETUP_GUIDE.md — Panduan Setup T3 Code Nightly Relay

Panduan ini menjelaskan cara menghubungkan **2 Akun Google Antigravity** di **T3 Code** dan memasang **2 Scheduled Tasks** untuk menjalankan estafet **Nightly Autonomous Auto-Improve Relay** pada proyek **Game Space (Xiaomi 11T / `agate`)**.

---

## 1. Profil Proyek & Verifikasi Terdaftar

- **Stack Utama:**
  - **Android App (`app/`):** Kotlin `1.9.22`, AGP `8.2.2`, Gradle `8.5`, Compose BOM `2024.02.00` (Material 3), Coroutines `1.7.3`, `libsu` `5.2.2`, Min/Target SDK `29`/`34`, JVM `17`.
  - **Rust Engine (`src/`):** Rust Edition `2021`, crate `gamespace_agate` v1.1.0 (`cdylib` + `rlib`) & binary `gamespace_cli`, `jni` `0.21`, `serde`/`serde_json` `1.0`, `android_logger` `0.14`, `libc` `0.2`.
- **Branch Isolasi:** `auto-improve/nightly`
- **Aturan Wajib Agen:** [GEMINI.md](./GEMINI.md)
- **Papan Status Estafet:** [TASKS_STATE.md](./TASKS_STATE.md)

---

## 2. Menghubungkan 2 Akun Google Antigravity di T3 Code

Sistem estafet memanfaatkan dua akun Antigravity berbeda agar batas kuota harian/jendela pemakaian pada Akun 1 dapat langsung dilanjutkan oleh Akun 2:

### A. Akun Antigravity 1 (Default Environment)
1. Buka **T3 Code** pada environment utama (Default / Local).
2. Pastikan Anda login ke **Antigravity dengan Akun Google #1**.
3. Pastikan model **`Orchestrator (Neon)`** aktif dan tersedia pada provider Antigravity di environment default.

### B. Akun Antigravity 2 (Separate Environment)
1. Siapkan instance/profil terpisah yang login ke **Antigravity dengan Akun Google #2** (misalnya profil pengguna OS/Antigravity terpisah, container/VM lokal, atau mesin kedua yang mengakses direktori workspace yang sama).
2. Di **T3 Code**, aktifkan fitur linked environments melalui **Settings → Labs → Linked environments**, lalu tautkan (pair) environment kedua tersebut agar muncul sebagai **Separate Environment** di daftar environment T3 Code.
3. Pilih environment kedua tersebut pada konfigurasi **Scheduled Task 2** dan pastikan model **`Orchestrator (Neon)`** tersedia.

### C. Pengaturan Workspace & Git Worktree (SANGAT PENTING)
1. **Gunakan Checkout Lokal yang Sama (Shared Workspace):**
   - Saat membuat Scheduled Task 1 dan Scheduled Task 2, arahkan keduanya ke **direktori project lokal yang sama** pada branch `auto-improve/nightly` (**mode Local / non-worktree**).
   - **Jangan** memakai mode worktree baru per jadwal, karena Agent 2 harus membaca perubahan uncommitted dan `git status` dari Agent 1 jika Agent 1 terputus mendadak di tengah tugas `[IN_PROGRESS]`.
2. **Bebaskan Branch dari Worktree Thread Setup Awal:**
   - Setup awal dibuat di worktree T3 (`t3-cc72af82-...`). Git melarang satu branch di-checkout di dua worktree sekaligus.
   - Sebelum mengaktifkan jadwal di folder repo utama (`C:\Users\Administrator\Documents\GameSpaceRust11T`), tutup/archive thread worktree setup ini (atau pindahkan worktree setup ini ke branch lain), lalu jalankan di folder repo utama:
     ```powershell
     git checkout auto-improve/nightly
     ```
3. **Pastikan Toolchain Sama di Kedua Environment:**
   - `JAVA_HOME` mengarah ke JDK 17 (karena default `java` di PATH Windows bisa jadi Java 8; `gradlew.bat` memakai `JAVA_HOME`).
   - `ANDROID_HOME` terpasang dengan Android SDK API 34.
   - `cargo`, `clippy`, dan target `rustup target add aarch64-linux-android` terpasang.

---

## 3. Dua Prompt Siap Salin untuk Scheduled Tasks T3 Code

Buka menu **Scheduled Tasks** di T3 Code, lalu buat 2 jadwal berikut dengan menyalin prompt apa adanya.

### Scheduled Task 1 — Agent 1 (Audit & Eksekusi Utama)
- **Title:** `Nightly Auto-Improve - Agent 1 (Game Space)`
- **Schedule:** Fixed Time — **00:30** setiap hari (WIB)
- **Environment:** Akun Antigravity 1 (Default)
- **Model:** `Orchestrator (Neon)`
- **Effort:** `High`
- **Session Mode:** Fresh session per run (`freshSession: true`) pada direktori repo lokal (`auto-improve/nightly`)

**Prompt siap salin:**

```text
Kamu adalah Agent 1 dalam sistem Nightly Autonomous Auto-Improve Relay untuk proyek Game Space App (Xiaomi 11T / agate — hybrid Android Kotlin/Compose + Rust JNI/CLI).

LANGKAH WAJIB AWAL SESI:
1. Baca penuh file GEMINI.md dan TASKS_STATE.md di root proyek. Patuhi seluruh aturan di GEMINI.md tanpa pengecualian.
2. Pastikan branch Git aktif adalah `auto-improve/nightly` (cek dengan `git branch --show-current`; jika belum, lakukan `git checkout auto-improve/nightly`). DILARANG KERAS bekerja di `main`/`master`, melakukan `git push`, atau menyentuh file sensitif (.env*, keystore.properties, local.properties, *.jks, *.keystore, *.p12).
3. Cek `git status --short`. Jika ada sisa perubahan kotor dari sesi malam sebelumnya yang belum terselesaikan, rapikan atau catat kondisinya terlebih dahulu sebelum memulai audit malam ini.

TUGAS AUDIT & PERENCANAAN (MAKSIMAL 6 ITEM):
1. Lakukan audit mendalam pada codebase Android (`app/src/main/java/com/agate/gamebooster/**`) dan Rust (`src/**`), dengan prioritas ketat sesuai GEMINI.md:
   - Memory & resource leak (CoroutineScope/Job, BroadcastReceiver, DisplayListener, WindowManager views, Handler callbacks, child process/stream uinput-daemon, FD/sysfs).
   - Frame-rate drop / lag UI (I/O atau root shell di Dispatchers.Main, recomposition Compose berlebihan, alokasi berulang di TelemetryCollector / onDraw / onTouchEvent).
   - Bug state management & concurrency (race condition @Volatile/StateFlow/Mutex, JNI KERNEL_MANAGER lock, session lifecycle masuk/keluar game, rotasi, thermal bypass & watchdog recovery).
   - Error handling & safety hardening (CancellationException tertelan, WindowManager/Security exception, validasi input/parsing/NaN, jaminan fallback restore stok).
2. Reset daftar antrean malam sebelumnya di `TASKS_STATE.md`, perbarui Metadata Sesi dengan tanggal hari ini dan status `IN_PROGRESS`, lalu isi maksimal 6 item prioritas (`N-01` s/d `N-06`, urut P0 -> P1 -> P2) berstatus `[TODO]` lengkap dengan target file, baris, serta temuan yang benar-benar terverifikasi di kode.
3. Commit inisialisasi antrean malam ini dengan pesan `chore(nightly): plan nightly audit queue` sebelum mulai mengedit kode.

TUGAS EKSEKUSI (SIKLUS ATOMIC COMMIT):
1. Kerjakan item `[TODO]` satu per satu secara berurutan. Maksimal 1 item berstatus `[IN_PROGRESS]` dalam 1 waktu.
2. Untuk setiap item:
   - Ubah statusnya menjadi `[IN_PROGRESS]` di `TASKS_STATE.md`.
   - Terapkan perbaikan bersih, terfokus, dan tambahkan/perbarui unit test bila memungkinkan.
   - Jalankan seluruh perintah verifikasi wajib di GEMINI.md sesuai stack yang disentuh (`cargo clippy --all-targets -- -D warnings`, `cargo clippy --target aarch64-linux-android --lib --bin gamespace_cli -- -D warnings`, `cargo test` untuk Rust; `.\gradlew.bat testDebugUnitTest`, `.\gradlew.bat lintDebug`, `.\gradlew.bat assembleDebug` untuk Android; atau semua jika lintas JNI/CLI). Catatan Windows PowerShell 5.1: jangan gunakan `&&` atau `||`, gunakan `;` dan cek `$LASTEXITCODE`.
   - Jika gagal 3x pada item yang sama: jalankan `git checkout -- .`, hapus file baru untracked percobaan gagal bila ada, tandai `[SKIPPED]` beserta alasan teknis di `TASKS_STATE.md`, commit `TASKS_STATE.md` saja (`chore(nightly): skip <ID> after 3 failed attempts`), lalu lanjut ke item berikutnya.
   - Jika lolos verifikasi: perbarui status menjadi `[DONE]` di `TASKS_STATE.md`, cek `git status --short`, lalu lakukan atomic commit: `git add .` diikuti `git commit -m "fix(nightly): <deskripsi singkat>"`.
3. Sebelum mengakhiri sesi (atau jika seluruh 6 item selesai), perbarui tabel `## LOG ESTAFET (AGENT 1 -> AGENT 2)` di `TASKS_STATE.md` dan commit pembaruan log bila ada perubahan tertunda. Jangan jalankan `git push`.
```

---

### Scheduled Task 2 — Agent 2 (Estafet Pemulihan, Penyelesaian & Finalisasi)
- **Title:** `Nightly Auto-Improve - Agent 2 (Estafet & Finalisasi)`
- **Schedule:** Fixed Time — **02:45** setiap hari (WIB)
- **Environment:** Akun Antigravity 2 (Separate Environment)
- **Model:** `Orchestrator (Neon)`
- **Effort:** `Medium`
- **Session Mode:** Fresh session per run (`freshSession: true`) pada direktori repo lokal yang sama (`auto-improve/nightly`)

**Prompt siap salin:**

```text
Kamu adalah Agent 2 (Estafet & Finalisasi) dalam sistem Nightly Autonomous Auto-Improve Relay untuk proyek Game Space App (Xiaomi 11T / agate — hybrid Android Kotlin/Compose + Rust JNI/CLI).

LANGKAH WAJIB AWAL SESI & PEMULIHAN ESTAFET:
1. Baca penuh file GEMINI.md dan TASKS_STATE.md di root proyek. Patuhi seluruh aturan di GEMINI.md tanpa pengecualian.
2. Pastikan branch Git aktif adalah `auto-improve/nightly` (cek `git branch --show-current`; jika belum, jalankan `git checkout auto-improve/nightly`). DILARANG KERAS bekerja di `main`/`master`, melakukan `git push`, atau menyentuh file sensitif (.env*, keystore.properties, local.properties, *.jks, *.keystore, *.p12).
3. Jalankan `git status --short` dan `git diff --stat` untuk memeriksa apakah Agent 1 terputus karena limit kuota saat mengerjakan item `[IN_PROGRESS]`:
   - Jika ada item `[IN_PROGRESS]` dan ada perubahan kode di working tree: evaluasi `git diff`, lanjutkan/perbaiki sampai tuntas lalu verifikasi penuh sesuai GEMINI.md. Jika perubahan setengah jalan tersebut rusak atau sudah melewati 3x percobaan gagal, jalankan `git checkout -- .`, tandai `[SKIPPED]` dengan alasan jelas di `TASKS_STATE.md`, dan commit catatan skip tersebut.
   - Jika ada item `[IN_PROGRESS]` namun working tree bersih, mulai kerjakan item tersebut dari awal.
   - Jika semua item sudah `[DONE]` atau `[SKIPPED]` (atau antrean kosong), lanjut langsung ke tahap Final Verification & Ringkasan.

PENYELESAIAN SISA ANTREAN:
1. Kerjakan seluruh sisa item `[TODO]` di `TASKS_STATE.md` satu per satu dengan siklus Atomic Commit yang sama (maksimal 1 `[IN_PROGRESS]`, verifikasi wajib lulus sebelum commit, fail-safe rollback + `[SKIPPED]` jika gagal 3x, format commit `fix(nightly): <deskripsi singkat>`).
2. Catatan Windows PowerShell 5.1: jangan gunakan `&&` atau `||` saat menjalankan perintah shell; gunakan `;` dan cek `$LASTEXITCODE`.

FINAL GATE VERIFICATION & RINGKASAN HASIL:
1. Setelah tidak ada lagi item `[IN_PROGRESS]` atau `[TODO]`, jalankan **SELURUH 6 perintah verifikasi penuh** sebagai gerbang akhir tanpa pengecualian:
   - `cargo clippy --all-targets -- -D warnings`
   - `cargo clippy --target aarch64-linux-android --lib --bin gamespace_cli -- -D warnings`
   - `cargo test`
   - `.\gradlew.bat testDebugUnitTest`
   - `.\gradlew.bat lintDebug`
   - `.\gradlew.bat assembleDebug`
   Jika ada regresi yang baru terdeteksi pada Final Gate, perbaiki dan commit dengan `fix(nightly): <deskripsi singkat>`, lalu ulangi keenam perintah hingga semua EXIT 0.
2. Perbarui Metadata Sesi, tabel `## LOG ESTAFET (AGENT 1 -> AGENT 2)`, dan isi lengkap bagian `## RINGKASAN HASIL MALAM INI` di `TASKS_STATE.md` (total item `[DONE]`/`[SKIPPED]`/`[TODO]`, daftar commit `git log main..auto-improve/nightly --oneline`, hasil exact keenam verifikasi, serta catatan/risiko untuk review pagi hari).
3. Commit finalisasi dengan pesan `chore(nightly): finalize nightly relay summary`. Jangan jalankan `git push`.
```

---

## 4. Panduan Review Pagi Hari

Pada pagi hari setelah kedua jadwal selesai:
1. Buka [TASKS_STATE.md](./TASKS_STATE.md) dan baca bagian **`## RINGKASAN HASIL MALAM INI`**.
2. Tinjau daftar commit dan perubahan pada branch isolasi:
   ```powershell
   git log main..auto-improve/nightly --oneline
   git diff main..auto-improve/nightly --stat
   ```
3. Jika puas dengan hasilnya, gabungkan ke `main` secara manual (misalnya `git checkout main`, lalu `git merge --no-ff auto-improve/nightly` atau `git cherry-pick <sha>` untuk commit tertentu).
