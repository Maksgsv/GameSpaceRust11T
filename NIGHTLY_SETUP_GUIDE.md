# NIGHTLY_SETUP_GUIDE.md — Panduan Setup T3 Code Nightly Relay

Panduan ini menjelaskan arsitektur jadwal **Nightly Autonomous Auto-Improve Relay** yang aktif otomatis pada jendela **00:00–06:00 WIB** (mulai **00:00 WIB**, estafet **03:00 WIB**, finalizer **05:45 WIB**, **hard stop 06:00 WIB**) menggunakan **effort paling tinggi** (`Orchestrator (Neon)` + delegasi `thought_level: xhigh` lintas akun `antigravity` & `antigravity_2`) pada proyek **Game Space (Xiaomi 11T / `agate`)**.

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

## 3. Jadwal Otomatis Aktif di T3 Code (`00:00–06:00 WIB`, Max Effort)

Seluruh jadwal dijalankan otomatis melalui fitur **Scheduled Tasks** T3 Code yang terikat ke thread worktree terisolasi (`auto-improve/nightly`) dengan model **`Orchestrator (Neon)`** (effort planner maksimal bawaan) dan opsi delegasi effort tertinggi (`gemini-4-neon` + `thought_level: "xhigh"`) pada `antigravity` maupun `antigravity_2`:

### Scheduled Task 1 — Mulai Siklus & Audit Mendalam (`00:00 WIB`)
- **Title:** `Game Space Self-Improve — Mulai 00:00 WIB (Max Effort)`
- **Schedule:** Fixed Time — **00:00** setiap hari (WIB)
- **Model & Effort:** `Orchestrator (Neon)` (max planner effort; delegasi sub-tugas menggunakan `gemini-4-neon` + `thought_level: xhigh` atau `gemini-pro-orchestrator-neon`)
- **Session Mode:** Fresh session per run pada thread worktree terisolasi (`bindToCurrentThread: true`, `freshSession: true`)

**Prompt aktif:**

```text
Kamu menjalankan Siklus 1 Self-Improve Otomatis (00:00–06:00 WIB, Effort Maksimal) untuk proyek Game Space App (Xiaomi 11T / agate — hybrid Android Kotlin/Compose + Rust JNI/CLI).

ATURAN BATAS JAM KERJA (WAJIB DIPATUHI):
1. Cek waktu lokal terlebih dahulu dengan PowerShell: `Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz'`.
2. Jendela aktif HANYA 00:00–05:59 WIB. Jika jam lokal saat ini >= 06 (`(Get-Date).Hour -ge 6`), SEGERA BERHENTI tanpa mengubah atau meng-commit file apa pun.
3. Sebelum memulai setiap item, cek ulang jam lokal:
   - Jika waktu >= 05:40 WIB: DILARANG memulai item baru; jalankan Final Gate (6 perintah), tulis `## RINGKASAN HASIL MALAM INI` dan set `Status Sesi: COMPLETED` di `TASKS_STATE.md`, commit `chore(nightly): finalize nightly relay summary`, lalu BERHENTI sebelum 06:00 WIB.
   - Jika waktu >= 05:55 WIB: hentikan segera; jika ada perubahan belum terverifikasi di working tree, rollback (`git checkout -- .`), catat kondisi di `TASKS_STATE.md`, commit `TASKS_STATE.md`, dan BERHENTI.

LANGKAH WAJIB AWAL SESI:
1. Baca penuh GEMINI.md dan TASKS_STATE.md di root proyek. Patuhi seluruh aturan keamanan branch dan verifikasi tanpa pengecualian.
2. Pastikan branch Git aktif adalah `auto-improve/nightly` (`git branch --show-current`). DILARANG KERAS bekerja di `main`/`master`, menjalankan `git push`, atau menyentuh file sensitif (.env*, keystore.properties, local.properties, *.jks, *.keystore, *.p12).
3. Cek `git status --short` dan rapikan atau tangani sisa perubahan kotor jika ada.

TUGAS AUDIT & EKSEKUSI (EFFORT PALING TINGGI):
1. Lakukan audit mendalam Android (`app/src/main/java/com/agate/gamebooster/**`) dan Rust (`src/**`) dengan prioritas GEMINI.md (memory/resource leak, UI/FPS lag, state/concurrency, error handling & hardware safety). Bila mendelegasikan sub-tugas audit/verifikasi paralel atau estafet lintas akun (`antigravity` / `antigravity_2`), wajib pakai effort tertinggi (`gemini-4-neon` dengan `options: { thought_level: "xhigh" }` atau `gemini-pro-orchestrator-neon`).
2. Reset antrean malam sebelumnya di `TASKS_STATE.md`, isi tanggal hari ini, set `Status Sesi: IN_PROGRESS`, dan tambahkan maksimal 6 item prioritas terverifikasi (`N-01` s/d `N-06`). Commit antrean dengan `chore(nightly): plan nightly audit queue`.
3. Kerjakan satu per satu (maksimal 1 `[IN_PROGRESS]`), lengkapi unit test, loloskan verifikasi wajib GEMINI.md (PowerShell 5.1: gunakan `;` dan cek `$LASTEXITCODE`, jangan `&&`/`||`), lalu atomic commit `fix(nightly): <deskripsi singkat>` (atau fail-safe 3x rollback + `[SKIPPED]`).
4. Jika seluruh item selesai sebelum 05:00 WIB, mulai gelombang audit berikutnya (maks 6 item baru) dan lanjutkan hingga soft stop 05:40 WIB. Sebelum berakhir, perbarui `## LOG ESTAFET (AGENT 1 -> AGENT 2)` di `TASKS_STATE.md`. Jangan pernah `git push`.
```

---

### Scheduled Task 2 — Estafet Tengah Malam & Lanjutan (`03:00 WIB`)
- **Title:** `Game Space Self-Improve — Estafet 03:00 WIB (Max Effort)`
- **Schedule:** Fixed Time — **03:00** setiap hari (WIB)
- **Model & Effort:** `Orchestrator (Neon)` (max planner effort; delegasi sub-tugas menggunakan `gemini-4-neon` + `thought_level: xhigh` atau `gemini-pro-orchestrator-neon`)
- **Session Mode:** Fresh session per run pada thread worktree terisolasi (`bindToCurrentThread: true`, `freshSession: true`)

**Prompt aktif:**

```text
Kamu menjalankan Siklus Estafet 03:00 WIB (jendela aktif 00:00–06:00 WIB, Effort Maksimal) untuk proyek Game Space App (Xiaomi 11T / agate — hybrid Android Kotlin/Compose + Rust JNI/CLI).

