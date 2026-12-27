# Research: `kotlinx.coroutines` vs. Thin Kotlin Shell + Pure-Rust JNI (`std::thread` / `Condvar` / Channels)

**Context:** Supports [ADR-004](../DECISIONS.md) for the `PureRustGameSpace` whole-app port of `Rework_Game_Space_Lite` (`kotlinx-coroutines-android:1.7.3`, `jni = "0.21"`, Rust MSRV `1.83`, target `aarch64-linux-android` API 29+).

**Decision Summary:** Keep structured-concurrency lifecycle orchestration (`CoroutineScope`, `SupervisorJob`, `Dispatchers.Main`/`Main.immediate`, `Dispatchers.IO`, `StateFlow`, `suspend`) in the thin Kotlin Android shell. Port sequential domain logic as pure synchronous Rust JNI functions returning values, and isolate continuous native execution (macro/swipe timing, serial uinput pipe I/O, guard watchdog) onto lightweight `std::thread` + `Condvar` + `std::sync::mpsc` workers—with **no `tokio` runtime** and **no JNI callbacks from Rust worker threads**.

---

## 1. Current `kotlinx.coroutines` Usage in `Rework_Game_Space_Lite`

Source audit (`app/build.gradle.kts:161` pins `org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3`):

- **`mapping/TouchEngine.kt` (lines 1–180, 207–720):**
  - Uses a single-thread `Executors.newSingleThreadExecutor` ("TouchEngine-SerialIO") wrapped via `asCoroutineDispatcher()` (`lines 51–54`) for ordered uinput I/O, paired with `rootJob = SupervisorJob()`, `engineScope = CoroutineScope(Dispatchers.Default + rootJob)` (`lines 56–57`), and a replaceable child `runSupervisor: CompletableJob = SupervisorJob(rootJob)` (`line 60`, swapped under `synchronized(engineLock)` in `lines 100–103`, `653–657`).
  - Uses `synchronized(slotLock)` (`lines 62, 94, 626, 645, 674`) alongside atomic `slotGeneration` (`line 64`) to fence stale coroutine dispatches.
  - Uses `delay(...)`, `isActive`, and `currentCoroutineContext().ensureActive()` for rapid-fire, swipe pacing, and macro scripts (`lines 211–222, 306, 326, 411–475`).
  - Wraps touch-up cleanup in `withContext(ioDispatcher + NonCancellable)` (`lines 371, 519, 537`) and `engineScope.launch(ioDispatcher + NonCancellable)` (`line 600`), while defensively rethrowing `CancellationException` before broad `catch (e: Exception)` (`lines 139–141, 155–157, 376–378, 523–525, 540–542, 587–589, 605–607, 688–690`).
  - Exposes daemon errors via `UinputTouchInjector.daemonErrorFlow: StateFlow<String?>` (`TouchEngine.kt:90`, `UinputTouchInjector.kt:252–253`).
- **`service/TelemetryCollector.kt` (lines 209–265):**
  - Holds `private val _telemetry = MutableStateFlow(TelemetryData())` / `val telemetry: StateFlow<TelemetryData>` (`lines 225–226`) and a single `var job: Job?` (`line 228`).
  - `start(intervalMs)` launches `scope.launch(Dispatchers.IO)` (`line 234`) looping `while (isActive)` (`line 236`), gating on Android's `PowerManager.isInteractive` (`line 237`), invoking synchronous sampling (`collectTelemetry(state)`, `line 239`), assigning `_telemetry.value = data` (`line 240`), rethrowing `CancellationException` (`lines 241–242`) before logging generic `Exception` (`lines 243–245`), and sleeping via `delay(safeIntervalMs)` (`line 247`). `stop()` cancels the job (`lines 252–255`).
- **Service & UI Coordinators (`GameBoosterApp.kt`, `GameDetectorService.kt`, `FloatingOverlayService.kt`, `DashboardStateHolder.kt`):**
  - `CoroutineScope(SupervisorJob() + Dispatchers.IO)` for process-wide boot/cleanup (`GameBoosterApp.kt:22`, `GameDetectorService.kt:50`).
  - `CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)` for Android `Service` UI/state coordination (`GameDetectorService.kt:28`, `FloatingOverlayService.kt:52`).
  - `kotlinx.coroutines.sync.Mutex` for serialized suspending workflows (`transitionMutex`, `sessionLifecycleMutex` in `GameDetectorService.kt:29,49`; `mappingOpMutex`, `tuningMutex`, `audioMutex` in `FloatingOverlayService.kt:45,60`).

