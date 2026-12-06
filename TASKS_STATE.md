# TASKS_STATE.md — Status Estafet Nightly Auto-Improve Relay

File ini adalah papan status estafet bersama untuk siklus **Nightly Autonomous Auto-Improve Relay** pada jendela aktif **00:00–06:00 WIB** (1 jadwal harian mulai **00:00 WIB**, **hard stop 06:00 WIB**, mendukung lanjutan otomatis & `/lanjut-build`) pada branch `auto-improve/nightly`.
Baca dan patuhi seluruh aturan pada [GEMINI.md](./GEMINI.md) sebelum memodifikasi kode atau mengubah status di file ini.

---

## METADATA SESI

- **Tanggal Sesi:** Belum berjalan (Setup Awal)
- **Branch Aktif:** `auto-improve/nightly`
- **Status Sesi:** `READY` — Menunggu jadwal otomatis `00:00 WIB` (Hard Stop `06:00 WIB`)
- **Agen Terakhir:** Setup Awal
- **Commit Terakhir:** `chore: setup nightly autonomous relay workflow`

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

> *Belum ada item aktif. Siklus otomatis akan mengisi maksimal 6 item prioritas per wave (`N-01` .. `N-06`) mulai pukul `00:00 WIB` hingga batas `06:00 WIB`.*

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
