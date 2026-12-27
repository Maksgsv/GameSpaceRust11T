package com.agate.gamebooster.recorder

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import java.io.Closeable

/**
 * Bootstraps a minimal Android framework environment inside standalone root `app_process`
 * without requiring an Android Application lifecycle.
 *
 * Provides:
 * - Main looper initialization (`Looper.prepareMainLooper()` if absent)
 * - Dedicated background [HandlerThread] looper for framework callbacks (`AudioPolicy`, `DisplayManagerGlobal`)
 * - Reflective `ActivityThread.systemMain()` context lookup
 * - Android 12-16 compatible [FakeContext] with explicit [AttributionSource] identity matching
 *   to satisfy AudioFlinger's `ValidatedAttributionSourceState` checks on Android 15/16.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "NewApi")
class AppProcessEnvironment private constructor(
    val systemBaseContext: Context?,
    private val callbackThread: HandlerThread
) : Closeable {

    val callbackLooper: Looper = callbackThread.looper
    val callbackHandler: Handler = Handler(callbackLooper)

    /**
     * Primary [FakeContext] matching the running process UID (`root` for UID 0, `com.android.shell` for UID 2000).
     */
    val primaryContext: FakeContext = createFakeContext(
        packageName = defaultPackageNameForUid(Process.myUid()),
        uid = Process.myUid()
    )

    /**
     * Ordered candidate [FakeContext] instances for Android 14-16 AudioFlinger / DisplayManager
     * identity compatibility across stock AOSP and custom ROMs.
     */
    fun candidateAudioContexts(preferredPackage: String? = null): List<FakeContext> {
        val myUid = Process.myUid()
        val candidates = ArrayList<FakeContext>(5)

        if (myUid == 0) {
            // Root UID 0: AOSP AppOps resolves uid 0 -> "root", while AudioFlinger's
            // ValidatedAttributionSourceState::createFromTrustedUidNoPackage accepts uid 0 with
            // "root" or null packageName, and some ROMs accept "com.android.shell".
            candidates.add(createFakeContext(packageName = "root", uid = 0))
            candidates.add(createFakeContext(packageName = null, uid = 0))
            candidates.add(createFakeContext(packageName = SHELL_PACKAGE, uid = 0))
            candidates.add(createFakeContext(packageName = SHELL_PACKAGE, uid = SHELL_UID))
            candidates.add(createFakeContext(packageName = ANDROID_PACKAGE, uid = 0))
        } else if (myUid == SHELL_UID) {
            candidates.add(createFakeContext(packageName = SHELL_PACKAGE, uid = SHELL_UID))
            candidates.add(createFakeContext(packageName = null, uid = SHELL_UID))
            candidates.add(createFakeContext(packageName = ANDROID_PACKAGE, uid = SHELL_UID))
        } else {
            val pkg = preferredPackage?.takeIf { it.isNotBlank() } ?: SHELL_PACKAGE
            candidates.add(createFakeContext(packageName = pkg, uid = myUid))
            candidates.add(createFakeContext(packageName = SHELL_PACKAGE, uid = myUid))
        }

        return candidates
    }

    fun createFakeContext(packageName: String?, uid: Int = Process.myUid()): FakeContext {
        return FakeContext(
            base = systemBaseContext,
            fakePackageName = packageName,
            fakeUid = uid
        )
    }

    override fun close() {
        runCatching { callbackThread.quitSafely() }
    }

    /**
     * Lightweight [ContextWrapper] that supplies package identity, [AttributionSource], and
     * system service delegation when running under `app_process`.
     */
    class FakeContext(
        base: Context?,
        private val fakePackageName: String?,
        private val fakeUid: Int
    ) : ContextWrapper(base) {

        private val cachedAttributionSource: AttributionSource? by lazy {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                buildAttributionSource(fakeUid, fakePackageName)
            } else {
                null
            }
        }

        override fun getPackageName(): String = fakePackageName ?: SHELL_PACKAGE

        override fun getOpPackageName(): String = fakePackageName ?: SHELL_PACKAGE

        override fun getAttributionTag(): String? = null

        override fun getAttributionSource(): AttributionSource {
            val custom = cachedAttributionSource
            if (custom != null) return custom
            if (baseContext != null) return super.getAttributionSource()
            return AttributionSource.Builder(Process.myUid()).build()
        }

        override fun getApplicationContext(): Context = this

        override fun getSystemService(name: String): Any? {
            return if (baseContext != null) {
                runCatching { baseContext.getSystemService(name) }.getOrNull()
            } else {
                null
            }
        }

        fun rawPackageNameOrNull(): String? = fakePackageName

        fun uid(): Int = fakeUid

        fun describe(): String = "FakeContext(uid=$fakeUid, pkg=${fakePackageName ?: "<null>"})"
    }

    companion object {
        const val SHELL_PACKAGE = "com.android.shell"
        const val ANDROID_PACKAGE = "android"
        const val SHELL_UID = 2000

        fun defaultPackageNameForUid(uid: Int): String {
            return when (uid) {
                0 -> "root"
                SHELL_UID -> SHELL_PACKAGE
                else -> SHELL_PACKAGE
            }
        }

        /**
         * Prepares Looper, ActivityThread system context, and callback HandlerThread.
         */
        fun initialize(): AppProcessEnvironment {
            ensureMainLooper()
            val systemContext = obtainSystemContext()
            val thread = HandlerThread("GameSpaceRecCallback").apply {
                isDaemon = true
                start()
            }
            return AppProcessEnvironment(systemContext, thread)
        }

        private fun ensureMainLooper() {
            if (Looper.getMainLooper() != null) return
            try {
                @Suppress("DEPRECATION")
                Looper.prepareMainLooper()
            } catch (t: Throwable) {
                RecorderLog.warn("prepareMainLooper failed (${t.message}); trying Looper.prepare()")
                runCatching {
                    if (Looper.myLooper() == null) {
                        Looper.prepare()
                    }
                }
            }
        }

        private fun obtainSystemContext(): Context? {
            return try {
                val atClass = Class.forName("android.app.ActivityThread")
                var thread = runCatching {
                    atClass.getMethod("currentActivityThread").invoke(null)
                }.getOrNull()

                if (thread == null) {
                    thread = runCatching {
                        atClass.getMethod("systemMain").invoke(null)
                    }.getOrNull()
                }

                if (thread == null) {
                    thread = runCatching {
                        val ctor = atClass.getDeclaredConstructor()
                        ctor.isAccessible = true
                        ctor.newInstance()
                    }.getOrNull()
                }

                if (thread != null) {
                    runCatching {
                        atClass.getMethod("getSystemContext").invoke(thread) as? Context
                    }.getOrNull()
                } else {
                    null
                }
            } catch (t: Throwable) {
                RecorderLog.warn("ActivityThread systemContext bootstrap unavailable: ${t.message}")
                null
            }
        }

        private fun buildAttributionSource(uid: Int, packageName: String?): AttributionSource? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
            return try {
                val builder = AttributionSource.Builder(uid)
                // Always invoke setPackageName explicitly so Android 15/16 receives the exact
                // intended package (including null when testing NoPackage validation).
                builder.setPackageName(packageName)
                // On Android 14+, setPid(int) exists as a hidden/system builder method; set it when present.
                runCatching {
                    val setPid = builder.javaClass.getMethod("setPid", Int::class.javaPrimitiveType)
                    setPid.invoke(builder, Process.myPid())
                }
                builder.build()
            } catch (t: Throwable) {
                RecorderLog.warn("AttributionSource.Builder($uid, $packageName) failed: ${t.message}")
                null
            }
        }
    }
}

/**
 * Lightweight stderr logger so diagnostics never pollute stdout and are always captured cleanly.
 */
object RecorderLog {
    private const val TAG = "[RootScreenRecorder]"

    fun info(message: String) {
        System.err.println("$TAG INFO: $message")
    }

    fun warn(message: String) {
        System.err.println("$TAG WARN: $message")
    }

    fun error(message: String, throwable: Throwable? = null) {
        System.err.println("$TAG ERROR: $message")
        throwable?.printStackTrace(System.err)
    }
}
