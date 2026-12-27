# Domain Glossary — PureRustGameSpace

Maps original Kotlin terms in `Rework_Game_Space_Lite` to their canonical Rust types, modules, and functions across unit crates (`rust/<unit>-rs`) and `crates/gamespace-*`.

| Original Kotlin Term | Meaning | Rust Module / Type / Function |
| :--- | :--- | :--- |
| `GameConfigManager` | Persistent app settings, per-game profiles, active session state | `config_model_rs::port`, `gamespace_core::config` (`JsonConfigStore`, `AppConfig`, `GameProfile`) |
| `TouchProfile` | Xiaomi touch panel tuning parameters (tap, follow, aim, stability, edge filter) | `config_model_rs::port::{touch_profile_summary, clamp_touch_profile}`, `gamespace_core::config::TouchProfile` |
| `perfLevel` (`extreme`/`balanced`/`powersave`) | Normalized game performance profile mapped to Rust `Extreme`/`Balanced`/`BatterySaver` | `config_model_rs::port::normalize_perf_level`, `telemetry_detector_rs::port::resolve_rust_perf_level` |
| `ColorPaletteMode` | Material 3 palette preset (`SYSTEM`, `EMERALD`, `CYAN`, `CRIMSON`, `AMETHYST`, `AMBER`) | `config_model_rs::port::parse_color_palette_mode`, `gamespace_core::config::parse_color_palette_mode` |
| `RootManager` | Root `su` command execution & POSIX single-quoting (replacing `libsu`) | `root_shell_rs::port::quote_shell_arg`, `gamespace_core::root_shell::RootShell` |
| `UsageMonitorHelper` | Multi-user UID→userId conversion and legacy Accessibility/AppOps setup script builder | `root_shell_rs::port::{resolve_current_user_id, build_setup_command}` |
| `RustEngineBridge` | CLI command/guard-daemon shell builders and last-JSON-line stdout parser | `root_shell_rs::port::{build_prepare_state_dir_command, build_stop_old_guard_pid_snippet, build_check_guard_alive_command, extract_last_json_line}`, `gamespace_core::bridge` |
| `MacroScriptParser` / `MacroOp` | Custom macro DSL (`click`, `multiclick`, `slide`, `delay`, `loop`/`endloop`, `release`) with UTF-8/line/op/duration limits | `macro_dsl_rs::port::{exceeds_utf8_byte_limit, parse_macro_summary, validate_macro_script, extract_visual_overlay_lines}`, `gamespace_core::macro_dsl` |
| `JsonProfileManager` | Per-game touch mapping JSON store v2 (with v1 migration), filename sanitization (SHA-256 truncation), unique IDs | `mapping_touch_rs::port::{sanitize_package_filename, clamp_base_dim, unique_profile_id}`, `gamespace_core::mapping` |
| `UinputTouchInjector` / `TouchEngine` | Screen-to-raw panel coordinate rotation (`Surface.ROTATION_*`), READY dimension parsing, cooldown, macro/norm scaling | `mapping_touch_rs::port::{screen_to_raw_panel_coords, parse_ready_dimensions, is_in_failure_cooldown, scale_macro_coords, norm_to_screen_px}`, `gamespace_core::touch_engine` |
| `PanelTouchController` | Xiaomi touch panel ioctl orientation label formatting (`Mode 8 = 0..3`) | `mapping_touch_rs::port::format_orientation_label` |
| `TelemetryCollector` | SurfaceFlinger POSIX ERE pattern builder, layer name unwrap/filter, `--latency` & `frame=` FPS estimators, power wattage | `telemetry_detector_rs::port::{escape_posix_ere, build_posix_ere_surface_pattern, build_scoped_frame_dump_pattern, unwrap_layer_name, is_renderable_game_layer, parse_latency_output, compute_frame_dump_fps, compute_power_watt}`, `gamespace_core::telemetry` |
| `GameDetectorService` | Foreground game detection windowing, ignored system/IME/auth package filter, thermal reading/threshold predicates | `telemetry_detector_rs::port::{is_thermal_reading_valid, is_thermal_threshold_exceeded, compute_usage_event_window_start, is_ignored_transition_package_name, select_latest_foreground_event}`, `gamespace_core::detector` |
| `GyroRateEstimator` | Sliding-window gyroscope sample frequency (Hz) estimator | `telemetry_detector_rs::port::estimate_gyro_rate_series`, `gamespace_core::gyro::GyroRateEstimator` |
| `PowerController` | Fail-closed charge-stop floor check & max battery temp clamping (`45.0..55.0°C`) | `telemetry_detector_rs::port::{sanitize_max_battery_temp_c, should_trip_charge_stop_fail_closed}` |
| `TelemetryAndBackgroundController` | `/proc/meminfo` `MemAvailable` parser and `settings put/delete` restore command builder | `telemetry_detector_rs::port::parse_mem_available_mb`, `root_shell_rs::port::build_restore_setting_command` |
| `LiveLogger` | Android `ApplicationExitInfo` reason code name mapping | `telemetry_detector_rs::port::exit_reason_name`, `gamespace_core::logger` |
| `GameSpaceNative` | Frozen 6-function JNI telemetry & safety monitor contract (`libgamespace_agate.so`) | `crates/gamespace-jni/src/lib.rs` |
