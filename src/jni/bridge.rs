use jni::objects::{JClass, JLongArray};
use jni::sys::{jboolean, jfloat, jint, jlong, JNI_FALSE, JNI_TRUE};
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

            JNI_TRUE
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
    floor_percent: jint,
    max_bat_temp_c: jfloat,
) -> jboolean {
    let floor = if floor_percent > 0 {
        Some(floor_percent.clamp(10, 50) as u8)
    } else {
        None
    };
    let max_temp = if max_bat_temp_c > 0.0 && max_bat_temp_c.is_finite() {
        Some(max_bat_temp_c)
    } else {
        None
    };
    with_kernel(|km| {
        km.power.update_safety_config(floor, max_temp);
        match km.power.tick_safety_monitor() {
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
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_nativeReadTelemetry(
    env: JNIEnv,
    _class: JClass,
    out_array: JLongArray,
) -> jboolean {
    let len = match env.get_array_length(&out_array) {
        Ok(l) => l,
        Err(_) => return JNI_FALSE,
    };
    if len < 12 {
        return JNI_FALSE;
    }

    let snap = with_kernel(|km| km.read_telemetry_snapshot());
    let buf: [jlong; 12] = [
        snap.cpu_little_mhz.map(|v| v as jlong).unwrap_or(-1),
        snap.cpu_big_mhz.map(|v| v as jlong).unwrap_or(-1),
        snap.cpu_prime_mhz.map(|v| v as jlong).unwrap_or(-1),
        snap.gpu_mhz.map(|v| v as jlong).unwrap_or(-1),
        snap.gpu_load_pct.map(|v| v as jlong).unwrap_or(-1),
        snap.soc_temp_c
            .filter(|t| t.is_finite())
            .map(|t| (t * 1000.0).round() as jlong)
            .unwrap_or(-1),
        snap.bat_temp_c
            .filter(|t| t.is_finite())
            .map(|t| (t * 10.0).round() as jlong)
            .unwrap_or(-1),
        snap.voltage_now_uv.map(|v| v as jlong).unwrap_or(-1),
        snap.current_now_ua.unwrap_or(i64::MIN) as jlong,
        snap.battery_pct.map(|v| v as jlong).unwrap_or(-1),
        snap.charge_stop
            .map(|b| if b { 1 } else { 0 })
            .unwrap_or(-1),
        snap.display_fps.map(|v| v as jlong).unwrap_or(-1),
    ];

    match env.set_long_array_region(&out_array, 0, &buf) {
        Ok(()) => JNI_TRUE,
        Err(e) => {
            log::warn!("nativeReadTelemetry array copy error: {}", e);
            JNI_FALSE
        }
    }
}
