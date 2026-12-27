# Port map: seams

5 of 5 units have a Rust port; no original changed since it was recorded.

| Stage | Done | Progress |
| --- | ---: | --- |
| Ported | 5 of 5 units | `████████████████████` 100% |
| Recorded | 5 of 5 ports | `████████████████████` 100% |
| Matching the original | 0 of 5 ports | `░░░░░░░░░░░░░░░░░░░░` 0% |
| Gate passed | 0 of 5 ports | `░░░░░░░░░░░░░░░░░░░░` 0% |

**Next:** `src/main/kotlin/com/agate/gamebooster/seams/config/` (recorded): diff it with `rust-anything diff rust/config-model-rs`. 4 more ports have a next step in the table below.

## Ports

| Unit | Crate | Status | Cases | Last diff | Last gate | Next step |
| --- | --- | --- | ---: | ---: | --- | --- |
| [`src/main/kotlin/com/agate/gamebooster/seams/config/`](../src/main/kotlin/com/agate/gamebooster/seams/config/) | [`rust/config-model-rs`](../rust/config-model-rs) | recorded | 1516 | 1516/1516 (previous port) | passed (previous port) | diff it with `rust-anything diff rust/config-model-rs` |
| [`src/main/kotlin/com/agate/gamebooster/seams/macro/`](../src/main/kotlin/com/agate/gamebooster/seams/macro/) | [`rust/macro-dsl-rs`](../rust/macro-dsl-rs) | recorded | 891 | 891/891 (previous port) | passed (previous port) | diff it with `rust-anything diff rust/macro-dsl-rs` |
| [`src/main/kotlin/com/agate/gamebooster/seams/mapping/`](../src/main/kotlin/com/agate/gamebooster/seams/mapping/) | [`rust/mapping-touch-rs`](../rust/mapping-touch-rs) | recorded | 1517 | 1517/1517 (previous port) | passed (previous port) | diff it with `rust-anything diff rust/mapping-touch-rs` |
| [`src/main/kotlin/com/agate/gamebooster/seams/root/`](../src/main/kotlin/com/agate/gamebooster/seams/root/) | [`rust/root-shell-rs`](../rust/root-shell-rs) | recorded | 1508 | 1508/1508 (previous port) | passed (previous port) | diff it with `rust-anything diff rust/root-shell-rs` |
| [`src/main/kotlin/com/agate/gamebooster/seams/telemetry/`](../src/main/kotlin/com/agate/gamebooster/seams/telemetry/) | [`rust/telemetry-detector-rs`](../rust/telemetry-detector-rs) | recorded | 3497 | 3497/3497 (previous port) | passed (previous port) | diff it with `rust-anything diff rust/telemetry-detector-rs` |

## Not ported yet

Every unit `analyze` found has a port.

## Port details

### `src/main/kotlin/com/agate/gamebooster/seams/config/` in `rust/config-model-rs`

- **Status:** recorded
- **Next step:** diff it with `rust-anything diff rust/config-model-rs`
- **Source:** [`src/main/kotlin/com/agate/gamebooster/seams/config/ConfigModelSeam.kt`](../src/main/kotlin/com/agate/gamebooster/seams/config/ConfigModelSeam.kt)
- **Crate:** [`rust/config-model-rs`](../rust/config-model-rs), Kotlin (`ffi`): [`src/port.rs`](../rust/config-model-rs/src/port.rs), [`cases.jsonl`](../rust/config-model-rs/cases.jsonl), [`rust-anything.json`](../rust/config-model-rs/rust-anything.json)
- **Recording:** 1516 cases, 162.9 KB
- **Original:** unchanged
- **Last diff:** 1516/1516 cases match, 2026-12-15 (previous port)
- **Last gate:** passed, 1516/1516 cases match, 2026-12-15 (previous port)
- **Speed:** not measured (`rust-anything report` measures it)
- **In Rust:** `normalizePerfLevel`, `normalizeRefreshRate`, `normalizeSidebarEdge`, `sanitizeHandleYFraction`, `isActiveSessionValid`, `clampBatteryFloor`, `clampThermalThresholdBattery`, `clampThermalThresholdSoc`, `clampTouchProfile`, `touchProfileSummary`, `parseColorPaletteMode`, `formatActiveFeatureSummary`
- **Kept in the original:** -
- **Switched on:** `enable` does not switch a Kotlin `ffi` crate
- **Last change:** 2026-12-15: lifted to pure Rust (5 units)

### `src/main/kotlin/com/agate/gamebooster/seams/macro/` in `rust/macro-dsl-rs`

- **Status:** recorded
- **Next step:** diff it with `rust-anything diff rust/macro-dsl-rs`
- **Source:** [`src/main/kotlin/com/agate/gamebooster/seams/macro/MacroDslSeam.kt`](../src/main/kotlin/com/agate/gamebooster/seams/macro/MacroDslSeam.kt)
- **Crate:** [`rust/macro-dsl-rs`](../rust/macro-dsl-rs), Kotlin (`ffi`): [`src/port.rs`](../rust/macro-dsl-rs/src/port.rs), [`cases.jsonl`](../rust/macro-dsl-rs/cases.jsonl), [`rust-anything.json`](../rust/macro-dsl-rs/rust-anything.json)
- **Recording:** 891 cases, 97.2 KB
- **Original:** unchanged
- **Last diff:** 891/891 cases match, 2026-12-15 (previous port)
- **Last gate:** passed, 891/891 cases match, 2026-12-15 (previous port)
- **Speed:** not measured (`rust-anything report` measures it)
- **In Rust:** `exceedsUtf8ByteLimit`, `validateMacroScript`, `parseMacroSummary`, `extractVisualOverlayLines`
- **Kept in the original:** -
- **Switched on:** `enable` does not switch a Kotlin `ffi` crate
- **Last change:** 2026-12-15: lifted to pure Rust (5 units)