---

## 2. Boundary Split: Thin Kotlin Shell vs. Pure-Rust Core

| Construct / Concern | Where It Lives | Rationale & Target Implementation |
|---|---|---|
| `CoroutineScope` + `SupervisorJob` | **Kotlin Shell** | Ties async work to Android `Activity`/`Service`/`Application` lifecycles so one child failure does not cancel sibling jobs ([Kotlin Exception Handling][kotlin-exc], [SupervisorJob API][kotlin-sup]). |
| `Dispatchers.Main` / `Main.immediate` | **Kotlin Shell** | Backed by Android `Looper`/`Handler` via `kotlinx-coroutines-android`; `immediate` avoids redundant `Handler.post` when already on the UI thread ([kotlinx-coroutines-android][gh-android], [MainCoroutineDispatcher.immediate][kotlin-main-imm]). |
| `StateFlow` / `MutableStateFlow` | **Kotlin Shell** | Built-in conflation + structural equality (`Any.equals`) matches Jetpack Compose state observation without waking UI on identical telemetry snapshots ([StateFlow API][kotlin-sf]). |
| `Dispatchers.IO` polling / offloading | **Kotlin Shell** | Elastic blocking thread pool (default `max(64, CPU cores)`) ideal for calling **blocking synchronous JNI entry points** off the UI thread without spawning a second Rust thread pool ([Dispatchers.IO API][kotlin-io]). |
| `suspend` orchestration & `Mutex` across Android IPC/UI | **Kotlin Shell** | Coordinates Android `PowerManager`, `WindowManager`, `UsageStatsManager`, and Compose state transitions (`TelemetryCollector.kt:234–249`, `FloatingOverlayService.kt:200–226`). |
| Parsers, math, config, telemetry collection, root shell, macro DSL | **Rust Synchronous JNI** | Pure or mutex-guarded synchronous functions called from Kotlin `Dispatchers.IO`; return primitives/JSON strings/filled `JLongArray` directly (`crates/gamespace-jni/src/lib.rs:74–188`). |
| Continuous timing & ordered hardware I/O (`TouchEngine`, uinput pipe, guard daemon) | **Rust `std::thread` + `Condvar` + `mpsc`** | Eliminates JVM GC/coroutine jitter on 8 ms swipe frames and 24 ms tap holds; `CancelSignal` (`Mutex<bool>` + `Condvar::wait_timeout`) replaces `delay` + `Job.cancel`, and a single `"TouchEngine-SerialIO"` thread consuming `mpsc::Receiver<IoCmd>` replaces `serialExecutor.asCoroutineDispatcher()` (`crates/gamespace-core/src/touch_engine.rs:508–660`). |

### Concrete Contrast: `TelemetryCollector` & `TouchEngine`
1. **`TelemetryCollector`:** Keep the 1-second `scope.launch(Dispatchers.IO)` loop, `PowerManager.isInteractive` check, `CancellationException` rethrow, `delay(safeInterval)`, and `MutableStateFlow<TelemetryData>` in Kotlin (`PureRustGameSpace/app/.../TelemetryCollector.kt:30–76`). Move sysfs, `/proc/meminfo`, SurfaceFlinger parsing, and FPS calculation behind one synchronous JNI call (`nativeTelemetryCollectJson` / `nativeReadTelemetry`).
2. **`TouchEngine`:** Replace the 721-line coroutine scheduler with a ~94-line Kotlin facade (`PureRustGameSpace/app/.../TouchEngine.kt:13–94`) exposing `StateFlow<String?>` by polling `nativeTouchEngineLastError()` on boundary calls, while Rust owns the `"TouchEngine-SerialIO"` `mpsc` thread, `AtomicU64` `slot_gen` fence, and `Condvar`-interruptible worker threads (`crates/gamespace-core/src/touch_engine.rs:547–660`).

