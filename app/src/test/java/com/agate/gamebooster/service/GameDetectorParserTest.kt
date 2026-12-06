package com.agate.gamebooster.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameDetectorParserTest {

    @Test
    fun parseForegroundWindowStatePrefersNonIgnoredCurrentFocusOverFocusedApp() {
        val dumpsysOutput = """
            mCurrentFocus=Window{1a2b3c u0 com.miHoYo.GenshinImpact/com.miHoYo.GetMobileInfo.MainActivity}
            mFocusedApp=ActivityRecord{9d8e7f u0 com.miui.home/.launcher.Launcher t12}
        """.trimIndent()

        val (pkg, selfFocused) = GameDetectorService.parseForegroundWindowState(
            focusOutput = dumpsysOutput,
            selfPackageName = "com.agate.gamebooster"
        )

        assertEquals("com.miHoYo.GenshinImpact", pkg)
        assertFalse(selfFocused)
    }

    @Test
    fun parseForegroundWindowStateFallsBackToFocusedAppWhenCurrentFocusIsIgnored() {
        val dumpsysOutput = """
            mCurrentFocus=Window{111 u0 com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME}
            mFocusedApp=ActivityRecord{222 u0 com.tencent.ig/com.epicgames.ue4.SplashActivity t44}
        """.trimIndent()

        val (pkg, selfFocused) = GameDetectorService.parseForegroundWindowState(
            focusOutput = dumpsysOutput,
            selfPackageName = "com.agate.gamebooster"
        )

        assertEquals("com.tencent.ig", pkg)
        assertFalse(selfFocused)
    }

    @Test
    fun parseForegroundWindowStateMarksSelfFocusedWhenOnlyInCurrentFocus() {
        val dumpsysOutput = """
            mCurrentFocus=Window{333 u0 com.agate.gamebooster/.ui.MainActivity}
        """.trimIndent()

        val (pkg, selfFocused) = GameDetectorService.parseForegroundWindowState(
            focusOutput = dumpsysOutput,
            selfPackageName = "com.agate.gamebooster"
        )

        assertNull(pkg)
        assertTrue(selfFocused)
    }

    @Test
    fun parseForegroundWindowStateMarksSelfFocusedInFocusedApp() {
        val dumpsysOutput = """
            mCurrentFocus=Window{444 u0 com.android.systemui/NotificationShade}
            mFocusedApp=ActivityRecord{555 u0 com.agate.gamebooster/.ui.MainActivity t9}
        """.trimIndent()

        val (pkg, selfFocused) = GameDetectorService.parseForegroundWindowState(
            focusOutput = dumpsysOutput,
            selfPackageName = "com.agate.gamebooster"
        )

        assertNull(pkg)
        assertTrue(selfFocused)
    }

    @Test
    fun parseForegroundWindowStateHandlesBlankAndMalformedOutput() {
        assertEquals(null to false, GameDetectorService.parseForegroundWindowState("", "com.agate.gamebooster"))
        assertEquals(null to false, GameDetectorService.parseForegroundWindowState("   \n  ", "com.agate.gamebooster"))
        assertEquals(
            null to false,
            GameDetectorService.parseForegroundWindowState("mCurrentFocus=null\nmFocusedApp=none", "com.agate.gamebooster")
        )
    }

    @Test
    fun isIgnoredTransitionPackageNameClassifiesSystemAndGamePackages() {
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.agate.gamebooster"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.agate.gamebooster.debug"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.android.systemui"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.android.webview"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.google.android.webview"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.touchtype.swiftkey.keyboard"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.vendor.inputmethod.pinyin"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.example.game.ime"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.example.oauth.login"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.example.sso.auth"))

        assertFalse(GameDetectorService.isIgnoredTransitionPackageName("com.miHoYo.GenshinImpact"))
        assertFalse(GameDetectorService.isIgnoredTransitionPackageName("com.mobile.legends"))
    }
}
