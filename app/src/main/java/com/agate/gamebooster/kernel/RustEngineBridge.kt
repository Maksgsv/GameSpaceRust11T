package com.agate.gamebooster.kernel

import android.content.Context
import android.os.Process
import com.agate.gamebooster.nativecore.RustCore
import com.agate.gamebooster.service.GameSpaceNative
import org.json.JSONObject

object RustEngineBridge {
    const val AGATE_DIR = "/data/adb/agate"

    @Volatile
    private var cachedAppContext: Context? = null

    fun initContext(context: Context?) {
        val appCtx = context?.applicationContext ?: context ?: return
        cachedAppContext = appCtx
        RustCore.ensureBootstrapped(appCtx)
    }

    fun resolveCliPath(context: Context? = null): String? {
        initContext(context)
        if (!RustCore.isLoaded) return null
        return RustCore.nativeEngineResolveCliPath().takeIf { it.isNotBlank() }
    }

    fun ensureBinariesReady(context: Context? = null): Boolean {
        initContext(context)
        if (GameSpaceNative.isLoaded) {
            try { GameSpaceNative.nativeInit() } catch (_: Throwable) {}
        }
        return RustCore.isLoaded && RustCore.nativeEngineEnsureBinariesReady()
    }

    fun execCliArgs(vararg args: String, context: Context? = null): Boolean {
        initContext(context)
        if (!RustCore.isLoaded) return false
        return RustCore.nativeEngineExecCliJson(RustCore.stringListToJsonArray(args.toList()))
    }

    fun execCliArgsOutput(vararg args: String, context: Context? = null): List<String> {
        initContext(context)
        if (!RustCore.isLoaded) return emptyList()
        return RustCore.jsonArrayToStringList(
            RustCore.nativeEngineExecCliOutputJson(RustCore.stringListToJsonArray(args.toList()))
        )
    }

    fun execStatusJson(context: Context? = null): JSONObject? {
        initContext(context)
        if (!RustCore.isLoaded) return null
        return RustCore.parseJsonObjectOrNull(RustCore.nativeEngineStatusJson())
    }

    fun startGuardDaemon(
        appPid: Int = Process.myPid(),
        batteryFloorPercent: Int = 20,
        maxBatteryTempC: Float = 48.0f,
        maxSocTempC: Float = 85.0f,
        context: Context? = null,
        gamePackage: String? = null,
        appDeathGraceSecs: Int = 90
    ): Boolean {
        initContext(context)
        if (!RustCore.isLoaded) return false
        return RustCore.nativeEngineStartGuard(
            appPid,
            batteryFloorPercent,
            maxBatteryTempC,
            maxSocTempC,
            gamePackage ?: "",
            appDeathGraceSecs
        )
    }

    fun touchHeartbeat(context: Context? = null): Boolean {
        initContext(context)
        return RustCore.isLoaded && RustCore.nativeEngineTouchGuardHeartbeat()
    }

    fun stopGuardDaemon(): Boolean =
        RustCore.isLoaded && RustCore.nativeEngineStopGuard()
}
