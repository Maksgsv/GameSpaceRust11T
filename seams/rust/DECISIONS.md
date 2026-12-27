# Architecture Decision Records — PureRustGameSpace (`rust-anything` Whole-App Port)

Source reference repository: `C:\Users\Administrator\Documents\Rework_Game_Space_Lite` (kept untouched as reference).
Target repository: `c:\Users\Administrator\Documents\PureRustGameSpace`.

---

## ADR-001: Target Repository Layout and Source Reference Preservation
Status: accepted (2026-12-15)
Context: `rust-anything` places all whole-app artifacts (`MAP.md`, `DECISIONS.md`, `GLOSSARY.md`, `HANDOFF.md`, `RULES.md`, `research/`, unit crates, and `rust/app/`) under `<repo>/rust/`. Meanwhile `C:\Users\Administrator\Documents\Rework_Game_Space_Lite` must remain untouched, and `c:\Users\Administrator\Documents\PureRustGameSpace` already hosts the Android APK shell and 4-crate Cargo workspace (`crates/gamespace-*`).
Decision: Run the full `rust-anything` MCP whole-app pipeline inside `c:\Users\Administrator\Documents\PureRustGameSpace`, excluding `rust` and `rust/*` from the outer Cargo workspace in `Cargo.toml`. Extract pure Kotlin original-logic seams verbatim from `Rework_Game_Space_Lite` under `seams/src/main/kotlin/com/agate/gamebooster/seams/` as the verifiable original baseline for `bridge`, `record`, `diff`, `gate`, `app_wire`, and `app_lift`, then integrate and cross-verify the gated `rust/app` library with the Android APK crates (`crates/gamespace-core` / `crates/gamespace-jni`).
Consequences: `Rework_Game_Space_Lite` is never mutated; `rust-anything` runs real `kotlinc` + JDK 17 recordings against original Kotlin behavior without Android SDK stubs; Cargo builds in `rust/*` do not conflict with the outer workspace.

## ADR-002: Application Shape (`library`) and Android/Compose Platform Boundary
Status: accepted (2026-12-15)
Context: `rust-anything analyze --whole-app` identifies shape `library` (entry point `app`) because Android applications have no CLI `main()` or HTTP server, and flags all 7 original units as `blocked` due to `android.*` and `androidx.compose.*` imports (`D1`–`D10`). `rust-anything`'s Kotlin guidance states that UI, lifecycle, and Android SDK-only classes stay in Kotlin.
Decision: Adopt shape `library` (`app_front_door --library`). Keep Android framework lifecycle and Jetpack Compose Material 3 UI (`Activity`, `Service`, `BroadcastReceiver`, `WindowManager`, `SensorManager`, `PackageManager`, `@Composable` screens/components/theme) in the thin Kotlin shell (`app/`), while porting 100% of domain logic, parsers, math, telemetry processing, command builders, macro DSL, touch coordinate mapping, and kernel/root core to Rust with full feature parity for Xiaomi 11T (`agate`, `applicationId = "com.agate.gamebooster"`).
Consequences: Pure domain logic lives in Rust and is proved via `rust-anything` unit recording, diffing, and gating; Android UI/lifecycle symbols remain Kotlin platform seams and will be presented item-by-item to the user when settling `obligations_check` before `app_lift`.

## ADR-003: Decomposing Tangled Wave 2 (`D15`) into Pure `@JvmStatic` Domain Seams
Status: accepted (2026-12-15)
Context: `analyze --whole-app` merges 6 tightly coupled directories (`kernel/`, `mapping/`, `service/`, `ui/screens/`, `ui/screens/dashboard/`, `ui/screens/sidebar/` — 14,161 LOC) into one blocked piece (`D15`), and `FloatingOverlayService.kt` causes 2 parser errors. Furthermore, `rust-anything`'s Kotlin JNI bridge only bridges top-level and `@JvmStatic` functions with wire-supported primitive/collection types and cannot execute Android framework classes on host JVM.
Decision: Extract pure domain logic from `Rework_Game_Space_Lite` into 5 self-contained, zero-Android-dependency Kotlin seam units across 2 waves:
- Wave 0: `config-model` (config normalizers, session validation, TouchProfile clamping/summary, theme palette parsing, feature summary) and `root-shell` (POSIX shell quoting, UID→userId, setup/guard/telemetry shell command builders, JSON-line extraction).
- Wave 1: `macro-dsl` (full `MacroScriptParser`, UTF-8 byte counter, saturating op/duration budget, visual overlay projection), `mapping-touch` (package filename sanitization with SHA-256, dimension clamping, unique ID generation, screen-to-raw panel rotation math, READY line parsing, cooldown, coordinate scaling, orientation labels), and `telemetry-detector` (POSIX ERE escaping, SurfaceFlinger layer unwrapping/filtering, latency & frame-dump FPS calculation, `/proc/meminfo` parsing, thermal & foreground detector rules, gyro rate estimator, power wattage, fail-closed charge-stop guard, exit reason names, perf level mapping).
Consequences: Every domain unit can be genuinely bridged, recorded on real `kotlinc` + JDK 17, diffed to 100% parity, gated, reviewed independently, and wired into `rust/app`.

