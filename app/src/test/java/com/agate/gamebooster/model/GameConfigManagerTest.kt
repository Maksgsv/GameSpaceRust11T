package com.agate.gamebooster.model

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class GameConfigManagerTest {

    private class FakeSharedPreferences(
        private val data: MutableMap<String, Any?> = mutableMapOf()
    ) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = HashMap(data)
        override fun getString(key: String?, defValue: String?): String? {
            if (!data.containsKey(key)) return defValue
            return data[key] as String?
        }

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            if (!data.containsKey(key)) return defValues
            return data[key] as MutableSet<String>?
        }

        override fun getInt(key: String?, defValue: Int): Int {
            if (!data.containsKey(key)) return defValue
            return data[key] as Int
        }

        override fun getLong(key: String?, defValue: Long): Long {
            if (!data.containsKey(key)) return defValue
            return data[key] as Long
        }

        override fun getFloat(key: String?, defValue: Float): Float {
            if (!data.containsKey(key)) return defValue
            return data[key] as Float
        }

        override fun getBoolean(key: String?, defValue: Boolean): Boolean {
            if (!data.containsKey(key)) return defValue
            return data[key] as Boolean
        }

        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    @Test
    fun normalizesPerfLevelRefreshRateAndSidebarEdgeSafely() {
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale("tr", "TR"))
            assertEquals("extreme", GameConfigManager.normalizePerfLevel("EXTREME"))
            assertEquals("balanced", GameConfigManager.normalizePerfLevel("Balanced"))
            assertEquals("powersave", GameConfigManager.normalizePerfLevel("battery_saver"))
            assertEquals("powersave", GameConfigManager.normalizePerfLevel("PowerSave"))
            assertEquals("balanced", GameConfigManager.normalizePerfLevel("unknown", fallback = "balanced"))
            assertEquals("extreme", GameConfigManager.normalizePerfLevel(null))

            assertEquals(60, GameConfigManager.normalizeRefreshRate(60))
            assertEquals(90, GameConfigManager.normalizeRefreshRate(90))
            assertEquals(120, GameConfigManager.normalizeRefreshRate(120))
            assertEquals(120, GameConfigManager.normalizeRefreshRate(144))
            assertEquals(120, GameConfigManager.normalizeRefreshRate(0))

            assertEquals("right", GameConfigManager.normalizeSidebarEdge("RIGHT"))
            assertEquals("left", GameConfigManager.normalizeSidebarEdge("left"))
            assertEquals("left", GameConfigManager.normalizeSidebarEdge("top"))
            assertEquals("left", GameConfigManager.normalizeSidebarEdge(null))
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun activeSessionValidationRejectsRebootExpiryAndNegativeClockSkew() {
        val boot = "a1b2c3d4-e5f6-4789-8012-3456789abcde"
        val maxAge = 12L * 60L * 60L * 1000L

        assertTrue(
            GameConfigManager.isActiveSessionValid(
                savedBootId = boot,
                currentBootId = boot,
                savedElapsedMs = 100_000L,
                currentElapsedMs = 160_000L,
                savedWallMs = 1_700_000_000_000L,
                currentWallMs = 1_700_000_060_000L,
                maxAgeMs = maxAge
            )
        )

        // Different boot_id (device rebooted within 12h)
        assertFalse(
            GameConfigManager.isActiveSessionValid(
                savedBootId = "old-boot-id",
                currentBootId = boot,
                savedElapsedMs = 100_000L,
                currentElapsedMs = 160_000L,
                savedWallMs = 1_700_000_000_000L,
                currentWallMs = 1_700_000_060_000L,
                maxAgeMs = maxAge
            )
        )

        // Missing or unknown boot_id
        assertFalse(
            GameConfigManager.isActiveSessionValid(
                savedBootId = null,
                currentBootId = boot,
                savedElapsedMs = 100_000L,
                currentElapsedMs = 160_000L,
                savedWallMs = 1_700_000_000_000L,
                currentWallMs = 1_700_000_060_000L,
                maxAgeMs = maxAge
            )
        )
        assertFalse(
            GameConfigManager.isActiveSessionValid(
                savedBootId = "unknown-boot",
                currentBootId = "unknown-boot",
                savedElapsedMs = 100_000L,
                currentElapsedMs = 160_000L,
                savedWallMs = 1_700_000_000_000L,
                currentWallMs = 1_700_000_060_000L,
                maxAgeMs = maxAge
            )
        )

        // Negative wall-clock skew rejected
        assertFalse(
            GameConfigManager.isActiveSessionValid(
                savedBootId = boot,
                currentBootId = boot,
                savedElapsedMs = 100_000L,
                currentElapsedMs = 160_000L,
                savedWallMs = 1_700_000_100_000L,
                currentWallMs = 1_700_000_050_000L,
                maxAgeMs = maxAge
            )
        )

        // Backward elapsedRealtime rejected
        assertFalse(
            GameConfigManager.isActiveSessionValid(
                savedBootId = boot,
                currentBootId = boot,
                savedElapsedMs = 200_000L,
                currentElapsedMs = 150_000L,
                savedWallMs = 1_700_000_000_000L,
                currentWallMs = 1_700_000_060_000L,
                maxAgeMs = maxAge
            )
        )

        // Expired elapsedRealtime rejected
        assertFalse(
            GameConfigManager.isActiveSessionValid(
                savedBootId = boot,
                currentBootId = boot,
                savedElapsedMs = 10_000L,
                currentElapsedMs = 10_000L + maxAge + 1L,
                savedWallMs = 1_700_000_000_000L,
                currentWallMs = 1_700_000_060_000L,
                maxAgeMs = maxAge
            )
        )
    }

    @Test
    fun readTouchProfilePersistsGameModeAndSurvivesCorruptPreferenceTypes() {
        val validPrefs = FakeSharedPreferences(
            mutableMapOf(
                "custom_touch_com.game_is_custom" to true,
                "custom_touch_com.game_game_mode" to 0,
                "custom_touch_com.game_tap" to 5,
                "custom_touch_com.game_edge" to 9
            )
        )
        val profile = GameConfigManager.readTouchProfileFromPrefs(validPrefs, "com.game")
        assertTrue(profile.isCustom)
        assertEquals(0, profile.gameMode)
        assertEquals(5, profile.tapSensitivity)
        assertEquals(3, profile.edgeFilter)

        val corruptPrefs = FakeSharedPreferences(
            mutableMapOf(
                "custom_touch_com.bad_is_custom" to "not-a-bool",
                "custom_touch_com.bad_game_mode" to "not-an-int",
                "custom_touch_com.bad_tap" to 3.14f,
                "custom_touch_com.bad_edge" to true
            )
        )
        val recovered = GameConfigManager.readTouchProfileFromPrefs(corruptPrefs, "com.bad")
        assertFalse(recovered.isCustom)
        assertEquals(1, recovered.gameMode)
        assertEquals(TouchProfile.DEFAULT_TOUCH_LEVEL, recovered.tapSensitivity)
        assertEquals(TouchProfile.DEFAULT_EDGE_FILTER, recovered.edgeFilter)
    }
}
