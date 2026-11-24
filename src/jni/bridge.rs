use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jfloat, jint, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::sync::{Mutex, Once};

use crate::kernel::KernelManager;

static LOGGER_INIT: Once = Once::new();
static KERNEL_MANAGER: Mutex<Option<KernelManager>> = Mutex::new(None);

fn init_android_logger() {
    LOGGER_INIT.call_once(|| {
        #[cfg(target_os = "android")]
        {
            android_logger::init_once(
                android_logger::Config::default()
                    .with_max_level(log::LevelFilter::Info)
                    .with_tag("GameSpaceRust"),
            );
        }
    });
}

fn with_kernel<F, R>(f: F) -> R
where
    F: FnOnce(&mut KernelManager) -> R,
{
    init_android_logger();
    let mut guard = KERNEL_MANAGER
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    let km = guard.get_or_insert_with(KernelManager::new);
    f(km)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeInit(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    with_kernel(|km| match km.ensure_snapshot() {
        Ok(()) => JNI_TRUE,
        Err(e) => {
            log::warn!("nativeInit snapshot check note: {}", e);
            // Initialization itself stays non-fatal on non-root unprivileged app UIDs;
            // root CLI binary (`gamespace_cli`) captures/writes root baseline when elevated.
            JNI_TRUE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeApplyExtreme(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    with_kernel(|km| match km.apply_extreme_mode() {
        Ok(()) => JNI_TRUE,
        Err(e) => {
            log::error!("nativeApplyExtreme failed: {}", e);
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeApplyBalanced(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    with_kernel(|km| match km.apply_balanced_mode() {
        Ok(()) => JNI_TRUE,
        Err(e) => {
            log::error!("nativeApplyBalanced failed: {}", e);
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeRestoreDefault(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    with_kernel(|km| match km.restore_default_mode() {
        Ok(()) => JNI_TRUE,
        Err(e) => {
            log::error!("nativeRestoreDefault failed: {}", e);
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeReadBatteryTemp(
    _env: JNIEnv,
    _class: JClass,
) -> jfloat {
    with_kernel(|km| km.power.read_battery_temperature().unwrap_or(-1.0))
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeReadMaxSocTemp(
    _env: JNIEnv,
    _class: JClass,
) -> jfloat {
    with_kernel(|km| km.read_max_soc_temp_c().unwrap_or(-1.0))
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeReadBatteryCapacity(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    with_kernel(|km| {
        km.power
            .read_battery_capacity()
            .map(|c| c as i32)
            .unwrap_or(-1)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeTickSafetyMonitor(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    with_kernel(|km| match km.power.tick_safety_monitor() {
        Ok(tripped) => {
            if tripped {
                JNI_TRUE
            } else {
                JNI_FALSE
            }
        }
        Err(e) => {
            log::warn!("nativeTickSafetyMonitor error: {}", e);
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeSetTouchPreset(
    mut env: JNIEnv,
    _class: JClass,
    preset_name: JString,
) -> jboolean {
    let name: String = match env.get_string(&preset_name) {
        Ok(s) => s.into(),
        Err(e) => {
            log::error!("Invalid preset JString: {}", e);
            return JNI_FALSE;
        }
    };

    with_kernel(|km| {
        let preset = match name.as_str() {
            "extreme" => crate::kernel::touch::TouchPreset::extreme(),
            "balanced" => crate::kernel::touch::TouchPreset::balanced(),
            _ => {
                log::warn!("Unknown touch preset '{}'", name);
                return JNI_FALSE;
            }
        };
        match km.touch.apply_preset(preset) {
            Ok(()) => JNI_TRUE,
            Err(e) => {
                log::warn!("nativeSetTouchPreset failed (likely unprivileged app UID; use gamespace_cli over root): {}", e);
                JNI_FALSE
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeGetStatusJson(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let json = with_kernel(|km| {
        let bat_temp = km.power.read_battery_temperature().unwrap_or(-1.0);
        let soc_temp = km.read_max_soc_temp_c().unwrap_or(-1.0);
        let cap = km.power.read_battery_capacity().map(|c| c as i32).unwrap_or(-1);
        let charge_stop = km.power.is_suspended();
        format!(
            "{{\"batTempC\":{:.1},\"socTempC\":{:.1},\"batteryPct\":{},\"chargeStop\":{}}}",
            bat_temp, soc_temp, cap, charge_stop
        )
    });

    match env.new_string(json) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
