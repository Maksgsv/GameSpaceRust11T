package com.agate.gamebooster.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class RecorderConfigTest {

    @Test
    fun parse_fullRustContractArgs_parsesAllFields() {
        val args = arrayOf(
            "--output", "/sdcard/Movies/GameSpace/rec_123.mp4",
            "--stop-file", "/sdcard/Movies/GameSpace/.gamespace_rec_123.stop",
            "--max-dim", "1280",
            "--bitrate", "7000000",
            "--fps", "60",
            "--audio", "internal",
            "--pkg", "com.miHoYo.GenshinImpact"
        )

        val config = RecorderConfig.parse(args)

        assertEquals("/sdcard/Movies/GameSpace/rec_123.mp4", config.outputPath)
        assertEquals("/sdcard/Movies/GameSpace/.gamespace_rec_123.stop", config.stopFilePath)
        assertEquals(1280, config.maxDim)
        assertEquals(7_000_000, config.bitrate)
        assertEquals(60, config.fps)
        assertEquals(RecorderAudioMode.INTERNAL, config.audioMode)
        assertEquals("com.miHoYo.GenshinImpact", config.activePackage)
    }

    @Test
    fun parse_minimalArgs_usesSafeDefaults() {
        val config = RecorderConfig.parse(arrayOf("--output", "/tmp/out.mp4"))

        assertEquals("/tmp/out.mp4", config.outputPath)
        assertNull(config.stopFilePath)
        assertEquals(RecorderConfig.DEFAULT_MAX_DIM, config.maxDim)
        assertEquals(RecorderConfig.DEFAULT_BITRATE, config.bitrate)
        assertEquals(RecorderConfig.DEFAULT_FPS, config.fps)
        assertEquals(RecorderAudioMode.INTERNAL, config.audioMode)
        assertNull(config.activePackage)
    }

    @Test
    fun parse_equalsSyntaxAndCaseInsensitiveAudio_succeeds() {
        val config = RecorderConfig.parse(
            arrayOf(
                "--output=/sdcard/Movies/clip.mp4",
                "--stop-file=/sdcard/Movies/.stop",
                "--max-dim=1600",
                "--bitrate=10000000",
                "--fps=90",
                "--audio=NONE",
                "--pkg=   "
            )
        )

        assertEquals("/sdcard/Movies/clip.mp4", config.outputPath)
        assertEquals("/sdcard/Movies/.stop", config.stopFilePath)
        assertEquals(1600, config.maxDim)
        assertEquals(10_000_000, config.bitrate)
        assertEquals(90, config.fps)
        assertEquals(RecorderAudioMode.NONE, config.audioMode)
        assertNull(config.activePackage)
    }

    @Test
    fun parse_outOfRangeNumericArgs_clampsToSafeBounds() {
        val low = RecorderConfig.parse(
            arrayOf(
                "--output", "/tmp/low.mp4",
                "--max-dim", "100",
                "--bitrate", "10000",
                "--fps", "5"
            )
        )
        assertEquals(RecorderConfig.MIN_MAX_DIM, low.maxDim)
        assertEquals(RecorderConfig.MIN_BITRATE, low.bitrate)
        assertEquals(RecorderConfig.MIN_FPS, low.fps)

        val high = RecorderConfig.parse(
            arrayOf(
                "--output", "/tmp/high.mp4",
                "--max-dim", "9999",
                "--bitrate", "999000000",
                "--fps", "240"
            )
        )
        assertEquals(RecorderConfig.MAX_MAX_DIM, high.maxDim)
        assertEquals(RecorderConfig.MAX_BITRATE, high.bitrate)
        assertEquals(RecorderConfig.MAX_FPS, high.fps)
    }

    @Test
    fun parse_blankStopFileAndPkg_treatedAsNull() {
        val config = RecorderConfig.parse(
            arrayOf(
                "--output", "/tmp/test.mp4",
                "--stop-file", "",
                "--pkg", ""
            )
        )
        assertNull(config.stopFilePath)
        assertNull(config.activePackage)
    }

    @Test
    fun parse_missingOutput_throwsIllegalArgumentException() {
        assertThrows(IllegalArgumentException::class.java) {
            RecorderConfig.parse(arrayOf("--fps", "60", "--audio", "internal"))
        }
    }

    @Test
    fun parse_invalidAudioMode_throwsIllegalArgumentException() {
        assertThrows(IllegalArgumentException::class.java) {
            RecorderConfig.parse(arrayOf("--output", "/tmp/a.mp4", "--audio", "mic"))
        }
    }

    @Test
    fun parse_invalidIntegerOrMissingValueOrUnknownFlag_throws() {
        assertThrows(IllegalArgumentException::class.java) {
            RecorderConfig.parse(arrayOf("--output", "/tmp/a.mp4", "--fps", "sixty"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RecorderConfig.parse(arrayOf("--output"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RecorderConfig.parse(arrayOf("--output", "/tmp/a.mp4", "--bogus", "1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RecorderConfig.parse(arrayOf("positional", "--output", "/tmp/a.mp4"))
        }
    }
}
