---
name: lanjut-build
description: >-
  Use this skill when the user invokes /lanjut-build or asks to resume interrupted
  nightly self-improve work, recover pending uncommitted edits, fix build/lint/test
  failures, and run the full Rust and Android debug verification and APK build on
  the auto-improve/nightly branch.
---

# /lanjut-build — Lanjutkan Self-Improve & Auto-Fix Build Game Space

Skill ini memulihkan sesi yang terhenti (misalnya karena batas kuota, pergantian akun/sesi, atau kegagalan kompilasi) dan memastikan proyek **Game Space (Xiaomi 11T / `agate`)** lolos seluruh verifikasi Rust + Android hingga build APK Debug bersih.

## Langkah Eksekusi Wajib

1. **Cek Konteks, Branch, Jam & Keamanan:**
   - Baca [GEMINI.md](../../../GEMINI.md) dan [TASKS_STATE.md](../../../TASKS_STATE.md).
   - Pastikan branch aktif adalah `auto-improve/nightly` (`git branch --show-current`). Jika bukan, pindah ke `auto-improve/nightly`. **Dilarang** bekerja di `main`/`master`, menjalankan `git push`, atau menyentuh file sensitif (`.env*`, `keystore.properties`, `local.properties`, `*.jks`, `*.keystore`, `*.p12`).
   - Cek waktu lokal dengan PowerShell (`Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz'`). Jika dijalankan dalam jadwal otomatis malam (`00:00–05:59 WIB`), patuhi soft stop `05:40 WIB` dan hard stop `06:00 WIB`. Jika dipanggil manual oleh user di luar jam tersebut, tetap lanjutkan sampai seluruh verifikasi dan build selesai.

2. **Pulihkan Pekerjaan Terputus (`git status --short` & `git diff --stat`):**
   - Periksa apakah ada item `[IN_PROGRESS]` di `TASKS_STATE.md` dan/atau perubahan belum di-commit di working tree.
   - Jika ada perubahan menggantung: evaluasi `git diff`, lanjutkan perbaikan yang tertunda, pastikan unit test terkait diperbarui, lalu lanjut ke verifikasi penuh sebelum atomic commit (`fix(nightly): <deskripsi singkat>`).
   - Jika percobaan item yang sama sudah gagal 3x atau tidak dapat dilanjutkan dengan aman: rollback dengan `git checkout -- .`, tandai `[SKIPPED]` beserta alasan teknisnya di `TASKS_STATE.md`, dan commit `TASKS_STATE.md` (`chore(nightly): skip <ID> after 3 failed attempts`).

3. **Lanjutkan Sisa Antrean `[TODO]` (Jika Ada):**
   - Kerjakan item `[TODO]` yang tersisa di `TASKS_STATE.md` satu per satu dengan effort maksimal (maksimal 1 `[IN_PROGRESS]` pada satu waktu, verifikasi penuh sebelum setiap atomic commit).

4. **Auto-Build & Auto-Fix Penuh (Rust + Android):**
   - Jalankan seluruh 6 perintah verifikasi & build resmi berikut (pada Windows PowerShell 5.1, gunakan `;` dan cek `$LASTEXITCODE`, jangan gunakan `&&` atau `||`; pastikan `JAVA_HOME` mengarah ke JDK 17):
     1. `cargo clippy --all-targets -- -D warnings`
     2. `cargo clippy --target aarch64-linux-android --lib --bin gamespace_cli -- -D warnings`
     3. `cargo test`
     4. `.\gradlew.bat testDebugUnitTest`
     5. `.\gradlew.bat lintDebug`
     6. `.\gradlew.bat assembleDebug`
   - Jika salah satu perintah gagal (compile error, clippy warning, Android lint error, atau test failure): diagnosa akar masalahnya dari output error, perbaiki kode penyebabnya, lalu ulangi verifikasi hingga **semua 6 perintah keluar dengan exit code `0`** (terapkan fail-safe rollback setelah 3x gagal pada akar masalah yang sama).

5. **Finalisasi:**
   - Commit perbaikan yang lolos verifikasi secara atomik (`fix(nightly): <deskripsi singkat>`).
   - Perbarui `TASKS_STATE.md` (`## LOG ESTAFET` dan `## RINGKASAN HASIL MALAM INI` bila seluruh antrean selesai) lalu commit (`chore(nightly): finalize nightly relay summary`).
   - Pastikan `git status --short` bersih dan laporkan hasil 6 verifikasi serta commit terbaru tanpa menjalankan `git push`.
