//! JNI C-ABI Bridge for Android Application Integration

use jni::objects::JClass;
use jni::sys::{jboolean, jfloat, jint};
use jni::JNIEnv;
use std::sync::Mutex;

use crate::guard::WatchdogDaemon;
use crate::kernel::thermal::ThermalController;
use crate::kernel::KernelManager;

static KERNEL_MGR: Mutex<Option<KernelManager>> = Mutex::new(None);

fn with_kernel<F, R>(f: F) -> R
where
    F: FnOnce(&mut KernelManager) -> R,
{
    let mut lock = KERNEL_MGR.lock().unwrap();
    if lock.is_none() {
        *lock = Some(KernelManager::new());
    }
    f(lock.as_mut().unwrap())
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_initNativeEngine(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    with_kernel(|k| {
        let _ = k.ensure_snapshot();
    });
    1
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_applyPerformanceMode(
    _env: JNIEnv,
    _class: JClass,
    mode: jint,
) -> jboolean {
    with_kernel(|k| {
        let res = match mode {
            2 => k.apply_extreme_mode(),
            1 => k.apply_balanced_mode(),
            _ => k.restore_default_mode(),
        };
        if res.is_ok() {
            1
        } else {
            0
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_restoreStockDefaults(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    with_kernel(|k| {
        if k.restore_default_mode().is_ok() {
            1
        } else {
            0
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_setChargeStop(
    _env: JNIEnv,
    _class: JClass,
    enable: jboolean,
) -> jboolean {
    with_kernel(|k| {
        if enable != 0 {
            if k.power.enable_charge_stop().unwrap_or(false) {
                1
            } else {
                0
            }
        } else {
            let _ = k.power.disable_charge_stop();
            1
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_setThermalBypass(
    _env: JNIEnv,
    _class: JClass,
    enable: jboolean,
) -> jboolean {
    if enable != 0 {
        if ThermalController::disable_thermal_throttling().is_ok() {
            1
        } else {
            0
        }
    } else {
        let _ = ThermalController::restore_thermal_defaults();
        1
    }
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_getBatteryTemperature(
    _env: JNIEnv,
    _class: JClass,
) -> jfloat {
    with_kernel(|k| {
        k.power
            .read_battery_temperature()
            .unwrap_or_else(|_| ThermalController::get_battery_temp_c())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_getSocTemperature(
    _env: JNIEnv,
    _class: JClass,
) -> jfloat {
    ThermalController::get_soc_temp_c()
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_getBatteryCapacity(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    with_kernel(|k| k.power.read_battery_capacity().unwrap_or(0) as jint)
}

#[no_mangle]
pub extern "system" fn Java_com_agate_gamebooster_service_GameSpaceNative_pingHeartbeat(
    _env: JNIEnv,
    _class: JClass,
) {
    let _ = WatchdogDaemon::ping_heartbeat();
}