---

## 3. Five Semantic Traps & Mitigations

### Trap 1: `CancellationException` Rethrow vs. Broad `catch (e: Exception)` (and `NonCancellable` Misuse)
- **Semantics:** In `kotlinx.coroutines`, cancellation is cooperative and signaled by throwing `CancellationException` (`IllegalStateException` subclass). Coroutine machinery treats `CancellationException` as normal completion—not failure—and does not propagate it to parent jobs or `CoroutineExceptionHandler` ([Kotlin Cancellation][kotlin-cancel], [Kotlin Exception Handling][kotlin-exc]).
- **Trap A (Swallowing cancellation):** Broad `catch (e: Exception)` or Kotlin `runCatching { ... }` catches `CancellationException` too, creating zombie loops that ignore `Job.cancel()`. Every polling or JNI wrapper loop on `Dispatchers.IO` **must** rethrow it before handling other errors (as done in `Rework_Game_Space_Lite/TelemetryCollector.kt:241–245`, `TouchEngine.kt:139–141`, and `GameDetectorService.kt:106,141` via `.onFailure { if (it is CancellationException) throw it }`).
- **Trap B (`NonCancellable` misuse in `Rework_Game_Space_Lite/TouchEngine.kt`):**
  - `NonCancellable` is strictly intended for `withContext(NonCancellable)` inside `finally` cleanup blocks. Passing it to a builder (`engineScope.launch(ioDispatcher + NonCancellable)` at `TouchEngine.kt:600`) **severs parent-child structured concurrency**, so `engineScope.cancel()` neither cancels nor awaits that child ([NonCancellable API][kotlin-noncancel]).
  - Combining a dispatcher with `NonCancellable` in one call (`withContext(ioDispatcher + NonCancellable)` at `TouchEngine.kt:371,519,537`) violates prompt cancellation on dispatcher return; official docs specify wrapping `withContext(NonCancellable) { withContext(ioDispatcher) { ... } }` instead ([NonCancellable API][kotlin-noncancel]).
  - **Porting payoff:** Moving `TouchEngine`'s serial I/O queue to a dedicated Rust `mpsc` thread eliminates `NonCancellable` entirely: `Up`/`SimUp` commands are simply enqueued synchronously and drained deterministically before `Shutdown`.
- **Trap C (Uninterruptible JNI inside `Dispatchers.IO`):** Cancellation does **not** interrupt a native Rust JNI call in flight; cancellation only takes effect when control returns to Kotlin and hits a suspension point (`delay`, `ensureActive`, `withContext`). Therefore, synchronous JNI calls invoked from coroutines must have bounded timeouts (e.g., `READY_TIMEOUT_MS = 2500` in `touch_engine.rs:26`, bounded `recv_timeout` loops in `touch_engine.rs:127–149`).