### `src/main/kotlin/com/agate/gamebooster/seams/mapping/` in `rust/mapping-touch-rs`

- **Status:** recorded
- **Next step:** diff it with `rust-anything diff rust/mapping-touch-rs`
- **Source:** [`src/main/kotlin/com/agate/gamebooster/seams/mapping/MappingTouchSeam.kt`](../src/main/kotlin/com/agate/gamebooster/seams/mapping/MappingTouchSeam.kt)
- **Crate:** [`rust/mapping-touch-rs`](../rust/mapping-touch-rs), Kotlin (`ffi`): [`src/port.rs`](../rust/mapping-touch-rs/src/port.rs), [`cases.jsonl`](../rust/mapping-touch-rs/cases.jsonl), [`rust-anything.json`](../rust/mapping-touch-rs/rust-anything.json)
- **Recording:** 1517 cases, 156.1 KB
- **Original:** unchanged
- **Last diff:** 1517/1517 cases match, 2026-12-15 (previous port)
- **Last gate:** passed, 1517/1517 cases match, 2026-12-15 (previous port)
- **Speed:** not measured (`rust-anything report` measures it)
- **In Rust:** `sanitizePackageFilename`, `clampBaseDim`, `uniqueProfileId`, `screenToRawPanelCoords`, `parseReadyDimensions`, `isInFailureCooldown`, `scaleMacroCoords`, `normToScreenPx`, `formatOrientationLabel`
- **Kept in the original:** -
- **Switched on:** `enable` does not switch a Kotlin `ffi` crate
- **Last change:** 2026-12-15: lifted to pure Rust (5 units)

### `src/main/kotlin/com/agate/gamebooster/seams/root/` in `rust/root-shell-rs`

- **Status:** recorded
- **Next step:** diff it with `rust-anything diff rust/root-shell-rs`
- **Source:** [`src/main/kotlin/com/agate/gamebooster/seams/root/RootShellSeam.kt`](../src/main/kotlin/com/agate/gamebooster/seams/root/RootShellSeam.kt)
- **Crate:** [`rust/root-shell-rs`](../rust/root-shell-rs), Kotlin (`ffi`): [`src/port.rs`](../rust/root-shell-rs/src/port.rs), [`cases.jsonl`](../rust/root-shell-rs/cases.jsonl), [`rust-anything.json`](../rust/root-shell-rs/rust-anything.json)
- **Recording:** 1508 cases, 691.3 KB
- **Original:** unchanged
- **Last diff:** 1508/1508 cases match, 2026-12-15 (previous port)
- **Last gate:** passed, 1508/1508 cases match, 2026-12-15 (previous port)
- **Speed:** not measured (`rust-anything report` measures it)
- **In Rust:** `quoteShellArg`, `resolveCurrentUserId`, `buildSetupCommand`, `buildPrepareStateDirCommand`, `buildStopOldGuardPidSnippet`, `buildCheckGuardAliveCommand`, `buildRestoreSettingCommand`, `extractLastJsonLine`
- **Kept in the original:** -
- **Switched on:** `enable` does not switch a Kotlin `ffi` crate
- **Last change:** 2026-12-15: lifted to pure Rust (5 units)

### `src/main/kotlin/com/agate/gamebooster/seams/telemetry/` in `rust/telemetry-detector-rs`

- **Status:** recorded
- **Next step:** diff it with `rust-anything diff rust/telemetry-detector-rs`
- **Source:** [`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt`](../src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt)
- **Crate:** [`rust/telemetry-detector-rs`](../rust/telemetry-detector-rs), Kotlin (`ffi`): [`src/port.rs`](../rust/telemetry-detector-rs/src/port.rs), [`cases.jsonl`](../rust/telemetry-detector-rs/cases.jsonl), [`rust-anything.json`](../rust/telemetry-detector-rs/rust-anything.json)
- **Recording:** 3497 cases, 340.8 KB
- **Original:** unchanged
- **Last diff:** 3497/3497 cases match, 2026-12-15 (previous port)
- **Last gate:** passed, 3497/3497 cases match, 2026-12-15 (previous port)
- **Speed:** not measured (`rust-anything report` measures it)
- **In Rust:** `escapePosixEre`, `buildPosixEreSurfacePattern`, `buildScopedFrameDumpPattern`, `unwrapLayerName`, `isRenderableGameLayer`, `parseLatencyOutput`, `computeFrameDumpFps`, `computePowerWatt`, `parseMemAvailableMb`, `isThermalReadingValid`, `isThermalThresholdExceeded`, `computeUsageEventWindowStart`, `isIgnoredTransitionPackageName`, `selectLatestForegroundEvent`, `estimateGyroRateSeries`, `sanitizeMaxBatteryTempC`, `shouldTripChargeStopFailClosed`, `exitReasonName`, `resolveRustPerfLevel`
- **Kept in the original:** -
- **Switched on:** `enable` does not switch a Kotlin `ffi` crate
- **Last change:** 2026-12-15: lifted to pure Rust (5 units)

Regenerate with `rust-anything map "c:\Users\Administrator\Documents\PureRustGameSpace\seams" --write`. Commit this file: when the original changes upstream, the next map marks every port whose recording it outdated.
