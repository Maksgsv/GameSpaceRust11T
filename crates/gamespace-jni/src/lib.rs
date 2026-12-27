mod runtime;

use gamespace_core::config::{
    compute_capped_icon_dimensions, compute_slider_value, default_right_panel_tools,
    format_active_feature_summary, is_active_session_valid, normalize_crosshair_config,
    normalize_perf_level, normalize_refresh_rate, normalize_right_panel_tools,
    normalize_saturation_boost, normalize_sidebar_edge, parse_color_palette_mode,
    sanitize_handle_y_fraction, snap_to_range, ActiveSessionRecord, AppConfig, AppEntry,
    CrosshairConfig, JsonConfigStore, QuickToolSlot, TouchProfile, DEFAULT_SATURATION_BOOST,
};
use gamespace_core::detector::{
    compute_usage_event_window_start, is_ignored_transition_package_name,
    is_thermal_reading_valid, is_thermal_threshold_exceeded, parse_proc_check_response,
    select_latest_foreground_event, ForegroundEventInput,
};
use gamespace_core::logger::LiveLogger;
use gamespace_core::macro_dsl::{extract_visual_overlay, parse_macro_script, parse_macro_with_overlay};
use gamespace_core::mapping::{
    clamp_coord_px, compute_next_node_counter, offset_coord_px, safe_norm_to_coord_px,
    safe_norm_to_px, sanitize_loop_count, GameMappingStore, MappingNodeConfig,
};
use gamespace_core::root_shell::{
    build_usage_monitor_setup_command, quote_shell_arg, resolve_current_user_id, CommandRunner,
    RootState,
};
use gamespace_core::telemetry::{
    build_apply_json_payload, format_orientation_label, resolve_max_brightness,
    should_trip_from_status_json, ApplyProfileRequest,
};
use gamespace_core::touch_engine::DisplayBounds;
use gamespace_hardware::kernel::encode_telemetry_snapshot;
use jni::objects::{JClass, JLongArray, JString};
use jni::sys::{jboolean, jfloat, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use runtime::{runtime, ConfigPatch, GameProfilePatch};
use serde_json::{json, Value};
use std::collections::BTreeSet;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::PathBuf;

fn jbool(v: bool) -> jboolean {
    if v {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

fn read_jstring(env: &mut JNIEnv, input: &JString) -> String {
    if input.is_null() {
        return String::new();
    }
    match env.get_string(input) {
        Ok(s) => s.into(),
        Err(_) => {
            let _ = env.exception_clear();
            String::new()
        }
    }
}

fn to_jstring(env: &JNIEnv, value: &str) -> jstring {
    match env.new_string(value) {
        Ok(s) => s.into_raw(),
        Err(_) => {
            let _ = env.exception_clear();
            std::ptr::null_mut()
        }
    }
}

// ============================================================================
// Frozen 6-Function GameSpaceNative JNI Contract
// ============================================================================

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeInit(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        // The app UID cannot access the root daemon's state directory. Check
        // the in-process bootstrap only. The privileged CLI captures the
        // boot-scoped kernel snapshot before the first tuning write.
        let rt = runtime();
        jbool(rt.config_store().is_some() && rt.orchestrator.resolve_cli_path().is_some())
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeReadBatteryTemp(
    _env: JNIEnv,
    _class: JClass,
) -> jfloat {
    catch_unwind(AssertUnwindSafe(|| {
        let km = runtime().kernel.lock().unwrap_or_else(|e| e.into_inner());
        km.power.read_battery_temperature().unwrap_or(-1.0)
    }))
    .unwrap_or(-1.0)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeReadMaxSocTemp(
    _env: JNIEnv,
    _class: JClass,
) -> jfloat {
    catch_unwind(AssertUnwindSafe(|| {
        let mut km = runtime().kernel.lock().unwrap_or_else(|e| e.into_inner());
        km.read_max_soc_temp_c().unwrap_or(-1.0)
    }))
    .unwrap_or(-1.0)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeReadBatteryCapacity(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| {
        let km = runtime().kernel.lock().unwrap_or_else(|e| e.into_inner());
        km.power
            .read_battery_capacity()
            .map(|c| c as i32)
            .unwrap_or(-1)
    }))
    .unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeTickSafetyMonitor(
    _env: JNIEnv,
    _class: JClass,
    floor_percent: jint,
    max_bat_temp_c: jfloat,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let floor = (floor_percent > 0).then(|| floor_percent.clamp(10, 50) as u8);
        let max_temp =
            (max_bat_temp_c > 0.0 && max_bat_temp_c.is_finite()).then_some(max_bat_temp_c);
        let mut km = runtime().kernel.lock().unwrap_or_else(|e| e.into_inner());
        km.power.update_safety_config(floor, max_temp);
        match km.power.tick_safety_monitor() {
            Ok(true) => JNI_TRUE,
            Ok(false) => JNI_FALSE,
            Err(e) => {
                log::warn!("nativeTickSafetyMonitor error: {}", e);
                JNI_FALSE
            }
        }
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeReadTelemetry(
    env: JNIEnv,
    _class: JClass,
    out_array: JLongArray,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let len = match env.get_array_length(&out_array) {
            Ok(l) => l,
            Err(_) => {
                let _ = env.exception_clear();
                return JNI_FALSE;
            }
        };
        if len < 12 {
            return JNI_FALSE;
        }
        let snap = {
            let mut km = runtime().kernel.lock().unwrap_or_else(|e| e.into_inner());
            km.read_telemetry_snapshot()
        };
        let buf = encode_telemetry_snapshot(&snap);
        match env.set_long_array_region(&out_array, 0, &buf) {
            Ok(()) => JNI_TRUE,
            Err(e) => {
                let _ = env.exception_clear();
                log::warn!("nativeReadTelemetry array copy error: {}", e);
                JNI_FALSE
            }
        }
    }))
    .unwrap_or(JNI_FALSE)
}

// ============================================================================
// RustCore Bootstrap & Persistent Root Shell (Replaces libsu!)
// ============================================================================

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeBootstrap(
    mut env: JNIEnv,
    _class: JClass,
    native_lib_dir: JString,
    files_dir: JString,
    log_dir: JString,
    is_debuggable: jboolean,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let lib_dir = read_jstring(&mut env, &native_lib_dir);
        let f_dir = read_jstring(&mut env, &files_dir);
        let l_dir = read_jstring(&mut env, &log_dir);
        runtime().bootstrap(&lib_dir, &f_dir, &l_dir, is_debuggable != JNI_FALSE);
        JNI_TRUE
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeRootRequestSync(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| jbool(runtime().root_shell.request_root())))
        .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeRootIsGranted(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().root_shell.is_root_granted())
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeRootStatusCode(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| match runtime().root_shell.status() {
        RootState::Unknown => -1,
        RootState::Denied => 0,
        RootState::Granted => 1,
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeRootQuoteArg(
    mut env: JNIEnv,
    _class: JClass,
    arg: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let s = read_jstring(&mut env, &arg);
        to_jstring(&env, &quote_shell_arg(&s))
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeRootExecute(
    mut env: JNIEnv,
    _class: JClass,
    cmd: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let c = read_jstring(&mut env, &cmd);
        jbool(runtime().root_shell.execute(&c))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeRootReadCommand(
    mut env: JNIEnv,
    _class: JClass,
    cmd: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let c = read_jstring(&mut env, &cmd);
        to_jstring(&env, &runtime().root_shell.read_command(&c))
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeRootExecuteLinesJson(
    mut env: JNIEnv,
    _class: JClass,
    cmd: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let c = read_jstring(&mut env, &cmd);
        let lines = runtime().root_shell.execute_and_get_output(&c);
        let encoded = serde_json::to_string(&lines).unwrap_or_else(|_| "[]".to_string());
        to_jstring(&env, &encoded)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeRootExecuteMergedJson(
    mut env: JNIEnv,
    _class: JClass,
    cmd: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let c = read_jstring(&mut env, &cmd);
        let lines = runtime().root_shell.execute_merged(&c);
        let encoded = serde_json::to_string(&lines).unwrap_or_else(|_| "[]".to_string());
        to_jstring(&env, &encoded)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeUsageResolveUserId(
    _env: JNIEnv,
    _class: JClass,
    uid: jint,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| resolve_current_user_id(uid))).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeUsageBuildSetupCmd(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
    user_id: jint,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg);
        to_jstring(&env, &build_usage_monitor_setup_command(&p, user_id))
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeUsageEnsurePermissions(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
    user_id: jint,
    force: jboolean,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg);
        jbool(
            runtime()
                .orchestrator
                .ensure_permissions_and_clean_legacy(&p, user_id, force != JNI_FALSE),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

// ============================================================================
// Config Store & Model Helpers
// ============================================================================

#[derive(serde::Deserialize)]
#[serde(rename_all = "camelCase")]
struct CatalogItem {
    package_name: String,
    app_name: String,
    is_added_to_library: bool,
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigBuildAppEntriesJson(
    mut env: JNIEnv,
    _class: JClass,
    request: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &request);
        let Ok(items) = serde_json::from_str::<Vec<CatalogItem>>(&raw) else {
            return to_jstring(&env, "");
        };
        let cfg = runtime().config_snapshot();
        let entries = items.iter().map(|item| {
            cfg.build_app_entry(&item.package_name, &item.app_name, item.is_added_to_library)
        }).collect::<Vec<_>>();
        to_jstring(&env, &serde_json::to_string(&entries).unwrap_or_default())
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigSnapshotJson(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let snap = runtime().config_snapshot();
        let raw = serde_json::to_string(&snap).unwrap_or_else(|_| "{}".to_string());
        to_jstring(&env, &raw)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigUpdateJson(
    mut env: JNIEnv,
    _class: JClass,
    patch_json: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &patch_json);
        let Ok(patch) = serde_json::from_str::<ConfigPatch>(&raw) else {
            return JNI_FALSE;
        };
        jbool(runtime().update_config(|cfg| patch.apply(cfg)).is_ok())
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigImportLegacyJson(
    mut env: JNIEnv,
    _class: JClass,
    legacy_json: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &legacy_json);
        let Ok(mut incoming) = serde_json::from_str::<AppConfig>(&raw) else {
            return JNI_FALSE;
        };
        incoming.legacy_migrated = true;
        incoming.sanitize();
        jbool(
            runtime()
                .update_config(|cfg| {
                    if !cfg.legacy_migrated {
                        *cfg = incoming;
                    }
                })
                .is_ok(),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigEnabledGamesJson(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(store) = runtime().config_store() else {
            return to_jstring(&env, "[]");
        };
        let packages = store.read(|cfg| cfg.enabled_games.clone());
        to_jstring(&env, &serde_json::to_string(&packages).unwrap_or_default())
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigHasAutoTarget(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let target = (!pkg.is_null()).then(|| read_jstring(&mut env, &pkg));
        let Some(store) = runtime().config_store() else {
            return JNI_FALSE;
        };
        jbool(store.read(|cfg| {
            cfg.auto_game_detection
                && match target {
                    Some(name) => cfg.enabled_games.contains(name.trim()),
                    None => !cfg.enabled_games.is_empty(),
                }
        }))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigTouchProfilesJson(
    mut env: JNIEnv,
    _class: JClass,
    pkgs_json: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &pkgs_json);
        let Ok(packages) = serde_json::from_str::<Vec<String>>(&raw) else {
            return to_jstring(&env, "[]");
        };
        let Some(store) = runtime().config_store() else {
            return to_jstring(&env, "[]");
        };
        let profiles = store.read(|cfg| {
            packages
                .iter()
                .map(|pkg| cfg.resolve_custom_touch_profile(pkg))
                .collect::<Vec<_>>()
        });
        to_jstring(&env, &serde_json::to_string(&profiles).unwrap_or_default())
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigSetGameEnabled(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
    enabled: jboolean,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg).trim().to_string();
        if p.is_empty() {
            return JNI_TRUE;
        }
        jbool(
            runtime()
                .update_config(|cfg| {
                    if enabled != JNI_FALSE {
                        cfg.enabled_games.insert(p);
                    } else {
                        cfg.enabled_games.remove(&p);
                    }
                })
                .is_ok(),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigRemoveGamesJson(
    mut env: JNIEnv,
    _class: JClass,
    pkgs_json: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &pkgs_json);
        let Ok(packages) = serde_json::from_str::<Vec<String>>(&raw) else {
            return JNI_FALSE;
        };
        jbool(
            runtime()
                .update_config(|cfg| {
                    for package in packages {
                        cfg.enabled_games.remove(package.trim());
                    }
                })
                .is_ok(),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigSetEnabledGamesJson(
    mut env: JNIEnv,
    _class: JClass,
    pkgs_json: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &pkgs_json);
        let Ok(list) = serde_json::from_str::<Vec<String>>(&raw) else {
            return JNI_FALSE;
        };
        let set: BTreeSet<String> = list
            .into_iter()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .collect();
        jbool(
            runtime()
                .update_config(|cfg| {
                    cfg.enabled_games = set;
                })
                .is_ok(),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigSaveGameProfileJson(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
    patch_json: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg).trim().to_string();
        if p.is_empty() {
            return JNI_FALSE;
        }
        let raw = read_jstring(&mut env, &patch_json);
        let Ok(patch) = serde_json::from_str::<GameProfilePatch>(&raw) else {
            return JNI_FALSE;
        };
        jbool(
            runtime()
                .update_config(|cfg| {
                    let entry = cfg.games.entry(p).or_default();
                    patch.apply(entry);
                })
                .is_ok(),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigSetActiveSession(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
    manual: jboolean,
    at_ms: jlong,
    elapsed_ms: jlong,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg).trim().to_string();
        let boot_id = JsonConfigStore::read_current_boot_id();
        jbool(
            runtime()
                .update_config(|cfg| {
                    if p.is_empty() {
                        cfg.active_session = None;
                    } else {
                        cfg.active_session = Some(ActiveSessionRecord {
                            package_name: p,
                            manual: manual != JNI_FALSE,
                            at_ms,
                            elapsed_ms,
                            boot_id,
                        });
                    }
                })
                .is_ok(),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigClearActiveSession(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(
            runtime()
                .update_config(|cfg| {
                    cfg.active_session = None;
                })
                .is_ok(),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigGetActiveSessionPackage(
    env: JNIEnv,
    _class: JClass,
    max_age_ms: jlong,
    now_wall_ms: jlong,
    now_elapsed_ms: jlong,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let snap = runtime().config_snapshot();
        let cur_boot = JsonConfigStore::read_current_boot_id();
        let pkg = snap
            .active_session
            .filter(|rec| {
                !rec.package_name.trim().is_empty()
                    && is_active_session_valid(
                        Some(&rec.boot_id),
                        &cur_boot,
                        rec.elapsed_ms,
                        now_elapsed_ms,
                        rec.at_ms,
                        now_wall_ms,
                        max_age_ms,
                    )
            })
            .map(|r| r.package_name)
            .unwrap_or_default();
        to_jstring(&env, &pkg)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigIsActiveSessionValid(
    mut env: JNIEnv,
    _class: JClass,
    saved_boot: JString,
    current_boot: JString,
    saved_elapsed: jlong,
    current_elapsed: jlong,
    saved_wall: jlong,
    current_wall: jlong,
    max_age_ms: jlong,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let sb = read_jstring(&mut env, &saved_boot);
        let cb = read_jstring(&mut env, &current_boot);
        let saved_opt = (!sb.is_empty()).then_some(sb.as_str());
        jbool(is_active_session_valid(
            saved_opt,
            &cb,
            saved_elapsed,
            current_elapsed,
            saved_wall,
            current_wall,
            max_age_ms,
        ))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigNormalizePerfLevel(
    mut env: JNIEnv,
    _class: JClass,
    raw: JString,
    fallback: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let r = read_jstring(&mut env, &raw);
        let fb = read_jstring(&mut env, &fallback);
        let opt = (!r.is_empty()).then_some(r.as_str());
        to_jstring(&env, &normalize_perf_level(opt, &fb))
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigNormalizeRefreshRate(
    _env: JNIEnv,
    _class: JClass,
    hz: jint,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| normalize_refresh_rate(hz))).unwrap_or(120)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigNormalizeSaturation(
    _env: JNIEnv,
    _class: JClass,
    level: jfloat,
) -> jfloat {
    catch_unwind(AssertUnwindSafe(|| normalize_saturation_boost(level)))
        .unwrap_or(DEFAULT_SATURATION_BOOST)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigGetGameSaturation(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
) -> jfloat {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg);
        runtime().config_snapshot().resolve_saturation_boost(&p)
    }))
    .unwrap_or(DEFAULT_SATURATION_BOOST)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigSetGameSaturation(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
    level: jfloat,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg).trim().to_string();
        if p.is_empty() {
            return JNI_FALSE;
        }
        let norm = normalize_saturation_boost(level);
        jbool(
            runtime()
                .update_config(|cfg| {
                    cfg.games.entry(p).or_default().saturation_boost = Some(norm);
                })
                .is_ok(),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigGetCrosshairJson(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let cfg = normalize_crosshair_config(&runtime().config_snapshot().crosshair);
        let raw = serde_json::to_string(&cfg).unwrap_or_else(|_| "{}".to_string());
        to_jstring(&env, &raw)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigSetCrosshairJson(
    mut env: JNIEnv,
    _class: JClass,
    json: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &json);
        let Ok(parsed) = serde_json::from_str::<CrosshairConfig>(&raw) else {
            return JNI_FALSE;
        };
        let norm = normalize_crosshair_config(&parsed);
        jbool(
            runtime()
                .update_config(|cfg| {
                    cfg.crosshair = norm;
                })
                .is_ok(),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigGetRightPanelToolsJson(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let tools = normalize_right_panel_tools(runtime().config_snapshot().right_panel_tools);
        let raw = serde_json::to_string(&tools).unwrap_or_else(|_| "[]".to_string());
        to_jstring(&env, &raw)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigSetRightPanelToolsJson(
    mut env: JNIEnv,
    _class: JClass,
    json: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &json);
        let Ok(parsed) = serde_json::from_str::<Vec<QuickToolSlot>>(&raw) else {
            return JNI_FALSE;
        };
        let norm = normalize_right_panel_tools(parsed);
        jbool(
            runtime()
                .update_config(|cfg| {
                    cfg.right_panel_tools = norm;
                })
                .is_ok(),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigResetRightPanelToolsJson(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let defaults = default_right_panel_tools();
        if runtime()
            .update_config(|cfg| cfg.right_panel_tools = defaults.clone())
            .is_err()
        {
            return to_jstring(&env, "");
        }
        let raw = serde_json::to_string(&defaults).unwrap_or_else(|_| "[]".to_string());
        to_jstring(&env, &raw)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigNormalizeSidebarEdge(
    mut env: JNIEnv,
    _class: JClass,
    raw: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let r = read_jstring(&mut env, &raw);
        let opt = (!r.is_empty()).then_some(r.as_str());
        to_jstring(&env, &normalize_sidebar_edge(opt))
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigSanitizeHandleY(
    _env: JNIEnv,
    _class: JClass,
    raw: jfloat,
) -> jfloat {
    catch_unwind(AssertUnwindSafe(|| sanitize_handle_y_fraction(raw))).unwrap_or(0.22)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigParseColorPaletteMode(
    mut env: JNIEnv,
    _class: JClass,
    raw: JString,
    sdk_int: jint,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let r = read_jstring(&mut env, &raw);
        let opt = (!r.is_empty()).then_some(r.as_str());
        to_jstring(&env, parse_color_palette_mode(opt, sdk_int).as_str())
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigTouchProfileEffectiveJson(
    mut env: JNIEnv,
    _class: JClass,
    profile_json: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &profile_json);
        let prof = serde_json::from_str::<TouchProfile>(&raw).unwrap_or_default();
        let out = serde_json::to_string(&prof.effective()).unwrap_or_else(|_| "{}".to_string());
        to_jstring(&env, &out)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigTouchProfileSummary(
    mut env: JNIEnv,
    _class: JClass,
    profile_json: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &profile_json);
        let prof = serde_json::from_str::<TouchProfile>(&raw).unwrap_or_default();
        to_jstring(&env, &prof.summary_text())
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeConfigFormatFeatureSummary(
    mut env: JNIEnv,
    _class: JClass,
    app_json: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &app_json);
        let Ok(app) = serde_json::from_str::<AppEntry>(&raw) else {
            return to_jstring(&env, "Touch Default");
        };
        to_jstring(&env, &format_active_feature_summary(&app))
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeUiComputeCappedIconDims(
    _env: JNIEnv,
    _class: JClass,
    intrinsic_w: jint,
    intrinsic_h: jint,
    max_px: jint,
) -> jlong {
    catch_unwind(AssertUnwindSafe(|| {
        let (w, h) = compute_capped_icon_dimensions(intrinsic_w, intrinsic_h, max_px);
        ((w as i64) << 32) | ((h as u32) as i64)
    }))
    .unwrap_or((128i64 << 32) | 128i64)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeUiSnapToRange(
    _env: JNIEnv,
    _class: JClass,
    raw_fraction: jfloat,
    min_val: jint,
    max_val: jint,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| snap_to_range(raw_fraction, min_val, max_val)))
        .unwrap_or(min_val)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeUiComputeSliderValue(
    _env: JNIEnv,
    _class: JClass,
    pos_x: jfloat,
    width_px: jfloat,
    range_start: jfloat,
    range_end: jfloat,
) -> jfloat {
    catch_unwind(AssertUnwindSafe(|| {
        compute_slider_value(pos_x, width_px, range_start, range_end)
    }))
    .unwrap_or(range_start)
}

// ============================================================================
// Engine / Kernel / Power / Guard / Diagnostics / Sidebar Tools
// ============================================================================

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineResolveCliPath(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let path = runtime().orchestrator.resolve_cli_path().unwrap_or_default();
        to_jstring(&env, &path)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineEnsureBinariesReady(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().orchestrator.ensure_binaries_ready())
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineExecCliJson(
    mut env: JNIEnv,
    _class: JClass,
    args_json: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &args_json);
        let Ok(args) = serde_json::from_str::<Vec<String>>(&raw) else {
            return JNI_FALSE;
        };
        let refs: Vec<&str> = args.iter().map(String::as_str).collect();
        jbool(runtime().orchestrator.exec_cli_args(&refs))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineExecCliOutputJson(
    mut env: JNIEnv,
    _class: JClass,
    args_json: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &args_json);
        let args = serde_json::from_str::<Vec<String>>(&raw).unwrap_or_default();
        let refs: Vec<&str> = args.iter().map(String::as_str).collect();
        let out = runtime().orchestrator.exec_cli_args_output(&refs);
        let encoded = serde_json::to_string(&out).unwrap_or_else(|_| "[]".to_string());
        to_jstring(&env, &encoded)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineStatusJson(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let out = runtime()
            .orchestrator
            .exec_status_json()
            .map(|v| v.to_string())
            .unwrap_or_default();
        to_jstring(&env, &out)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineBuildApplyJson(
    mut env: JNIEnv,
    _class: JClass,
    req_json: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &req_json);
        let Ok(req) = serde_json::from_str::<ApplyProfileRequest>(&raw) else {
            return to_jstring(&env, "{}");
        };
        to_jstring(&env, &build_apply_json_payload(&req).to_string())
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineApplyProfile(
    mut env: JNIEnv,
    _class: JClass,
    req_json: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &req_json);
        let Ok(req) = serde_json::from_str::<ApplyProfileRequest>(&raw) else {
            return JNI_FALSE;
        };
        jbool(runtime().orchestrator.apply_profile(&req))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineRestoreDefaultMode(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().orchestrator.restore_default_mode())
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineRestoreDefaultGovernor(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().orchestrator.restore_default_governor())
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineEnsureSnapshot(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().orchestrator.ensure_snapshot())
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineRestoreAllToStock(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().orchestrator.restore_all_to_stock())
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineSetRefreshRate(
    _env: JNIEnv,
    _class: JClass,
    hz: jint,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().orchestrator.set_display_refresh_rate(hz))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeKernelSetDisplaySaturation(
    _env: JNIEnv,
    _class: JClass,
    level: jfloat,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().orchestrator.set_display_saturation(level))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineSetThermalDisabled(
    _env: JNIEnv,
    _class: JClass,
    disabled: jboolean,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(
            runtime()
                .orchestrator
                .set_thermal_disabled(disabled != JNI_FALSE),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineReconcileStartup(
    _env: JNIEnv,
    _class: JClass,
    active_game: jboolean,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(
            runtime()
                .orchestrator
                .reconcile_startup(active_game != JNI_FALSE),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineApplyTouchProfile(
    mut env: JNIEnv,
    _class: JClass,
    profile_json: JString,
    orientation: jint,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &profile_json);
        let prof = serde_json::from_str::<TouchProfile>(&raw).unwrap_or_default();
        jbool(
            runtime()
                .orchestrator
                .apply_touch_profile(&prof, orientation),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineSetPanelOrientation(
    _env: JNIEnv,
    _class: JClass,
    orientation: jint,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().orchestrator.set_panel_orientation(orientation))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineFormatOrientationLabel(
    env: JNIEnv,
    _class: JClass,
    orientation: jint,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        to_jstring(&env, format_orientation_label(orientation))
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineStartGuard(
    mut env: JNIEnv,
    _class: JClass,
    app_pid: jint,
    floor: jint,
    bat_temp_c: jfloat,
    soc_temp_c: jfloat,
    game_pkg: JString,
    grace_secs: jint,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let pkg = read_jstring(&mut env, &game_pkg);
        let pkg_opt = (!pkg.trim().is_empty()).then_some(pkg.as_str());
        jbool(runtime().orchestrator.start_guard_daemon(
            app_pid,
            floor,
            bat_temp_c,
            soc_temp_c,
            pkg_opt,
            grace_secs,
        ))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineTouchGuardHeartbeat(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().orchestrator.touch_guard_heartbeat())
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeEngineStopGuard(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().orchestrator.stop_guard_daemon())
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativePowerSetBypassCharging(
    _env: JNIEnv,
    _class: JClass,
    enable: jboolean,
    floor: jint,
    max_bat_temp_c: jfloat,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let mut km = runtime().kernel.lock().unwrap_or_else(|e| e.into_inner());
        jbool(runtime().orchestrator.set_bypass_charging(
            &mut km,
            enable != JNI_FALSE,
            floor,
            max_bat_temp_c,
        ))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativePowerRestoreNormalCharging(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().orchestrator.restore_normal_charging())
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativePowerCheckAndEnforceFloor(
    mut env: JNIEnv,
    _class: JClass,
    floor: jint,
    max_bat_temp_c: jfloat,
    prefetched_json: JString,
    has_prefetched: jboolean,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &prefetched_json);
        let parsed = (!raw.trim().is_empty())
            .then(|| serde_json::from_str::<Value>(&raw).ok())
            .flatten();
        let mut km = runtime().kernel.lock().unwrap_or_else(|e| e.into_inner());
        jbool(runtime().orchestrator.check_and_enforce_floor(
            &mut km,
            floor,
            max_bat_temp_c,
            parsed.as_ref(),
            has_prefetched != JNI_FALSE,
        ))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativePowerIsBypassActive(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let mut km = runtime().kernel.lock().unwrap_or_else(|e| e.into_inner());
        jbool(runtime().orchestrator.is_bypass_active(&mut km))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativePowerGetBatteryCapacity(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| {
        let mut km = runtime().kernel.lock().unwrap_or_else(|e| e.into_inner());
        runtime().orchestrator.get_battery_capacity(&mut km)
    }))
    .unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativePowerShouldTripFromStatusJson(
    mut env: JNIEnv,
    _class: JClass,
    status_json: JString,
    floor: jint,
    max_bat_temp_c: jfloat,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &status_json);
        let parsed = (!raw.trim().is_empty())
            .then(|| serde_json::from_str::<Value>(&raw).ok())
            .flatten();
        jbool(should_trip_from_status_json(
            parsed.as_ref(),
            floor,
            max_bat_temp_c,
        ))
    }))
    .unwrap_or(JNI_TRUE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeDiagnosticsDisableTelemetry(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().config_store().is_some_and(|store| {
            runtime().orchestrator.disable_all_telemetry(&store)
        }))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeDiagnosticsRestoreTelemetry(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().config_store().is_some_and(|store| {
            runtime().orchestrator.restore_telemetry(&store)
        }))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeDiagnosticsRepairLegacyJson(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let guard = runtime().config.lock().unwrap_or_else(|e| e.into_inner());
        let res = match guard.as_ref() {
            Some(store) => runtime().orchestrator.repair_legacy_telemetry(store),
            None => gamespace_core::bridge::RepairResult {
                ok: false,
                changes: Vec::new(),
            },
        };
        let encoded = serde_json::to_string(&res).unwrap_or_else(|_| r#"{"ok":false,"changes":[]}"#.to_string());
        to_jstring(&env, &encoded)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeDiagnosticsVerifyJson(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let report = runtime().orchestrator.run_live_verification();
        let encoded = serde_json::to_string(&report)
            .unwrap_or_else(|_| r#"{"items":[],"totalBlocked":0,"totalChecked":0}"#.to_string());
        to_jstring(&env, &encoded)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeDiagnosticsAvailableRamMb(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    catch_unwind(AssertUnwindSafe(|| {
        runtime().orchestrator.get_available_ram_mb()
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeDiagnosticsClearBackgroundJson(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let res = runtime().orchestrator.clear_background_processes();
        let encoded = serde_json::to_string(&res)
            .unwrap_or_else(|_| r#"{"reclaimedMb":0,"processesStopped":0,"availableRamMb":0}"#.to_string());
        to_jstring(&env, &encoded)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeSidebarReadBrightness(
    _env: JNIEnv,
    _class: JClass,
    resource_max: jint,
) -> jfloat {
    catch_unwind(AssertUnwindSafe(|| {
        let res_opt = (resource_max > 0).then_some(resource_max);
        runtime().orchestrator.read_brightness_fraction(res_opt)
    }))
    .unwrap_or(0.7)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeSidebarSetBrightness(
    _env: JNIEnv,
    _class: JClass,
    fraction: jfloat,
    resource_max: jint,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let res_opt = (resource_max > 0).then_some(resource_max);
        jbool(
            runtime()
                .orchestrator
                .set_brightness_fraction(fraction, res_opt),
        )
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeSidebarResolveMaxBrightness(
    _env: JNIEnv,
    _class: JClass,
    sysfs_max: jint,
    resource_max: jint,
    current_raw: jint,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| {
        resolve_max_brightness(
            (sysfs_max > 0).then_some(sysfs_max),
            (resource_max > 0).then_some(resource_max),
            (current_raw >= 0).then_some(current_raw),
        )
    }))
    .unwrap_or(255)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeSidebarIsDndEnabled(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().orchestrator.is_dnd_enabled())
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeSidebarSetDndEnabled(
    _env: JNIEnv,
    _class: JClass,
    enable: jboolean,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().orchestrator.set_dnd_enabled(enable != JNI_FALSE))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeSidebarCaptureScreenshot(
    mut env: JNIEnv,
    _class: JClass,
    dir_path: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let d = read_jstring(&mut env, &dir_path);
        let res = runtime()
            .orchestrator
            .capture_clean_screenshot(&d)
            .unwrap_or_default();
        to_jstring(&env, &res)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeSidebarStartScreenRecord(
    mut env: JNIEnv,
    _class: JClass,
    dir_path: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let d = read_jstring(&mut env, &dir_path);
        let res = runtime()
            .orchestrator
            .start_screen_record(&d)
            .unwrap_or_default();
        to_jstring(&env, &res)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeSidebarStartScreenRecordWithApp(
    mut env: JNIEnv,
    _class: JClass,
    dir_path: JString,
    apk_path: JString,
    active_pkg: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let d = read_jstring(&mut env, &dir_path);
        let apk = read_jstring(&mut env, &apk_path);
        let pkg = read_jstring(&mut env, &active_pkg);
        let res = runtime()
            .orchestrator
            .start_screen_record_with_app(&d, &apk, &pkg)
            .unwrap_or_default();
        to_jstring(&env, &res)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeSidebarStopScreenRecord(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let res = runtime()
            .orchestrator
            .stop_screen_record()
            .unwrap_or_default();
        to_jstring(&env, &res)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeSidebarCheckScreenRecordJson(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let (running, finished) = runtime().orchestrator.is_screen_record_running();
        let raw = json!({
            "running": running,
            "finishedPath": finished
        })
        .to_string();
        to_jstring(&env, &raw)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeSidebarPrepareMultiWindow(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().config_store().is_some_and(|store| runtime().orchestrator.prepare_multi_window(&store)))
    })).unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeSidebarRestoreMultiWindow(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().config_store().is_some_and(|store| runtime().orchestrator.restore_multi_window(&store)))
    })).unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeSidebarLaunchFreeform(
    mut env: JNIEnv,
    _class: JClass,
    component: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let comp = read_jstring(&mut env, &component);
        jbool(runtime().config_store().is_some_and(|store| runtime().orchestrator.launch_freeform_component(&store, &comp)))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeSidebarRestoreSessionOverrides(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(runtime().config_store().is_some_and(|store| runtime().orchestrator.restore_session_tool_overrides(&store)))
    }))
    .unwrap_or(JNI_FALSE)
}

// ============================================================================
// Telemetry & Detector
// ============================================================================

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeTelemetryCollectJson(
    mut env: JNIEnv,
    _class: JClass,
    active_pkg: JString,
    session_tb_applied: jboolean,
    tb_tripped: jboolean,
    screen_interactive: jboolean,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let pkg = read_jstring(&mut env, &active_pkg);
        let pkg_opt = (!pkg.trim().is_empty()).then_some(pkg.as_str());
        let mut km = runtime().kernel.lock().unwrap_or_else(|e| e.into_inner());
        let data = runtime().orchestrator.collect_telemetry(
            &mut km,
            pkg_opt,
            session_tb_applied != JNI_FALSE,
            tb_tripped != JNI_FALSE,
            screen_interactive != JNI_FALSE,
        );
        let raw = match data {
            Some(t) => serde_json::to_string(&t).unwrap_or_default(),
            None => String::new(),
        };
        to_jstring(&env, &raw)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeDetectorIsIgnoredPkg(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg);
        jbool(is_ignored_transition_package_name(&p))
    }))
    .unwrap_or(JNI_TRUE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeDetectorComputeWindowStart(
    _env: JNIEnv,
    _class: JClass,
    last_ts: jlong,
    now_ms: jlong,
) -> jlong {
    catch_unwind(AssertUnwindSafe(|| {
        compute_usage_event_window_start(last_ts, now_ms)
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeDetectorSelectLatestEventJson(
    mut env: JNIEnv,
    _class: JClass,
    events_json: JString,
    last_ts: jlong,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &events_json);
        let events = serde_json::from_str::<Vec<ForegroundEventInput>>(&raw).unwrap_or_default();
        let sel = select_latest_foreground_event(&events, last_ts);
        let out = serde_json::to_string(&sel).unwrap_or_else(|_| "{}".to_string());
        to_jstring(&env, &out)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeDetectorProcCheckJson(
    mut env: JNIEnv,
    _class: JClass,
    pkgs_json: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &pkgs_json);
        let out = serde_json::from_str::<Vec<String>>(&raw).ok()
            .and_then(|pkgs| runtime().orchestrator.proc_check(&pkgs))
            .and_then(|res| serde_json::to_string(&res).ok())
            .unwrap_or_default();
        to_jstring(&env, &out)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeDetectorParseProcCheckJson(
    mut env: JNIEnv,
    _class: JClass,
    lines_json: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &lines_json);
        let out = serde_json::from_str::<Vec<String>>(&raw).ok()
            .and_then(|lines| parse_proc_check_response(&lines))
            .and_then(|res| serde_json::to_string(&res).ok())
            .unwrap_or_default();
        to_jstring(&env, &out)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeDetectorIsPackageVisible(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg);
        jbool(runtime().orchestrator.is_package_visible_via_root(&p))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeDetectorIsThermalValid(
    _env: JNIEnv,
    _class: JClass,
    temp_c: jfloat,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| jbool(is_thermal_reading_valid(temp_c)))).unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeDetectorIsThermalExceeded(
    _env: JNIEnv,
    _class: JClass,
    temp_c: jfloat,
    threshold_c: jfloat,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(is_thermal_threshold_exceeded(temp_c, threshold_c))
    }))
    .unwrap_or(JNI_FALSE)
}

// ============================================================================
// Gyro Rate Estimator
// ============================================================================

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeGyroOnSample(
    _env: JNIEnv,
    _class: JClass,
    timestamp_ns: jlong,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| {
        let mut est = runtime()
            .gyro_estimator
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        est.on_sample(timestamp_ns).unwrap_or(-1)
    }))
    .unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeGyroResetEstimator(
    _env: JNIEnv,
    _class: JClass,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        runtime()
            .gyro_estimator
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .reset();
    }));
}

// ============================================================================
// Macro DSL, Mapping Store & Native Rust TouchEngine
// ============================================================================

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMacroParseJson(
    mut env: JNIEnv,
    _class: JClass,
    script: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let s = read_jstring(&mut env, &script);
        let prog = parse_macro_script(&s);
        let out = serde_json::to_string(&prog).unwrap_or_else(|_| "{}".to_string());
        to_jstring(&env, &out)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMacroParseWithOverlayJson(
    mut env: JNIEnv,
    _class: JClass,
    script: JString,
    screen_w: jint,
    screen_h: jint,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let text = read_jstring(&mut env, &script);
        let preview = parse_macro_with_overlay(&text, screen_w, screen_h);
        to_jstring(&env, &serde_json::to_string(&preview).unwrap_or_default())
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMacroExtractVisualOverlayJson(
    mut env: JNIEnv,
    _class: JClass,
    script: JString,
    screen_w: jint,
    screen_h: jint,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let s = read_jstring(&mut env, &script);
        let ov = extract_visual_overlay(&s, screen_w, screen_h);
        let out = serde_json::to_string(&ov).unwrap_or_else(|_| "{}".to_string());
        to_jstring(&env, &out)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMappingHasSavedStore(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg);
        let guard = runtime()
            .mapping_store
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        jbool(guard.as_ref().is_some_and(|m| m.has_saved_store(&p)))
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMappingLoadStoreJson(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg);
        let guard = runtime()
            .mapping_store
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let store = guard
            .as_ref()
            .map(|m| m.load_store(&p))
            .unwrap_or_else(|| GameMappingStore::default_for(&p));
        let out = serde_json::to_string(&store).unwrap_or_else(|_| "{}".to_string());
        to_jstring(&env, &out)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMappingSaveStoreJson(
    mut env: JNIEnv,
    _class: JClass,
    store_json: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &store_json);
        let Ok(store) = serde_json::from_str::<GameMappingStore>(&raw) else {
            return JNI_FALSE;
        };
        let guard = runtime()
            .mapping_store
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        jbool(guard.as_ref().is_some_and(|m| m.save_store(&store)))
    }))
    .unwrap_or(JNI_FALSE)
}

fn mapping_change_json(result: Option<Result<GameMappingStore, String>>) -> String {
    match result {
        Some(Ok(store)) => serde_json::to_string(&store).unwrap_or_default(),
        Some(Err(err)) => {
            log::warn!("Mapping change rejected: {}", err);
            String::new()
        }
        None => String::new(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMappingSaveNodesJson(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
    profile_id: JString,
    nodes_json: JString,
    base_w: jint,
    base_h: jint,
    activate: jboolean,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg);
        let pid = read_jstring(&mut env, &profile_id);
        let pid_opt = (!pid.trim().is_empty()).then_some(pid.as_str());
        let raw_nodes = read_jstring(&mut env, &nodes_json);
        let Ok(nodes) = serde_json::from_str::<Vec<MappingNodeConfig>>(&raw_nodes) else {
            return to_jstring(&env, "");
        };
        let guard = runtime()
            .mapping_store
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let store = guard
            .as_ref()
            .map(|m| {
                m.save_nodes_to_profile(&p, pid_opt, nodes, base_w, base_h, activate != JNI_FALSE)
            });
        let out = mapping_change_json(store);
        to_jstring(&env, &out)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMappingCreateProfileJson(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
    name: JString,
    base_w: jint,
    base_h: jint,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg);
        let n = read_jstring(&mut env, &name);
        let guard = runtime()
            .mapping_store
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let store = guard
            .as_ref()
            .map(|m| m.create_profile(&p, &n, base_w, base_h));
        let out = mapping_change_json(store);
        to_jstring(&env, &out)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMappingRenameProfileJson(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
    profile_id: JString,
    new_name: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg);
        let pid = read_jstring(&mut env, &profile_id);
        let nn = read_jstring(&mut env, &new_name);
        let guard = runtime()
            .mapping_store
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let store = guard
            .as_ref()
            .map(|m| m.rename_profile(&p, &pid, &nn));
        let out = mapping_change_json(store);
        to_jstring(&env, &out)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMappingSelectActiveProfileJson(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
    profile_id: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg);
        let pid = read_jstring(&mut env, &profile_id);
        let guard = runtime()
            .mapping_store
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let store = guard
            .as_ref()
            .map(|m| m.select_active_profile(&p, &pid));
        let out = mapping_change_json(store);
        to_jstring(&env, &out)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMappingDeleteProfileJson(
    mut env: JNIEnv,
    _class: JClass,
    pkg: JString,
    profile_id: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let p = read_jstring(&mut env, &pkg);
        let pid = read_jstring(&mut env, &profile_id);
        let guard = runtime()
            .mapping_store
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let store = guard
            .as_ref()
            .map(|m| m.delete_profile(&p, &pid));
        let out = mapping_change_json(store);
        to_jstring(&env, &out)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMappingSanitizeLoopCount(
    mut env: JNIEnv,
    _class: JClass,
    raw: JString,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| {
        let r = read_jstring(&mut env, &raw);
        sanitize_loop_count((!r.is_empty()).then_some(r.as_str()))
    }))
    .unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMappingClampCoordPx(
    _env: JNIEnv,
    _class: JClass,
    value: jint,
    bound_px: jint,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| clamp_coord_px(value, bound_px))).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMappingOffsetCoordPx(
    _env: JNIEnv,
    _class: JClass,
    base: jint,
    delta: jint,
    bound_px: jint,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| offset_coord_px(base, delta, bound_px))).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMappingSafeNormToPx(
    _env: JNIEnv,
    _class: JClass,
    norm: jfloat,
    bound: jint,
    fallback: jfloat,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| safe_norm_to_px(norm, bound, fallback))).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMappingSafeNormToCoordPx(
    _env: JNIEnv,
    _class: JClass,
    norm: jfloat,
    bound: jint,
    fallback: jfloat,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| {
        safe_norm_to_coord_px(norm, bound, fallback)
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeMappingComputeNextNodeCounter(
    mut env: JNIEnv,
    _class: JClass,
    labels_json: JString,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &labels_json);
        let labels = serde_json::from_str::<Vec<String>>(&raw).unwrap_or_default();
        let refs: Vec<&str> = labels.iter().map(String::as_str).collect();
        compute_next_node_counter(&refs)
    }))
    .unwrap_or(1)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeTouchEnginePrepare(
    _env: JNIEnv,
    _class: JClass,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let rt = runtime();
        rt.ensure_touch_engine();
        if let Some(ref eng) = *rt.touch_engine.lock().unwrap_or_else(|e| e.into_inner()) {
            eng.prepare_async();
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeTouchEngineUpdateBounds(
    _env: JNIEnv,
    _class: JClass,
    screen_w: jint,
    screen_h: jint,
    rotation: jint,
    profile_w: jint,
    profile_h: jint,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let b = DisplayBounds {
            screen_w: screen_w.max(1),
            screen_h: screen_h.max(1),
            rotation,
            profile_w: profile_w.max(1),
            profile_h: profile_h.max(1),
        };
        *runtime()
            .touch_bounds
            .lock()
            .unwrap_or_else(|e| e.into_inner()) = b;
    }));
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeTouchEngineOnTriggerTouch(
    mut env: JNIEnv,
    _class: JClass,
    node_json: JString,
    action_masked: jint,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let raw = read_jstring(&mut env, &node_json);
        let Ok(node) = serde_json::from_str::<MappingNodeConfig>(&raw) else {
            return;
        };
        let rt = runtime();
        rt.ensure_touch_engine();
        if let Some(ref eng) = *rt.touch_engine.lock().unwrap_or_else(|e| e.into_inner()) {
            eng.on_trigger_touch(&node, action_masked);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeTouchEnginePause(
    _env: JNIEnv,
    _class: JClass,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Some(ref eng) = *runtime()
            .touch_engine
            .lock()
            .unwrap_or_else(|e| e.into_inner())
        {
            eng.pause_injection();
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeTouchEngineCancelAll(
    _env: JNIEnv,
    _class: JClass,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Some(ref eng) = *runtime()
            .touch_engine
            .lock()
            .unwrap_or_else(|e| e.into_inner())
        {
            eng.cancel_all();
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeTouchEngineShutdown(
    _env: JNIEnv,
    _class: JClass,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Some(eng) = runtime()
            .touch_engine
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .take()
        {
            eng.destroy();
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeTouchEngineLastError(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let err = runtime()
            .touch_engine
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
            .and_then(|e| e.last_error())
            .unwrap_or_default();
        to_jstring(&env, &err)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeTouchEngineActiveSlotCount(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| {
        runtime()
            .touch_engine
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
            .map(|e| e.active_slot_count() as i32)
            .unwrap_or(0)
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeTouchEngineIsPaused(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        jbool(
            runtime()
                .touch_engine
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .as_ref()
                .map(|e| e.is_paused())
                .unwrap_or(true),
        )
    }))
    .unwrap_or(JNI_TRUE)
}

// ============================================================================
// Rotating Live Logger
// ============================================================================

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeLoggerInit(
    mut env: JNIEnv,
    _class: JClass,
    log_dir: JString,
    enabled: jboolean,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let dir = read_jstring(&mut env, &log_dir);
        if !dir.trim().is_empty() {
            runtime()
                .live_logger
                .init(PathBuf::from(dir.trim()), enabled != JNI_FALSE);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeLoggerSetEnabled(
    _env: JNIEnv,
    _class: JClass,
    enabled: jboolean,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let on = enabled != JNI_FALSE;
        if runtime()
            .update_config(|c| c.live_log_enabled = on)
            .is_err()
        {
            return JNI_FALSE;
        }
        runtime().live_logger.set_enabled(on);
        JNI_TRUE
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeLoggerIsEnabled(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| jbool(runtime().live_logger.is_enabled())))
        .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeLoggerRevision(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    catch_unwind(AssertUnwindSafe(|| runtime().live_logger.revision() as i64)).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeLoggerAppend(
    mut env: JNIEnv,
    _class: JClass,
    level: JString,
    tag: JString,
    msg: JString,
    force: jboolean,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let l = read_jstring(&mut env, &level);
        let t = read_jstring(&mut env, &tag);
        let m = read_jstring(&mut env, &msg);
        runtime().live_logger.append(&l, &t, &m, force != JNI_FALSE);
    }));
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeLoggerReadTailJson(
    env: JNIEnv,
    _class: JClass,
    max_lines: jint,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let lines = runtime()
            .live_logger
            .read_tail(max_lines.clamp(1, 200) as usize);
        let out = serde_json::to_string(&lines).unwrap_or_else(|_| "[]".to_string());
        to_jstring(&env, &out)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeLoggerTotalBytes(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    catch_unwind(AssertUnwindSafe(|| {
        runtime().live_logger.total_bytes() as i64
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeLoggerClear(
    _env: JNIEnv,
    _class: JClass,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        runtime().live_logger.clear_logs();
    }));
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeLoggerWriteCrash(
    mut env: JNIEnv,
    _class: JClass,
    header: JString,
    stacktrace: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let h = read_jstring(&mut env, &header);
        let st = read_jstring(&mut env, &stacktrace);
        let path = runtime()
            .live_logger
            .write_crash(&h, &st)
            .map(|p| p.to_string_lossy().into_owned())
            .unwrap_or_default();
        to_jstring(&env, &path)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeLoggerCaptureBundle(
    mut env: JNIEnv,
    _class: JClass,
    header: JString,
    exit_reasons: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let h = read_jstring(&mut env, &header);
        let er = read_jstring(&mut env, &exit_reasons);
        let path = runtime()
            .orchestrator
            .capture_diagnostic_bundle(&runtime().live_logger, &h, &er)
            .unwrap_or_default();
        to_jstring(&env, &path)
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_nativecore_RustCore_nativeLoggerExitReasonName(
    env: JNIEnv,
    _class: JClass,
    reason: jint,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        to_jstring(&env, &LiveLogger::exit_reason_name(reason))
    }))
    .unwrap_or(std::ptr::null_mut())
}
