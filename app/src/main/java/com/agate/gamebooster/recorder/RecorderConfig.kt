package com.agate.gamebooster.recorder

/**
 * Audio capture mode for [RootScreenRecorderMain].
 */
enum class RecorderAudioMode(val cliValue: String) {
    INTERNAL("internal"),
    NONE("none");

    companion object {
        fun parse(raw: String): RecorderAudioMode {
            return when (raw.trim().lowercase()) {
                "internal" -> INTERNAL
                "none" -> NONE
                else -> throw IllegalArgumentException(
                    "Invalid --audio mode '$raw'; expected 'internal' or 'none'"
                )
            }
        }
    }
}

/**
 * Validated configuration parsed from CLI arguments for [RootScreenRecorderMain].
 *
 * Expected CLI contract:
 * `--output <mp4Path> [--stop-file <stopFilePath>] [--max-dim <1280>] [--bitrate <7000000>]`
 * `[--fps <60>] [--audio <internal|none>] [--pkg <activePkg>]`
 */
data class RecorderConfig(
    val outputPath: String,
    val stopFilePath: String? = null,
    val maxDim: Int = DEFAULT_MAX_DIM,
    val bitrate: Int = DEFAULT_BITRATE,
    val fps: Int = DEFAULT_FPS,
    val audioMode: RecorderAudioMode = RecorderAudioMode.INTERNAL,
    val activePackage: String? = null
) {
    companion object {
        const val DEFAULT_MAX_DIM = 1280
        const val MIN_MAX_DIM = 480
        const val MAX_MAX_DIM = 2400

        const val DEFAULT_BITRATE = 7_000_000
        const val MIN_BITRATE = 1_500_000
        const val MAX_BITRATE = 25_000_000

        const val DEFAULT_FPS = 60
        const val MIN_FPS = 24
        const val MAX_FPS = 120

        fun clampMaxDim(value: Int): Int = value.coerceIn(MIN_MAX_DIM, MAX_MAX_DIM)

        fun clampBitrate(value: Int): Int = value.coerceIn(MIN_BITRATE, MAX_BITRATE)

        fun clampFps(value: Int): Int = value.coerceIn(MIN_FPS, MAX_FPS)

        /**
         * Parses CLI arguments into a validated [RecorderConfig].
         * Supports both `--key value` and `--key=value` syntax.
         */
        fun parse(args: Array<String>): RecorderConfig {
            var outputPath: String? = null
            var stopFilePath: String? = null
            var maxDim = DEFAULT_MAX_DIM
            var bitrate = DEFAULT_BITRATE
            var fps = DEFAULT_FPS
            var audioMode = RecorderAudioMode.INTERNAL
            var activePackage: String? = null

            var i = 0
            while (i < args.size) {
                val token = args[i]
                if (!token.startsWith("--")) {
                    throw IllegalArgumentException("Unexpected positional argument: '$token'")
                }

                val eqIndex = token.indexOf('=')
                val key: String
                val value: String
                if (eqIndex > 0) {
                    key = token.substring(0, eqIndex)
                    value = token.substring(eqIndex + 1)
                } else {
                    key = token
                    if (i + 1 >= args.size) {
                        throw IllegalArgumentException("Missing value for option '$key'")
                    }
                    value = args[++i]
                }

                when (key) {
                    "--output" -> outputPath = value.trim()
                    "--stop-file" -> stopFilePath = value.trim().takeIf { it.isNotEmpty() }
                    "--max-dim" -> maxDim = clampMaxDim(parseIntArg(key, value))
                    "--bitrate" -> bitrate = clampBitrate(parseIntArg(key, value))
                    "--fps" -> fps = clampFps(parseIntArg(key, value))
                    "--audio" -> audioMode = RecorderAudioMode.parse(value)
                    "--pkg" -> activePackage = value.trim().takeIf { it.isNotEmpty() }
                    else -> throw IllegalArgumentException("Unknown option: '$key'")
                }
                i++
            }

            val resolvedOutput = outputPath?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Missing required option '--output'")

            return RecorderConfig(
                outputPath = resolvedOutput,
                stopFilePath = stopFilePath,
                maxDim = maxDim,
                bitrate = bitrate,
                fps = fps,
                audioMode = audioMode,
                activePackage = activePackage
            )
        }

        private fun parseIntArg(flag: String, raw: String): Int {
            return raw.trim().toIntOrNull()
                ?: throw IllegalArgumentException("Invalid integer for $flag: '$raw'")
        }
    }
}