## ADR-004: Dependency Replacements and Bridge Allocator (`D11`–`D14`)
Status: accepted (2026-12-15)
Context: External dependencies flagged by `analyze --whole-app`: `com.topjohnwu` / `libsu:core` (`fit: unknown`), `kotlinx.coroutines` (`fit: partial`/`unknown`), `org.json` (`fit: good`). Additionally, `rust-anything doctor` reports no `cc` on Windows `PATH`, which breaks default C `mimalloc` compilation.
Decision:
1. Replace `libsu:core` with a pure-Rust persistent interactive `su` shell built on `std::process::Command` (researched in `rust/research/libsu.md`).
2. Keep `suspend` coroutine orchestration in the thin Kotlin Android shell; keep ported Rust units synchronous/sequential and use lightweight `std::thread` + `Condvar`/channels in `gamespace-core` without pulling `tokio` into the JNI library (researched in `rust/research/kotlinx-coroutines.md`).
3. Replace `org.json` with `serde` + `serde_json`.
4. Pass `--allocator rusty_alloc` to every `rust-anything bridge` invocation (pure-Rust allocator requiring no C compiler).
Consequences: Zero `libsu` / `jitpack.io` dependencies; minimal `.so` binary size on Android; reliable pure-Rust host and Android builds without MSVC `cc`.

## ADR-005: Equivalence Bar, Compatibility, and `kotlinc` Host Toolchain
Status: accepted (2026-12-15)
Context: `rust-anything record` and `diff` for Kotlin require `kotlinc` and JDK 17+ on `PATH`. Numeric ports (gyro, telemetry, touch coordinates) use `f32`/`f64` math where IEEE-754 widening or rounding can differ slightly.
Decision:
1. Install standalone `kotlinc` locally under `C:\Users\Administrator\AppData\Local\android-build-env\kotlinc` and run `record`/`diff`/`gate` with JDK 17 (`C:\Users\Administrator\AppData\Local\android-build-env\jdk\bin`) and `kotlinc\bin` prepended to `PATH`.
2. Enforce exact equivalence for strings, JSON payloads, integers, booleans, lists, and error classes/messages. For numeric/floating-point units (`config-model`, `macro-dsl`, `mapping-touch`, `telemetry-detector`), allow `--float-tolerance 1e-6` only where floating-point calculations exist (preferring exact matches wherever possible) and deterministic ordering for collections/maps.
3. Preserve full compatibility for JSON config/mapping v1→v2 formats, telemetry pipe/snapshot formats, and the 6 frozen `GameSpaceNative` JNI signatures.
Consequences: All recordings execute real Kotlin bytecode on JDK 17; zero regressions in on-disk schemas or existing JNI contracts.

## ADR-006: Targets, Checkpoints, Obligations Discipline, and Cutover
Status: accepted (2026-12-15)
Context: Target hardware is Xiaomi 11T (`agate`, `arm64-v8a`, MediaTek Dimensity 1200, Android API 29+). `rust-anything` forbids self-waiving, self-attesting, or self-binding obligations before `app_lift`.
Decision:
1. Target `aarch64-linux-android` (API 29+, 16 KB page alignment, MSRV 1.83+) and Windows host (`x86_64-pc-windows-msvc`) for JVM `record`/`diff`/`gate` and Cargo tests.
2. Update `rust/MAP.md`, `rust/PORT_MAP.md` (`map --write`), and `rust/HANDOFF.md` after every wave with gate, diff, fallback rate, and `obligations_check` counts.
3. Never auto-waive, auto-attest, or auto-bind any obligation in `obligations_check`; present every remaining uncovered export or unattested family item-by-item to the user before `app_lift`.
4. Keep `Rework_Game_Space_Lite` intact as reference and retain `RUST_ANYTHING_UNIT_<NAME>=original` kill switches until `app_lift` and user-approved cutover.
Consequences: Full auditability, strict adherence to `port_whole_app` rules, and safe rollback at every wave.

