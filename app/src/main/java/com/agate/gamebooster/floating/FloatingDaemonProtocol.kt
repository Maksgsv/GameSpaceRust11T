package com.agate.gamebooster.floating

import java.util.Locale

/**
 * Pure, framework-independent wire protocol shared by [RootVirtualDisplayBridge] (client)
 * and [RootVirtualDisplayInputDaemon] (persistent root `app_process` server).
 */
object FloatingDaemonProtocol {

    const val RESPONSE_READY = "READY"
    const val RESPONSE_PONG = "PONG"
    const val RESPONSE_BYE = "BYE"
    const val RESPONSE_LAUNCH_OK_PREFIX = "LAUNCH_OK"
    const val RESPONSE_LAUNCH_ERR_PREFIX = "LAUNCH_ERR"

    private val PACKAGE_REGEX = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private val COMPONENT_REGEX = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+$")

    data class PointerSample(
        val id: Int,
        val x: Float,
        val y: Float
    )

    sealed class Command {
        data object Ping : Command()
        data object Quit : Command()

        data class Touch(
            val displayId: Int,
            val action: Int,
            val x: Float,
            val y: Float,
            val downTimeMs: Long,
            val eventTimeMs: Long
        ) : Command()

        data class MultiTouch(
            val displayId: Int,
            val action: Int,
            val downTimeMs: Long,
            val eventTimeMs: Long,
            val pointers: List<PointerSample>
        ) : Command()

        data class Key(
            val displayId: Int,
            val keyCode: Int
        ) : Command()

        data class Launch(
            val displayId: Int,
            val componentName: String
        ) : Command()
    }

    data class LaunchCheckResult(
        val success: Boolean,
        val reason: String
    )

    fun isValidPackageName(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return PACKAGE_REGEX.matches(packageName.trim())
    }

    fun isValidComponentName(componentName: String?): Boolean {
        if (componentName.isNullOrBlank()) return false
        return COMPONENT_REGEX.matches(componentName.trim())
    }

    fun formatPing(): String = "PING"

    fun formatQuit(): String = "QUIT"

    fun formatTouch(
        displayId: Int,
        action: Int,
        x: Float,
        y: Float,
        downTimeMs: Long,
        eventTimeMs: Long
    ): String {
        val safeX = sanitizeCoord(x)
        val safeY = sanitizeCoord(y)
        return String.format(
            Locale.US,
            "TOUCH %d %d %.2f %.2f %d %d",
            displayId,
            action,
            safeX,
            safeY,
            downTimeMs,
            eventTimeMs
        )
    }

    fun formatMultiTouch(
        displayId: Int,
        action: Int,
        downTimeMs: Long,
        eventTimeMs: Long,
        pointers: List<PointerSample>
    ): String {
        require(pointers.isNotEmpty()) { "MTOUCH requires at least one pointer" }
        val sb = StringBuilder(64 + pointers.size * 24)
        sb.append("MTOUCH ")
            .append(displayId).append(' ')
            .append(action).append(' ')
            .append(downTimeMs).append(' ')
            .append(eventTimeMs).append(' ')
            .append(pointers.size)
        for (p in pointers) {
            sb.append(' ').append(p.id)
                .append(' ').append(String.format(Locale.US, "%.2f", sanitizeCoord(p.x)))
                .append(' ').append(String.format(Locale.US, "%.2f", sanitizeCoord(p.y)))
        }
        return sb.toString()
    }

    fun formatKey(displayId: Int, keyCode: Int): String =
        "KEY $displayId $keyCode"

    fun formatLaunch(displayId: Int, componentName: String): String {
        val trimmed = componentName.trim()
        require(isValidComponentName(trimmed)) { "Invalid component name: $componentName" }
        return "LAUNCH $displayId $trimmed"
    }

    fun formatLaunchOk(displayId: Int): String = "$RESPONSE_LAUNCH_OK_PREFIX $displayId"

    fun formatLaunchErr(reason: String): String {
        val clean = reason.replace('\n', ' ').replace('\r', ' ').trim().take(240)
        return "$RESPONSE_LAUNCH_ERR_PREFIX ${if (clean.isEmpty()) "unknown" else clean}"
    }

    fun parseCommand(rawLine: String?): Command? {
        val line = rawLine?.trim() ?: return null
        if (line.isEmpty()) return null
        val parts = line.split(Regex("\\s+"))
        val op = parts[0].uppercase(Locale.US)
        return when (op) {
            "PING" -> Command.Ping
            "QUIT" -> Command.Quit
            "TOUCH" -> parseTouch(parts)
            "MTOUCH" -> parseMultiTouch(parts)
            "KEY" -> parseKey(parts)
            "LAUNCH" -> parseLaunch(parts)
            else -> null
        }
    }