### Trap 2: JNI Thread Attachment (`AttachCurrentThread`) vs. Pure Synchronous Value-Returning Calls
- **Semantics:** `JNIEnv*` is strictly thread-local and cannot be shared across threads. Native OS threads spawned by Rust (`std::thread::spawn`) have no `JNIEnv` until attached via `JavaVM::AttachCurrentThread` (or `AttachCurrentThreadAsDaemon`), which allocates a `java.lang.Thread` object and adds it to the main `ThreadGroup` ([Android JNI Tips][android-jni]).
- **Failure modes of attaching Rust threads to ART:**
  1. **Process abort on exit:** Every attached native thread **must** call `DetachCurrentThread` before terminating; on Android ART, exiting an attached native thread without detaching **aborts the entire VM process** ([Android JNI Tips][android-jni]).
  2. **Local reference table leaks:** On long-lived attached threads (e.g., `jni::JavaVM::attach_current_thread_permanently` in `jni 0.21`), JNI local references are not automatically freed until thread detach or an explicit local frame pop (`with_local_frame` / `DeleteLocalRef`), risking ART local-reference table overflow inside loops ([Android JNI Tips][android-jni], [jni 0.21 JavaVM][jni-vm]).
  3. **Scoped vs. permanent guard complexity & `AttachGuard` lifetimes:** In `jni = "0.21"` (workspace version in `Cargo.toml:21`), `JavaVM::attach_current_thread()` returns an RAII `AttachGuard<'_>` that binds `JNIEnv` lifetimes and detaches on drop, while `attach_current_thread_permanently()` registers a TLS destructor (mirroring Android's `pthread_key_create` guidance) ([jni 0.21 JavaVM][jni-vm], [jni 0.21 AttachGuard][jni-guard], [Android JNI Tips][android-jni]). Additionally, `attach_current_thread_as_daemon` has platform-specific shutdown hazards and was deprecated/removed in newer `jni` releases.
  4. **Bootstrap `ClassLoader` trap:** Native-attached threads have no app stack frames, so `FindClass` falls back to the system `ClassLoader` and fails to find app classes (`com.agate.gamebooster.*`) unless class references were cached as `GlobalRef` in `JNI_OnLoad` ([Android JNI Tips][android-jni]).
- **Architecture Rule:** **Do not attach Rust worker threads to the JVM (`0` uses of `JavaVM::attach_current_thread*` in `crates/gamespace-jni`).** Keep all JNI calls unidirectional (Kotlin -> Rust) returning values (primitives, JSON `jstring`, or writing caller-allocated `JLongArray`, wrapped in `std::panic::catch_unwind` as in `crates/gamespace-jni/src/lib.rs:75–188`). Rust background threads communicate only via Rust atomics/mutexes/channels and are polled or queried from Kotlin coroutines (`TouchEngine.kt:31–41`, `TelemetryCollector.kt:64–76`).

### Trap 3: Lock Ordering Across JNI Boundaries
- **Semantics:** Holding a Kotlin/JVM lock (`synchronized(...)` monitor or `kotlinx.coroutines.sync.Mutex`) while calling into a JNI function that acquires a Rust `std::sync::Mutex` creates a cross-runtime lock graph invisible to static analyzers on either side.
- **Classic AB-BA deadlock scenarios:**
  1. **Cross-boundary callback cycle:** Thread A holds Kotlin lock `K` -> enters JNI -> blocks on Rust `Mutex R`; Thread B (if ever attached) holds `R` -> calls back into Kotlin -> blocks on `K`. Keeping JNI strictly value-returning (Trap 2) structurally eliminates the `R -> K` edge.
  2. **Same-process Rust lock hierarchy:** Inside `AgateRuntime` (`crates/gamespace-jni/src/runtime.rs:29–40`), multiple coarse `std::sync::Mutex` fields exist (`kernel`, `config`, `mapping_store`, `touch_bounds`, `touch_engine`, `gyro_estimator`), plus `TouchEngine`'s inner `slots` / `state_lock` / `macro_cache` (`touch_engine.rs:604–607`). Establish a strict single-lock or documented acquisition order (e.g., snapshot/drop `config` or `kernel` lock before formatting/JNI array writes—note `lib.rs:173–178` drops `km` before calling `env.set_long_array_region`).
  3. **Holding Kotlin `synchronized` across blocking JNI or `Dispatchers.Main`:** Never invoke blocking Rust JNI (root shell I/O, sysfs reads, daemon wait) inside a Kotlin `synchronized` block or on `Dispatchers.Main`; release Kotlin monitors before dispatching onto `Dispatchers.IO`, and never hold a Rust `MutexGuard` while calling `JNIEnv` methods that may trigger GC safepoints or Java exceptions.
  4. **Rust `Mutex` poisoning across `catch_unwind`:** Because `Cargo.toml:32` sets `panic = "unwind"` and JNI entry points use `catch_unwind`, a panic inside a critical section poisons that `std::sync::Mutex` ([Rust `std::sync::Mutex`][rust-mutex]). `gamespace-jni` consistently recovers via `.lock().unwrap_or_else(|e| e.into_inner())` (`lib.rs:80`, `runtime.rs:79`); ensure invariants remain valid before mutating guarded state, or prefer atomic swaps of immutable snapshots.

### Trap 4: Avoiding `tokio` Runtime Bloat and Signal Hooks Inside Android `.so` Libraries
- **Signal hook collision & permanence:** `tokio::signal` (and `tokio::process`, which internally installs a `SIGCHLD` reaper to track child exits) registers **process-global POSIX signal handlers via `libc`** that are **never unregistered** for the lifetime of the host process ([Tokio `signal`][tokio-signal], [Tokio `process`][tokio-process]). Inside an Android app process hosted by ART, `libsigchain` intercepts `sigaction`/`signal`/`sigprocmask` to protect ART's `SIGSEGV`, `SIGABRT`, and `SIGQUIT` handlers ([AOSP ART `sigchain`][art-sigchain]). Installing opaque async signal handlers from a JNI `.so` risks conflicting with ART, Android's `ProcessBuilder`/child reaping, or `gamespace-cli`'s own standalone `SIGTERM` handling (`crates/gamespace-hardware/src/guard/daemon.rs:35–55`, which belongs strictly in the standalone CLI daemon process, not the app `.so`).
- **Duplicate thread pools & starvation:** A `tokio` multi-threaded runtime spawns work-stealing `tokio-runtime-worker` threads plus a separate `spawn_blocking` pool on top of Kotlin's `Dispatchers.Default` and `Dispatchers.IO`, duplicating memory/stacks and requiring `spawn_blocking` anyway because all our actual native I/O (`sysfs` files, `std::process::Command` pipes, `uinput` writes) is synchronous blocking Unix I/O.
- **Binary size & build profile:** `Cargo.toml:28–33` explicitly tunes release builds for minimal APK size (`opt-level = "z"`, `lto = true`, `codegen-units = 1`, `strip = true`). Pulling `tokio` + `mio` + `signal-hook-registry` + `parking_lot`/futures state machines inflates `libgamespace_agate.so` substantially for zero benefit over `std::thread` + `Condvar` + `mpsc` (confirmed: `crates/gamespace-core/Cargo.toml` and `crates/gamespace-jni/Cargo.toml` have **zero** `tokio` dependencies).

### Trap 5: `Mutex` vs. `synchronized` Reentrancy (and Blocking vs. Suspending) Differences
- **Java/Kotlin `synchronized` is reentrant & thread-blocking:** Per the JVM Specification (`monitorenter`) and Java Concurrency documentation, intrinsic monitor locks track an owning thread and an entry count; the same thread can re-enter `synchronized(lock)` arbitrarily many times without blocking, while other threads block at the OS-thread level ([JVMS `monitorenter`][jvms-monitor], [Java Intrinsic Locks][java-locks]).
- **`kotlinx.coroutines.sync.Mutex` is non-reentrant & suspending:** `Mutex.lock()` / `withLock` suspends the coroutine rather than blocking the carrier thread, is cancellable with prompt cancellation semantics, and is **explicitly non-reentrant**: calling `mutex.withLock` recursively from the same coroutine **suspends forever (deadlocks)** ([Kotlin `Mutex` API][kotlin-mutex], [Kotlin `Mutex.kt`][gh-mutex], [Kotlin Shared Mutable State][kotlin-shared]).
- **Rust `std::sync::Mutex` is also non-reentrant & thread-blocking:** Locking a `std::sync::Mutex` on a thread that already holds it has unspecified behavior that will never return—it **deadlocks or panics** ([Rust `std::sync::Mutex`][rust-mutex]).
- **Porting trap:** When translating Kotlin classes that used `synchronized(this)` or `synchronized(pipeLock)` (e.g., `UinputTouchInjector.kt:307,452,580` or `TouchEngine.kt:100,626,653`) into Rust `std::sync::Mutex` (or Kotlin `kotlinx.coroutines.sync.Mutex`), any helper method called while the outer lock is already held **will self-deadlock** if it tries to re-acquire the same lock!
  - **Mitigation:** Split Rust methods into locked public entry points (`fn foo(&self)`) and unlocked inner helpers taking `&mut State` (e.g., passing `state: &mut NodeRuntimeState`), never re-locking `self.state_lock` or `self.slots` recursively. Similarly, never call suspending functions inside `synchronized(...)`, and never hold a Kotlin `Mutex` across a helper that re-acquires the same `Mutex`.

---

## 4. Porting Rules for `PureRustGameSpace`

1. **Kotlin shell owns:** `CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)` in Android Services, `Dispatchers.IO` for calling blocking JNI, `StateFlow` for Compose state, and `catch (ce: CancellationException) { throw ce }` around every `try`/`runCatching` inside coroutines.
2. **Rust JNI owns:** Pure synchronous functions + `std::thread`/`Condvar`/`mpsc` workers; zero `tokio`, zero `JavaVM::attach_current_thread*`, zero callbacks into Java while holding Rust locks.
3. **Lock discipline:** Never nest Kotlin `synchronized`/`Mutex` with blocking JNI calls that wait on Kotlin; never recursively lock `kotlinx.coroutines.sync.Mutex` or `std::sync::Mutex`; always drop Rust `MutexGuard` before JNI object/array calls where feasible; use `Condvar::wait_timeout` in a `while !predicate` loop (handling spurious wakeups per [Rust `Condvar`][rust-condvar]).
4. **Clean `NonCancellable`:** If Kotlin-side suspend cleanup ever needs non-cancellable execution, use `withContext(NonCancellable) { ... }` exclusively inside `finally`—never `launch(NonCancellable)` and never `withContext(dispatcher + NonCancellable)`.

---

## 5. Primary Sources

- Kotlin Docs — *Cancellation and timeouts* (`CancellationException`, `isActive`, `NonCancellable`): https://kotlinlang.org/docs/cancellation-and-timeouts.html
- Kotlin Docs — *Coroutine exceptions handling* (`CancellationException` transparency, `SupervisorJob`): https://kotlinlang.org/docs/exception-handling.html
- Kotlin Docs — *Shared mutable state and concurrency* (`Mutex` vs. blocking locks): https://kotlinlang.org/docs/shared-mutable-state-and-concurrency.html
- `kotlinx.coroutines` API — `Mutex` (non-reentrant, cancellable `lock`, `withLock`): https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.sync/-mutex/
- `Kotlin/kotlinx.coroutines` source — `Mutex.kt`: https://github.com/Kotlin/kotlinx.coroutines/blob/master/kotlinx-coroutines-core/common/src/sync/Mutex.kt
- `kotlinx.coroutines` API — `NonCancellable` (`withContext`-only rule, dispatcher combination warning): https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-non-cancellable/
- `kotlinx.coroutines` API — `SupervisorJob`: https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-supervisor-job.html
- `kotlinx.coroutines` API — `StateFlow` (conflation & `Any.equals` filtering): https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.flow/-state-flow/
- `kotlinx.coroutines` API — `Dispatchers.IO` (elastic thread pool & `limitedParallelism`): https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-dispatchers/-i-o.html
- `kotlinx.coroutines` API — `MainCoroutineDispatcher.immediate`: https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-main-coroutine-dispatcher/immediate.html
- `Kotlin/kotlinx.coroutines` — `ui/kotlinx-coroutines-android`: https://github.com/Kotlin/kotlinx.coroutines/tree/master/ui/kotlinx-coroutines-android
- Android Developers — *JNI tips* (Threads, `AttachCurrentThread`/`DetachCurrentThread`, `pthread_key_create`, local references, `ClassLoader`): https://developer.android.com/training/articles/perf-jni
- AOSP ART `sigchainlib` (`sigaction`/`signal`/`sigprocmask` interception): https://android.googlesource.com/platform/art/+/refs/heads/main/sigchainlib/sigchain.h
- `jni` crate `0.21.1` docs — `JavaVM` (`attach_current_thread`, `attach_current_thread_permanently`, `attach_current_thread_as_daemon`): https://docs.rs/jni/0.21.1/jni/struct.JavaVM.html
- `jni` crate `0.21.1` docs — `AttachGuard`: https://docs.rs/jni/0.21.1/jni/struct.AttachGuard.html
- Rust Standard Library — `std::sync::Mutex` (non-reentrancy, poisoning): https://doc.rust-lang.org/std/sync/struct.Mutex.html
- Rust Standard Library — `std::sync::Condvar` (atomic unlock/wait, spurious wakeups): https://doc.rust-lang.org/std/sync/struct.Condvar.html
- Tokio docs — `tokio::signal` (process-global irreversible signal handler registration): https://docs.rs/tokio/latest/tokio/signal/index.html
- Tokio docs — `tokio::process` (`SIGCHLD` child reaper): https://docs.rs/tokio/latest/tokio/process/index.html
- Oracle Java Tutorials — *Intrinsic Locks and Synchronization* (reentrant synchronization): https://docs.oracle.com/javase/tutorial/essential/concurrency/locksync.html
- Java Virtual Machine Specification (SE 17) — `monitorenter`: https://docs.oracle.com/javase/specs/jvms/se17/html/jvms-6.html#jvms-6.5.monitorenter

[kotlin-cancel]: https://kotlinlang.org/docs/cancellation-and-timeouts.html
[kotlin-exc]: https://kotlinlang.org/docs/exception-handling.html
[kotlin-shared]: https://kotlinlang.org/docs/shared-mutable-state-and-concurrency.html
[kotlin-mutex]: https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.sync/-mutex/
[gh-mutex]: https://github.com/Kotlin/kotlinx.coroutines/blob/master/kotlinx-coroutines-core/common/src/sync/Mutex.kt
[kotlin-noncancel]: https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-non-cancellable/
[kotlin-sup]: https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-supervisor-job.html
[kotlin-sf]: https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.flow/-state-flow/
[kotlin-io]: https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-dispatchers/-i-o.html
[kotlin-main-imm]: https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-main-coroutine-dispatcher/immediate.html
[gh-android]: https://github.com/Kotlin/kotlinx.coroutines/tree/master/ui/kotlinx-coroutines-android
[android-jni]: https://developer.android.com/training/articles/perf-jni
[art-sigchain]: https://android.googlesource.com/platform/art/+/refs/heads/main/sigchainlib/sigchain.h
[jni-vm]: https://docs.rs/jni/0.21.1/jni/struct.JavaVM.html
[jni-guard]: https://docs.rs/jni/0.21.1/jni/struct.AttachGuard.html
[rust-mutex]: https://doc.rust-lang.org/std/sync/struct.Mutex.html
[rust-condvar]: https://doc.rust-lang.org/std/sync/struct.Condvar.html
[tokio-signal]: https://docs.rs/tokio/latest/tokio/signal/index.html
[tokio-process]: https://docs.rs/tokio/latest/tokio/process/index.html
[java-locks]: https://docs.oracle.com/javase/tutorial/essential/concurrency/locksync.html
[jvms-monitor]: https://docs.oracle.com/javase/specs/jvms/se17/html/jvms-6.html#jvms-6.5.monitorenter

**Local Source Citations:**
- `C:\Users\Administrator\Documents\Rework_Game_Space_Lite\app\src\main\java\com\agate\gamebooster\mapping\TouchEngine.kt` (`L51–67, L90–162, L207–247, L371–380, L519–549, L600–696`)
- `C:\Users\Administrator\Documents\Rework_Game_Space_Lite\app\src\main\java\com\agate\gamebooster\service\TelemetryCollector.kt` (`L209–265`)
- `C:\Users\Administrator\Documents\Rework_Game_Space_Lite\app\src\main\java\com\agate\gamebooster\service\FloatingOverlayService.kt` (`L45–60, L200–226`)
- `C:\Users\Administrator\Documents\Rework_Game_Space_Lite\app\src\main\java\com\agate\gamebooster\service\GameDetectorService.kt` (`L28–50, L104–143`)
- `C:\Users\Administrator\Documents\Rework_Game_Space_Lite\app\build.gradle.kts` (`L161`)
- `c:\Users\Administrator\Documents\PureRustGameSpace\crates\gamespace-core\src\touch_engine.rs` (`L26, L88–149, L508–660`)
- `c:\Users\Administrator\Documents\PureRustGameSpace\crates\gamespace-jni\src\lib.rs` (`L74–188`) and `runtime.rs` (`L29–40`)
- `c:\Users\Administrator\Documents\PureRustGameSpace\app\src\main\java\com\agate\gamebooster\mapping\TouchEngine.kt` (`L13–94`) and `service\TelemetryCollector.kt` (`L22–77`)