ATURAN BATAS JAM KERJA (WAJIB DIPATUHI):
1. Cek waktu lokal terlebih dahulu: `Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz'`. Jika `(Get-Date).Hour -ge 6`, SEGERA BERHENTI tanpa mengubah apa pun.
2. Sebelum memulai setiap item, cek jam lokal: soft stop memulai item baru pada `05:40 WIB` (langsung Final Gate + ringkasan + commit final), hard cutoff `05:55 WIB` (rollback perubahan menggantung, catat di `TASKS_STATE.md`, berhenti sebelum `06:00 WIB`).

LANGKAH PEMULIHAN & EKSEKUSI:
1. Baca penuh GEMINI.md dan TASKS_STATE.md. Pastikan branch aktif adalah `auto-improve/nightly` dan working tree bebas file sensitif. Jangan pernah `git push`.
2. Jika `TASKS_STATE.md` sudah berstatus `COMPLETED` untuk tanggal hari ini dan waktu >= `05:00 WIB` serta `git status --short` bersih, langsung berhenti. Jika waktu < `05:00 WIB`, lakukan gelombang audit tambahan (maks 6 item) dan eksekusi hingga `05:40 WIB`.
3. Cek `git status --short` dan `git diff --stat`: pulihkan item `[IN_PROGRESS]` yang terputus limit/turn (lanjutkan sampai lolos verifikasi + atomic commit, atau fail-safe rollback + `[SKIPPED]` jika rusak/gagal 3x).
4. Selesaikan seluruh sisa item `[TODO]` secara berurutan dengan effort maksimal (bila mendelegasikan ke `antigravity` / `antigravity_2`, gunakan `gemini-4-neon` `thought_level: "xhigh"` atau `gemini-pro-orchestrator-neon`), aturan PowerShell 5.1 (pakai `;`, bukan `&&`), dan atomic commit `fix(nightly): <deskripsi singkat>`.
5. Setelah semua selesai atau memasuki >= `05:40 WIB`, jalankan Final Gate lengkap (6 perintah Rust + Android), perbarui `## LOG ESTAFET (AGENT 1 -> AGENT 2)` & `## RINGKASAN HASIL MALAM INI`, set `Status Sesi: COMPLETED`, lalu commit `chore(nightly): finalize nightly relay summary`.
```

---

### Scheduled Task 3 — Finalizer & Hard-Stop Guard (`05:45 WIB`)
- **Title:** `Game Space Self-Improve — Finalizer & Stop 06:00 WIB`
- **Schedule:** Fixed Time — **05:45** setiap hari (WIB)
- **Model & Effort:** `Orchestrator (Neon)`
- **Session Mode:** Fresh session per run pada thread worktree terisolasi (`bindToCurrentThread: true`, `freshSession: true`)

**Prompt aktif:**

```text
Kamu adalah Finalizer & Hard-Stop Guard (05:45 WIB, batas mutlak berhenti 06:00 WIB) untuk Game Space App di branch `auto-improve/nightly`.

1. Cek waktu lokal: `Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz'`. Jika `(Get-Date).Hour -ge 6`, SEGERA BERHENTI tanpa mengubah apa pun.
2. Baca GEMINI.md dan TASKS_STATE.md, lalu cek `git branch --show-current` dan `git status --short`.
3. Jika `TASKS_STATE.md` sudah berstatus `COMPLETED` untuk tanggal hari ini DAN `git status --short` bersih, langsung selesai tanpa perubahan apa pun.
4. Jika belum selesai: DILARANG memulai item `[TODO]` baru. Jika ada perubahan kode setengah jalan di working tree, rollback dengan `git checkout -- .` dan kembalikan item `[IN_PROGRESS]` ke `[TODO]` dengan catatan handoff.
5. Jika waktu masih < `05:54 WIB`, jalankan Final Gate verification (6 perintah Rust + Android sesuai GEMINI.md) sepanjang tidak melewati `05:58 WIB`.
6. Isi `## RINGKASAN HASIL MALAM INI` & `## LOG ESTAFET (AGENT 1 -> AGENT 2)` di `TASKS_STATE.md`, set `Status Sesi: COMPLETED (Stopped at 06:00 WIB limit)`, commit `chore(nightly): finalize nightly relay summary`, lalu BERHENTI sebelum `06:00 WIB`. Jangan pernah `git push`.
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