    private fun parseTouch(parts: List<String>): Command.Touch? {
        if (parts.size < 7) return null
        val displayId = parts[1].toIntOrNull() ?: return null
        val action = parts[2].toIntOrNull() ?: return null
        val x = parts[3].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        val y = parts[4].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        val downTime = parts[5].toLongOrNull() ?: return null
        val eventTime = parts[6].toLongOrNull() ?: return null
        return Command.Touch(
            displayId = displayId,
            action = action,
            x = x,
            y = y,
            downTimeMs = downTime,
            eventTimeMs = eventTime
        )
    }

    private fun parseMultiTouch(parts: List<String>): Command.MultiTouch? {
        if (parts.size < 6) return null
        val displayId = parts[1].toIntOrNull() ?: return null
        val action = parts[2].toIntOrNull() ?: return null
        val downTime = parts[3].toLongOrNull() ?: return null
        val eventTime = parts[4].toLongOrNull() ?: return null
        val count = parts[5].toIntOrNull() ?: return null
        if (count <= 0 || count > 10) return null
        val expectedTokens = 6 + count * 3
        if (parts.size < expectedTokens) return null

        val pointers = ArrayList<PointerSample>(count)
        var idx = 6
        repeat(count) {
            val id = parts[idx].toIntOrNull() ?: return null
            val x = parts[idx + 1].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
            val y = parts[idx + 2].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
            pointers.add(PointerSample(id = id, x = x, y = y))
            idx += 3
        }
        return Command.MultiTouch(
            displayId = displayId,
            action = action,
            downTimeMs = downTime,
            eventTimeMs = eventTime,
            pointers = pointers
        )
    }

    private fun parseKey(parts: List<String>): Command.Key? {
        if (parts.size < 3) return null
        val displayId = parts[1].toIntOrNull() ?: return null
        val keyCode = parts[2].toIntOrNull() ?: return null
        return Command.Key(displayId = displayId, keyCode = keyCode)
    }

    private fun parseLaunch(parts: List<String>): Command.Launch? {
        if (parts.size < 3) return null
        val displayId = parts[1].toIntOrNull() ?: return null
        val component = parts[2].trim()
        if (!isValidComponentName(component)) return null
        return Command.Launch(displayId = displayId, componentName = component)
    }

    /**
     * Evaluates combined stdout/stderr and exit code from `am start --display <id> -n <component>`.
     * Distinguishes benign Android `Warning: Activity not started, intent has been delivered...`
     * from genuine launch/security/display rejections.
     */
    fun evaluateAmStartResult(exitCode: Int, output: String): LaunchCheckResult {
        val trimmed = output.trim()
        val lower = trimmed.lowercase(Locale.US)

        if (exitCode != 0) {
            return LaunchCheckResult(
                success = false,
                reason = if (trimmed.isNotEmpty()) trimmed.take(200) else "am start exited with code $exitCode"
            )
        }

        val errorPatterns = listOf(
            "error:",
            "error type",
            "securityexception",
            "permission denial",
            "cannot start",
            "unable to resolve",
            "does not exist",
            "unknown option",
            "illegalargumentexception",
            "illegalstateexception",
            "failed to",
            "exception occurred"
        )

        val matchedError = errorPatterns.firstOrNull { lower.contains(it) }
        if (matchedError != null) {
            return LaunchCheckResult(
                success = false,
                reason = trimmed.take(200)
            )
        }

        return LaunchCheckResult(
            success = true,
            reason = if (trimmed.isNotEmpty()) trimmed.take(160) else "ok"
        )
    }

    fun parseLaunchResponse(line: String?): LaunchCheckResult? {
        val trimmed = line?.trim() ?: return null
        return when {
            trimmed.startsWith(RESPONSE_LAUNCH_OK_PREFIX) ->
                LaunchCheckResult(success = true, reason = trimmed)
            trimmed.startsWith(RESPONSE_LAUNCH_ERR_PREFIX) ->
                LaunchCheckResult(
                    success = false,
                    reason = trimmed.removePrefix(RESPONSE_LAUNCH_ERR_PREFIX).trim().ifEmpty { "launch failed" }
                )
            else -> null
        }
    }

    private fun sanitizeCoord(value: Float): Float =
        if (value.isFinite()) value.coerceAtLeast(0f) else 0f
}
