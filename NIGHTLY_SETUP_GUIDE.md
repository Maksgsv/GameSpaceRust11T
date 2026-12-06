# NIGHTLY_SETUP_GUIDE.md — Panduan Setup T3 Code Nightly Relay

Panduan ini menjelaskan konfigurasi jadwal tunggal **Nightly Autonomous Auto-Improve Relay** yang aktif otomatis pada jendela **00:00–06:00 WIB** (mulai **00:00 WIB**, **hard stop 06:00 WIB**) menggunakan **effort paling tinggi** (`Orchestrator (Neon)` + delegasi `thought_level: xhigh` lintas akun `antigravity` & `antigravity_2`), serta slash command `/lanjut-build` untuk melanjutkan perbaikan & build otomatis pada proyek **Game Space (Xiaomi 11T / `agate`)**.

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

## 3. Jadwal Tunggal Aktif di T3 Code (`00:00–06:00 WIB`, Max Effort)

Hanya **1 jadwal harian** yang aktif di T3 Code, terikat ke thread worktree terisolasi (`auto-improve/nightly`) dengan model **`Orchestrator (Neon)`** (effort planner maksimal bawaan) dan opsi delegasi effort tertinggi (`gemini-4-neon` + `thought_level: "xhigh"`) lintas akun (`antigravity` / `antigravity_2`). Jika sesi pertama berhenti karena batas pemakaian, agen berikutnya atau perintah `/lanjut-build` akan langsung membaca `TASKS_STATE.md` dan `git status` untuk melanjutkan pekerjaan yang tertunda.

### Scheduled Task Aktif — Siklus Harian (`00:00 WIB`)
- **Title:** `Game Space Self-Improve — Harian 00:00–06:00 WIB (Max Effort)`
- **Schedule:** Fixed Time — **00:00** setiap hari (WIB)
- **Model & Effort:** `Orchestrator (Neon)` (max planner effort; delegasi sub-tugas menggunakan `gemini-4-neon` + `thought_level: xhigh` atau `gemini-pro-orchestrator-neon`)
- **Session Mode:** Fresh session per run pada thread worktree terisolasi (`bindToCurrentThread: true`, `freshSession: true`)

**Prompt aktif:**

```text
Kamu menjalankan siklus Self-Improve Otomatis Harian (jendela aktif 00:00–06:00 WIB, Effort Paling Tinggi) untuk proyek Game Space App (Xiaomi 11T / agate — hybrid Android Kotlin/Compose + Rust JNI/CLI).

ATURAN BATAS JAM KERJA (WAJIB DIPATUHI):
1. Cek waktu lokal terlebih dahulu dengan PowerShell: `Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz'`.
2. Jendela aktif HANYA 00:00–05:59 WIB. Jika jam lokal saat ini >= 06 (`(Get-Date).Hour -ge 6`), SEGERA BERHENTI tanpa mengubah atau meng-commit file apa pun.
3. Cek ulang jam lokal SEBELUM memulai setiap item:
   - Jika waktu >= 05:40 WIB (soft stop): DILARANG memulai item baru; langsung jalankan Final Gate (6 perintah Rust + Android sesuai GEMINI.md), isi `## RINGKASAN HASIL MALAM INI` dan set `Status Sesi: COMPLETED` di `TASKS_STATE.md`, commit `chore(nightly): finalize nightly relay summary`, lalu BERHENTI sebelum 06:00 WIB.
   - Jika waktu >= 05:55 WIB (hard cutoff): hentikan segera; jika ada perubahan belum terverifikasi di working tree, rollback aman (`git checkout -- .`), catat kondisi di `TASKS_STATE.md`, commit `TASKS_STATE.md`, dan BERHENTI sebelum 06:00 WIB.

LANGKAH WAJIB AWAL SESI & PEMULIHAN OTOMATIS:
1. Baca penuh GEMINI.md dan TASKS_STATE.md di root proyek. Patuhi seluruh aturan keamanan branch dan verifikasi tanpa pengecualian.
2. Pastikan branch Git aktif adalah `auto-improve/nightly` (`git branch --show-current`). DILARANG KERAS bekerja di `main`/`master`, menjalankan `git push`, atau menyentuh file sensitif (.env*, keystore.properties, local.properties, *.jks, *.keystore, *.p12).
3. Cek `git status --short` dan `git diff --stat`: jika masih ada item `[IN_PROGRESS]` atau perubahan menggantung dari sesi sebelumnya yang terhenti karena limit/error, pulihkan dan selesaikan item tersebut sampai lolos verifikasi penuh lalu atomic commit `fix(nightly): <deskripsi singkat>` (atau fail-safe 3x rollback `git checkout -- .` + `[SKIPPED]`).

TUGAS AUDIT & EKSEKUSI BERKELANJUTAN (EFFORT PALING TINGGI):
1. Lakukan audit mendalam pada codebase Android (`app/src/main/java/com/agate/gamebooster/**`) dan Rust (`src/**`) dengan prioritas GEMINI.md (memory/resource leak, UI/FPS lag, bug state/concurrency, error handling & hardware safety). Bila mendelegasikan sub-tugas audit/verifikasi paralel atau estafet lintas akun (`antigravity` / `antigravity_2`), wajib pakai effort tertinggi (`gemini-4-neon` dengan `options: { thought_level: "xhigh" }` atau `gemini-pro-orchestrator-neon`). Jangan pernah menurunkan ke low/medium atau model ringan.
2. Jika antrean hari ini belum dibuat (atau semua item wave sebelumnya sudah selesai dan waktu < 05:00 WIB), perbarui Metadata Sesi di `TASKS_STATE.md` dengan tanggal hari ini, set `Status Sesi: IN_PROGRESS`, dan tambahkan maksimal 6 item prioritas terverifikasi (`N-01` s/d `N-06`, urut P0 -> P1 -> P2). Commit antrean dengan `chore(nightly): plan nightly audit queue`.
3. Kerjakan item satu per satu secara berurutan (maksimal 1 `[IN_PROGRESS]` dalam 1 waktu), lengkapi/perbarui unit test bila memungkinkan, pastikan seluruh perintah verifikasi wajib di GEMINI.md lulus (Windows PowerShell 5.1: gunakan `;` dan cek `$LASTEXITCODE`, jangan `&&` atau `||`), lalu lakukan atomic commit `fix(nightly): <deskripsi singkat>` (atau fail-safe 3x rollback + `[SKIPPED]`).
4. Ulangi gelombang audit baru bila seluruh item selesai dan waktu masih < 05:00 WIB hingga memasuki soft stop 05:40 WIB. Jangan pernah menjalankan `git push`.
```

---

## 3B. Slash Command Otomatis: `/lanjut-build`

Workspace ini juga dilengkapi custom Antigravity skill [`.agents/skills/lanjut-build/SKILL.md`](./.agents/skills/lanjut-build/SKILL.md) yang aktif dengan mengetik **`/lanjut-build`** di chat:
- Memulihkan item `[IN_PROGRESS]` dan perubahan uncommitted yang tertinggal saat akun sebelumnya kehabisan kuota.
- Melanjutkan sisa antrean `[TODO]` di `TASKS_STATE.md`.
- Menjalankan seluruh 6 verifikasi resmi Rust + Android hingga `.\gradlew.bat assembleDebug`, otomatis mendiagnosa & memperbaiki error jika build/lint/test gagal, lalu membuat atomic commit di branch `auto-improve/nightly`.
- Sebagai alternatif bawaan untuk mode kerja ekstra menyeluruh manual, Anda juga dapat memakai `/goal`.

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
