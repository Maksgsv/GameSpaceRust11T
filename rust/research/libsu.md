# Replacing `libsu:core` with a Pure-Rust Persistent `su` Shell (`agate`, API 29+)

**Target scope:** Replacing `com.github.topjohnwu.libsu:core:5.2.2` ([app/build.gradle.kts](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/build.gradle.kts#L159)) as used by [RootManager.kt](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/src/main/java/com/agate/gamebooster/root/RootManager.kt) with a pure-Rust persistent interactive `su` session built on `std::process::Command` in [root_shell.rs](file:///C:/Users/Administrator/Documents/PureRustGameSpace/crates/gamespace-core/src/root_shell.rs) for Xiaomi 11T (`agate`, `arm64-v8a`, Android API 29+).

---

## 1. Exact `libsu:core:5.2.2` Semantics Used by `RootManager.kt`

`RootManager.kt` is the sole importer of `com.topjohnwu.superuser.Shell` in the reference app. Every behavior below must be preserved (or its divergence explicitly accounted for) in Rust:

| Capability | Reference Implementation (`RootManager.kt`) | Exact `libsu` 5.2.2 Behavior | Current Rust Status (`root_shell.rs`) |
| :--- | :--- | :--- | :--- |
| **Default builder & flags** | `Shell.Builder.create().setTimeout(10)` (`L28-L31`), `Shell.enableVerboseLogging = isDebuggable` (`L26`) | Flags are `0`: neither `FLAG_REDIRECT_STDERR`, `FLAG_MOUNT_MASTER`, nor `FLAG_NON_ROOT_SHELL` is set. `BuilderImpl` tries plain `su` and falls back to non-root `sh`. | Plain `su` across 7 candidate paths (`L395-L421`); never falls back to non-root `sh`. |
| **Separate `stdout` vs `stderr`** | Comment `L27`: keep `stdout`/`stderr` separate so linker/stderr noise never corrupts CLI JSON (`L159`, `L169`) | `Shell.cmd(c).exec()` captures `stdout` into `Result.out` while `StreamGobbler.ERR` concurrently drains `stderr` (preventing pipe stalls) without mixing it into `out`. (In `libsu` 6.0+, `FLAG_REDIRECT_STDERR` was deprecated in favor of `Job.to(out, err)`.) | `AgateShell-Out` and `AgateShell-Err` threads capture `stdout` and `stderr` into separate `Vec<String>`s (`L97-L98`, `L181-L235`). |
| **Exit status checks** | `execute()` checks `Shell.cmd(c).exec().isSuccess` (`L148-L149`); `readCommand` / `executeAndGetOutput` / `executeMerged` still return captured lines on non-zero exit (`L156-L189`) | `Result.isSuccess()` is `getCode() == 0`. If the shell is dead/closed or hits `IOException` (`EPIPE`) mid-job, `libsu` aborts the job and returns `Result.JOB_NOT_EXECUTED` (`-1`, `isSuccess == false`). | `success: code == 0` (`L321`); `read_command` / `execute_and_get_output` / `execute_merged` return lines regardless of exit code (`L124-L147`). **Gap:** `ShellExecResult::default()` yields `success: false, exit_code: 0` (`L93-L99`) instead of `-1`. |
| **Timeout (`10` s)** | `.setTimeout(10)` (`L30`) | **Shell creation/initialization timeout only** (`Future.get(timeout, SECONDS)` during `su` spawn, `shellCheck`, and initializers; default 20s, throws `NoShellException`). `libsu` does **not** impose a per-command execution timeout. | Enforces `10` s on spawn (`id -u`, `L244`) **and** on every command (`exec_framed`, `L263-L317`), plus a second `10` s on retry (`L491-L492`). |
| **`isRoot` / `isAppGrantedRoot` / state** | `isRootGranted()` (`L118-L143`): checks `Shell.getCachedShell()?.isRoot`, else `Shell.isAppGrantedRoot() ?: false`; never spawns a shell; suppresses `_rootState` writes while `rootRequestInFlight` | `getCachedShell()` is non-blocking (`null` if uncreated/closed). `isAppGrantedRoot()` returns nullable `Boolean` (`true` / `false` / `null` if unknown). `requestRootAsync` (`L45-L93`) coalesces concurrent callers via `pendingRootCallbacks`. | `RootState::{Unknown, Granted, Denied}` mirrors `Boolean?` (`L349-L353`); `is_root_granted()` is non-blocking (`L460-L462`). No built-in async callback coalescing; `self.state` mutex is held during blocking spawn/exec (`L424`, `L465`). |
| **Cached shell close/reopen** | Before `Shell.getShell(...)` (`L53-L58`, `L99-L105`), closes any cached shell where `!cached.isRoot` | Because `BuilderImpl` caches a non-root `sh` fallback when `su` fails, `cached.close()` is required to force `libsu` to re-attempt `su` after the user later grants root. Dead root shells are evicted by `MainShell` so the next `Shell.cmd()` opens a fresh shell. | Non-root shells are never cached (`L409-L413`). `request_root()` probes liveness with `true` and respawns on failure (`L425-L433`); `run_command()` reconnects when `shell.is_none()` (`L469-L478`). |
| **Merged `stdout`+`stderr` (`executeMerged`)** | `val out = ArrayList<String>(); val err = ArrayList<String>(); Shell.cmd(c).to(out, err).exec(); if (err.isEmpty()) out else out + err` (`L179-L189`) | Collects both streams separately and concatenates **all `stdout` lines followed by all `stderr` lines** (not chronologically interleaved `2>&1`, except where a caller explicitly writes `2>&1` as in `LiveLogger.kt:198-L201`). Used for `am start` (`SidebarToolsController.kt:521`) and diagnostics (`LiveLogger.kt:197`). | `ShellExecResult::merged()` (`L101-L110`) preserves exact `stdout`-then-`stderr` concatenation. |

---

## 2. Semantic Traps in a Pure-Rust Persistent `su` Shell

### Trap 1: Sentinel Framing, UUID/Nonce Collision, and Non-UTF-8 Reader Death
- **Predictable counter collision (`root_shell.rs:12, 251-257`):** `libsu` (`ShellImpl` + `StreamGobbler`) generates a random 128-bit `UUID.randomUUID()` sentinel so arbitrary command output cannot forge end-of-command markers. In contrast, `root_shell.rs` uses a predictable sequential counter (`__AGATE_OUT_1_RC:`, `__AGATE_ERR_1__`). Because `LiveLogger.kt:197-202` runs `logcat -d -v time -t 200 2>&1` and `dmesg 2>&1 | tail -n 60` through the persistent root shell, any logged line containing `__AGATE_OUT_<N>_RC:0` matches `parse_stdout_sentinel` (`L337-L342`) prematurely, returns the wrong exit code, and leaves trailing output in the pipe to corrupt every subsequent command.
- **Non-UTF-8 output kills reader threads permanently (`root_shell.rs:189-203, 217-231`):** Rust's `BufRead::read_line(&mut String)` returns `Err(io::ErrorKind::InvalidData)` on any malformed UTF-8 byte (common in `dmesg`, `logcat`, and raw `/proc` reads). Both `AgateShell-Out` and `AgateShell-Err` treat *any* `Err(_)` as EOF, send `None`, and exit their read loop—permanently severing the shell. Java's `InputStreamReader` in `libsu` replaces invalid bytes with `U+FFFD` and keeps reading. Rust must use `BufRead::read_until(b'\n', &mut Vec<u8>)` + `String::from_utf8_lossy`.
- **Line-boundary & syntax hijacking (`root_shell.rs:254-257`):**
  - Commands producing output without a trailing `\n` concatenate onto the sentinel line; `rfind` / `strip_suffix` (`L338, L345`) work safely *only* with an unguessable random nonce.
  - A `command` ending with a trailing backslash `\`, an unclosed quote, or an unterminated heredoc swallows `\n__agate_rc=$?\necho ...` as continuation/data, causing a guaranteed 10s hang.

### Trap 2: Stderr Pipe-Buffer Deadlock, Unbounded Channel Growth, and Inherited Pipe FDs
- **64 KiB Linux pipe deadlock:** Per Linux `pipe(7)`, default pipe capacity is 16 pages (`65,536` bytes on 4 KiB pages). Rust's `std::process` docs warn that reading `stdout` to completion before reading `stderr` (without concurrent draining) deadlocks permanently once the child writes >64 KiB to `stderr` (`write(2)` blocks before the shell ever reaches the `stdout` sentinel).
- **Concurrent readers + unbounded memory (`root_shell.rs:181-235`):** `root_shell.rs` avoids the classic pipe deadlock by spawning `AgateShell-Out` and `AgateShell-Err` threads (analogous to `libsu`'s `StreamGobbler.OUT`/`ERR`), **but** uses unbounded `mpsc::channel()`s. Because `exec_framed` waits solely on `stdout_rx` first (`L267-L290`) and only drains `stderr_rx` afterward (`L294-L317`), a noisy stderr producer buffers unlimited lines on the heap until OOM. Per-command line/byte caps or bounded draining are needed.
- **Large `stdin` write & grandchild FD inheritance:** Writing >64 KiB synchronously via `stdin.write_all` (`L258-L261`) can block if the shell stops reading stdin. Worse, if a command launches a background daemon without closing/redirecting FDs (`>/dev/null 2>&1 </dev/null`), the grandchild inherits the pipe write ends: `Child::kill()` sends `SIGKILL` only to the direct `su` PID, not its process group, leaving `AgateShell-Out`/`Err` blocked on open pipe ends until the grandchild exits. Using `CommandExt::process_group(0)` (on Unix) and signaling `-pgid` on timeout/teardown prevents orphaned hangs.

### Trap 3: NUL Byte Stripping in POSIX Single-Quoting and Raw `stdin` Payloads
- **C `argv` and `mksh` cannot carry `\0`:** Linux `execve(2)` and POSIX/Android `mksh` treat `\0` as C-string terminators (POSIX 2.2 / Portable Character Set). While `std::process::Command::arg` rejects embedded `\0` with `ErrorKind::InvalidInput` at `spawn()`, writing raw strings to a persistent shell's `stdin` bypasses `Command::arg` completely.
- **Lossy quoting vs unquoted raw commands (`RootManager.kt:40-43`, `root_shell.rs:14-29, 250`):**
  - `quote_shell_arg` strips `\0` before wrapping in single quotes (`'` → `'"'"'`), matching `RootManager.quoteShellArg` byte-for-byte. Because stripping is lossy (`"a\0b"` → `'ab'`, `"\0"` → `''`), callers must still validate non-empty/allowlisted paths and package names after sanitization.
  - `exec_framed(command, ...)` (`L250-L260`) writes `command` straight to `stdin` without checking for `\0`. Any raw `\0` in `command` can truncate the shell input buffer in `mksh` *before* `\n__agate_rc=$?` is parsed, dropping the sentinel and timing out the shell. `exec_framed` should reject or strip `\0` before writing to `stdin`.

### Trap 4: `set -e` (`errexit`), Subshell Exit-Code Propagation, and Persistent State Leakage
- **`set -e` terminates the persistent `su` process:** In a non-interactive shell reading stdin, POSIX `set -e` (`errexit`) immediately exits the shell on the first uncaught non-zero simple command—*before* `__agate_rc=$?` and the sentinels execute. The Rust side observes unexpected EOF (`shell stdout EOF`), not the command's exit code. Even if the command succeeds, `set -e` **persists** in the shell and kills `su` on the next normal non-zero command (e.g., `pkill`, `grep`, `test`).
- **Leaked shell state across commands:** In a persistent shell, `set -f`, `IFS`, `cd`, `umask`, `export`, and variables persist across calls. Notably, `build_usage_monitor_setup_command` (`root_shell.rs:60-73`) mutates `set -f` and `IFS=":"`; if anything aborts before `IFS="$OLD_IFS"; set +f`, all subsequent commands inherit colon `IFS` and disabled globbing. Similarly, an explicit `exit 0` inside `command` terminates `su` before sentinel emission, reporting failure instead of `0`.
- **Subshell `( ... )` isolation vs POSIX `errexit` subtlety:**
  - Wrapping each command in a subshell `( ... )` isolates `set -e`, `set -f`, `IFS`, `cd`, variables, and `exit N` from the persistent parent shell while preserving `$?`.
  - **POSIX trap:** Per IEEE Std 1003.1 (`set -e`), `errexit` is **ignored** inside any compound command or subshell whose exit status is tested by `if`, `while`, `until`, `&&`, `||`, or `!`. Therefore, if subshell wrapping is used, it must run as a standalone statement (`( <cmd>\n); __agate_rc=$?`), **never** `( <cmd> ) || ...`.
  - **Compatibility note:** `libsu` runs jobs in the main persistent shell (no subshell) so `cd`/`export` persist across jobs. In `Rework_Game_Space_Lite`, callers pass self-contained one-shot scripts rather than relying on cross-call `cd`/`export`; either isolate via `( ... )` (explicitly documenting stateless semantics) or forbid `set -e`/`exit` and reset `IFS`/`set +f` after every command.

### Trap 5: Broken Pipe (`EPIPE` / `SIGPIPE`) Recovery, Teardown Blocking, and Non-Idempotent Retries
- **`SIGPIPE` disposition in a Rust `cdylib` (`gamespace-jni`):** Standard Rust binaries set `SIGPIPE` to `SIG_IGN` in `std::rt::lang_start` so writes to a dead shell return `io::ErrorKind::BrokenPipe` (`EPIPE`). **A `cdylib` loaded via JNI never runs `lang_start`.** Android's Zygote/ART normally blocks/ignores `SIGPIPE`, preventing crashes inside app processes, but any standalone native harness or non-ART host thread with `SIG_DFL` will be **killed by `SIGPIPE`** on `self.stdin.write_all` (`L258`) unless `SIGPIPE` is explicitly ignored (`SIG_IGN`).
- **Blind retry of non-idempotent commands (`root_shell.rs:480-498`):** Unlike `libsu` (which never silently re-runs a failed job—it returns `JOB_NOT_EXECUTED = -1` and lets the *next* call spawn a fresh shell), `RootShellSession::run_command` catches **any** `exec_framed` error (including a 10s timeout or mid-script death after partial side effects) and blindly re-executes `command` on a fresh `su` shell. For non-idempotent commands (`am start`, daemon start, file writes, sysfs toggles), this causes duplicate side effects and doubles worst-case latency to 20s. Only pre-execution dead-shell detection (`child.try_wait()` returning `Some(_)` or an immediate `BrokenPipe` on a pre-flight liveness write) should transparently respawn before running `command`.
- **Blocking teardown, zombie reaping, and stale `RootState`:**
  - Rust does **not** reap `Child` on `Drop` (`std::process::Child` docs); `kill_and_reap` (`L328-L334`) properly calls `kill()` + `wait()`, **but** writes `b"exit\n"` synchronously to `self.stdin` first (`L329-L330`), which can block if the hung `su`'s stdin buffer is full. Drop `stdin` first, then `kill` (process group) and `wait`.
  - If the retry at `L491-L497` fails (e.g., root revoked in Magisk/KernelSU), `run_command` returns `ShellExecResult::default()` (`success: false, exit_code: 0`) **without** setting `guard.status = RootState::Denied`, leaving `is_root_granted() == true` until a later reconnect fails (`L474`).

### Trap 6: Magisk / KernelSU `--mount-master` vs Plain `su` (`agate`, API 29+)
- **Plain `su` vs `--mount-master` (`-M` / `-mm`):**
  - `RootManager.kt:28-31` does **not** set `Shell.FLAG_MOUNT_MASTER`, so `libsu` runs plain `su`.
  - In **MagiskSU**, plain `su` obeys the user's configured *Mount Namespace Mode* (`Global`, `Inherited`, or `Isolated`), whereas `su --mount-master` (`-M`, equivalent to `-t 0`) forces entry into PID 1's global mount namespace.
  - In **KernelSU**, `kernel/sucompat.c` intercepts `su` (typically `/system/bin/su`) and delegates to `ksud` (`userspace/ksud/src/su.rs`). Older KernelSU releases did **not** support `--mount-master` (official KernelSU docs prescribe `nsenter --mount=/proc/1/ns/mnt sh` / `nsenter -t 1 -m sh` for the global mount namespace), while newer `ksud` versions added `-M`/`--mount-master` flag handling for `libsu` compatibility. Unconditionally passing `--mount-master` without `libsu`'s fallback (`su --mount-master` → `su`) breaks older KernelSU and stock `su` binaries.
  - **Game Space Lite (`agate`) impact:** App commands touch `/sys/*`, `/proc/*`, `/data/adb/agate/*`, `settings`, `cmd appops`, `pm`, `dumpsys`, `am`, `logcat`, and `dmesg`—none perform system-wide bind/FUSE mounts requiring global mount namespace propagation. Plain `su` matches `RootManager.kt` and works across Magisk, KernelSU, and APatch.
- **Multi-path probing triggers duplicate denials and 70s stalls (`root_shell.rs:395-421`):** `spawn_su_shell` loops over 7 paths (`su`, `/system/bin/su`, `/sbin/su`, `/debug_ramdisk/su`, `/su/bin/su`, `/data/adb/ksu/bin/su`, `/data/adb/ap/bin/su`) even when the first `su` binary **existed** and denied root or timed out (and `"su"` via `PATH` typically aliases `/system/bin/su` or `/debug_ramdisk/su`). This can trigger multiple Magisk/KernelSU permission prompts/denials and block `self.state` for up to `7 × 10s = 70s`. Only `io::ErrorKind::NotFound` (missing executable) should advance to fallback paths, and duplicate resolved paths should be skipped.

---

## 3. Recommended Hardening Checklist for `root_shell.rs`

1. **Random 128-bit nonce sentinel:** Replace monotonic `CMD_SEQ` markers with a per-shell or per-command CSPRNG hex/UUID token (e.g., from `/dev/urandom` or `getrandom`) and reject/strip `\0` in `exec_framed`.
2. **Lossy byte-based line reading:** Switch `AgateShell-Out` / `AgateShell-Err` from `read_line(&mut String)` to `read_until(b'\n', &mut Vec<u8>)` + `String::from_utf8_lossy` with a per-command buffer cap.
3. **Failure semantics & safe retry:** Set `ShellExecResult::default()` (or failed-exec constructor) to `exit_code: -1` (`JOB_NOT_EXECUTED`), drop `guard.status` to `Denied` when respawn fails on revoked root, and only retry automatically when `child.try_wait()` or immediate `BrokenPipe` proves the command never began executing.
4. **Process-group teardown & `SIGPIPE` safety:** Put `su` in its own process group (`CommandExt::process_group(0)`), drop `stdin` *before* signaling `-pgid` + `wait()` in `kill_and_reap`, and ensure `SIGPIPE` is `SIG_IGN` outside ART.
5. **Single-shot `su` resolution:** Keep plain `su` (matching `RootManager.kt`), advance to fallback paths only on `ErrorKind::NotFound`, and document/decide stateless `( ... )` subshell wrapping vs explicit `IFS`/`set +f` discipline.

---

## 4. Primary Sources

- **Reference & Target Codebase:**
  - [RootManager.kt](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/src/main/java/com/agate/gamebooster/root/RootManager.kt) (lines 23–190)
  - [app/build.gradle.kts](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/build.gradle.kts#L159) (`com.github.topjohnwu.libsu:core:5.2.2`)
  - [SidebarToolsController.kt](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/src/main/java/com/agate/gamebooster/kernel/SidebarToolsController.kt#L514-L525) & [LiveLogger.kt](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/src/main/java/com/agate/gamebooster/service/LiveLogger.kt#L194-L204)
  - [root_shell.rs](file:///C:/Users/Administrator/Documents/PureRustGameSpace/crates/gamespace-core/src/root_shell.rs) (lines 1–500)
- **`topjohnwu/libsu` (GitHub & Javadoc):**
  - `Shell.java`: https://github.com/topjohnwu/libsu/blob/master/core/src/main/java/com/topjohnwu/superuser/Shell.java
  - `BuilderImpl.java`: https://github.com/topjohnwu/libsu/blob/master/core/src/main/java/com/topjohnwu/superuser/internal/BuilderImpl.java
  - `ShellImpl.java`: https://github.com/topjohnwu/libsu/blob/master/core/src/main/java/com/topjohnwu/superuser/internal/ShellImpl.java
  - `MainShell.java`: https://github.com/topjohnwu/libsu/blob/master/core/src/main/java/com/topjohnwu/superuser/internal/MainShell.java
  - `internal/` (`StreamGobbler`, `JobImpl`, `ResultImpl`): https://github.com/topjohnwu/libsu/tree/master/core/src/main/java/com/topjohnwu/superuser/internal
  - `CHANGELOG.md` (`5.2.2`, `6.0.0` `FLAG_REDIRECT_STDERR` deprecation): https://github.com/topjohnwu/libsu/blob/master/CHANGELOG.md
  - `libsu` Javadoc: https://topjohnwu.github.io/libsu/
- **Magisk, KernelSU, & AOSP:**
  - Magisk `su` tool documentation (`-M, --mount-master`, `-t 0`): https://github.com/topjohnwu/Magisk/blob/master/docs/tools.md
  - KernelSU repository (`sucompat` / `ksud`) & official mount-namespace docs (`nsenter --mount=/proc/1/ns/mnt sh`): https://github.com/tiann/KernelSU and https://kernelsu.org/
  - AOSP `app_process` / ART `SIGPIPE` handling: https://android.googlesource.com/
- **Rust Standard Library, Linux, & POSIX:**
  - `std::process::Command`: https://doc.rust-lang.org/std/process/struct.Command.html
  - `std::process::Child` (`kill`, `wait`, `wait_with_output`, zombie cleanup): https://doc.rust-lang.org/std/process/struct.Child.html
  - `std::process::Stdio`: https://doc.rust-lang.org/std/process/struct.Stdio.html
  - `std::io::BufRead::read_line` (`ErrorKind::InvalidData` on invalid UTF-8): https://doc.rust-lang.org/std/io/trait.BufRead.html#method.read_line
  - `std::os::unix::process::CommandExt` (`process_group`, `pre_exec`): https://doc.rust-lang.org/std/os/unix/process/trait.CommandExt.html
  - Rust `SIGPIPE` / `cdylib` behavior: https://github.com/rust-lang/rust/issues/62569 and https://github.com/rust-lang/rust/issues/97889
  - Linux `pipe(7)` (65,536-byte capacity, `PIPE_BUF`, `SIGPIPE`/`EPIPE`): https://man7.org/linux/man-pages/man7/pipe.7.html
  - IEEE Std 1003.1 (POSIX) Shell Command Language (`2.2 Quoting`, `set -e`, `<NUL>`): https://pubs.opengroup.org/onlinepubs/9699919799/utilities/V3_chap02.html