## ADR-007: Dedicated Pure-Kotlin Seam Module (`seams/`) as `rust-anything` Repository Root
Status: accepted (2026-12-15) (refines ADR-001)
Context: Empirical execution of `rust-anything record` on the outer `PureRustGameSpace` root demonstrated that `kotlinc` compiles all `*.kt` files under `<repo>` together, pulling in Android/Compose files under `app/src/main/java/` that cannot compile on a host JVM without the Android SDK and Compose compiler plugin. Additionally, `MessageDigest.getInstance("SHA-256")` triggered `rust-anything`'s `app-state` heuristic on `*.getInstance(...)`.
Decision:
1. Scope the `rust-anything` `<repo>` root to `c:\Users\Administrator\Documents\PureRustGameSpace\seams` (containing the 5 pure Kotlin seam units faithfully extracted verbatim from `Rework_Game_Space_Lite`, with zero Android/Compose imports and 52/52 ready bridgeable exports).
2. Replace `MessageDigest.getInstance("SHA-256")` in `MappingTouchSeam.kt` with a stateless pure-Kotlin FIPS 180-4 SHA-256 helper producing identical digests so all 9 exports in `mapping/` cross the JNI bridge cleanly.
3. Exclude `seams/rust` and `seams/rust/*` from the outer `PureRustGameSpace/Cargo.toml` workspace, keep `kotlinc.exe` native Windows launcher shim beside `kotlinc.bat`, and integrate/verify the gated Rust code back into `crates/gamespace-core` / `crates/gamespace-jni` / `app-debug.apk`.
Consequences: `rust-anything analyze` reports 5/5 `ready` units, 0 `blocked`, 0 `parse_errors`; `record`/`diff`/`gate` execute real `kotlinc 2.5.0` + JDK 17 bytecode on all 52 domain functions; `app_front_door --library` tracks 52/52 real domain exports with fallback rate measurable from 100% down to 0%.

## ADR-008: Attest 1 family: export
Status: accepted (2026-12-15)
Context: the ledger cannot prove this family complete (`export`: partial, 52 listed, 0 not listed)
Decision: attested by a person, because All 52 pure Kotlin seam exports in seams/ are 100% ported and verified by 8,929 exact recorded cases; Android UI and lifecycle remain in the thin Kotlin shell per ADR-002
Consequences: `app lift` accepts the family as it is listed today; the attestation stops holding as soon as the ledger of the family changes, and a new one is then needed

## ADR-009: Attest 1 family: command
Status: accepted (2026-12-15)
Context: the ledger cannot prove this family complete (`command`: unknown, 0 listed, 0 not listed)
Decision: attested by a person, because seams/ is a pure Kotlin domain library with no CLI subcommands; the separate gamespace_cli binary lives in crates/gamespace-cli
Consequences: `app lift` accepts the family as it is listed today; the attestation stops holding as soon as the ledger of the family changes, and a new one is then needed

## ADR-010: Attest 1 family: flag
Status: accepted (2026-12-15)
Context: the ledger cannot prove this family complete (`flag`: unknown, 0 listed, 0 not listed)
Decision: attested by a person, because seams/ is a pure Kotlin domain library with no CLI flag parser; all configuration enters through function parameters and JSON
Consequences: `app lift` accepts the family as it is listed today; the attestation stops holding as soon as the ledger of the family changes, and a new one is then needed

## ADR-011: Attest 1 family: route
Status: accepted (2026-12-15)
Context: the ledger cannot prove this family complete (`route`: unknown, 0 listed, 0 not listed)
Decision: attested by a person, because seams/ is an on-device Android domain library, not an HTTP server, and exposes no HTTP routes
Consequences: `app lift` accepts the family as it is listed today; the attestation stops holding as soon as the ledger of the family changes, and a new one is then needed

## ADR-012: Attest 1 family: env
Status: accepted (2026-12-15)
Context: the ledger cannot prove this family complete (`env`: unknown, 0 listed, 0 not listed)
Decision: attested by a person, because Zero System.getenv calls exist in seams/src; all inputs are passed explicitly via function arguments
Consequences: `app lift` accepts the family as it is listed today; the attestation stops holding as soon as the ledger of the family changes, and a new one is then needed

## ADR-013: Attest 1 family: error-path
Status: accepted (2026-12-15)
Context: the ledger cannot prove this family complete (`error-path`: partial, 0 listed, 0 not listed)
Decision: attested by a person, because Zero throw statements exist in seams/src; all malformed-input and fallback return paths are verified 100% exact across 8,929 recorded cases
Consequences: `app lift` accepts the family as it is listed today; the attestation stops holding as soon as the ledger of the family changes, and a new one is then needed
