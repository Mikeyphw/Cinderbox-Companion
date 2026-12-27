package com.sdvsync.mods

import android.app.ActivityManager
import android.content.Context
import com.sdvsync.fileaccess.FileAccessDetector
import com.sdvsync.fileaccess.ShizukuFileAccess
import java.util.concurrent.TimeUnit

/** Positive-only diagnostic without privilege. Root is used only if explicitly enabled in Settings. */
internal object OrganizationGameProbe {
    private val packages = setOf("com.game.cinderbox", "com.chucklefish.stardewvalley")
    private fun matches(process: String?): Boolean = packages.any { pkg ->
        process == pkg || process?.startsWith("$pkg:") == true
    }

    suspend fun observe(context: Context): GameSessionObservation {
        val running = runCatching {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            manager.runningAppProcesses.orEmpty().any { process ->
                matches(process.processName) || process.pkgList.orEmpty().any(::matches)
            }
        }.getOrDefault(false)
        if (running) return GameSessionObservation.RUNNING
        // Existing authorized Shizuku diagnostic knows the official game. A positive is useful,
        // but absence is not evidence that Cinderbox is stopped.
        if (ShizukuFileAccess.queryGameStatus() == 40) return GameSessionObservation.RUNNING
        if (!FileAccessDetector(context).isRootExplicitlyEnabled()) return GameSessionObservation.UNKNOWN
        return GameSessionSafety.fromRootProbeExit(runRootProbe())
    }

    private val CHECK_BOTH = """
        uid=${'$'}(id -u 2>/dev/null) || exit 71
        [ "${'$'}uid" = 0 ] || exit 72
        for pkg in com.game.cinderbox com.chucklefish.stardewvalley; do
            pidof "${'$'}pkg" >/dev/null 2>&1
            code=${'$'}?
            [ "${'$'}code" = 0 ] && exit 40
            [ "${'$'}code" = 1 ] || exit 73
        done
        names=${'$'}(ps -A -o NAME 2>/dev/null) || exit 74
        printf '%s\n' "${'$'}names" | grep -E '^com[.](game[.]cinderbox|chucklefish[.]stardewvalley)(:|${'$'})' >/dev/null 2>&1
        code=${'$'}?
        [ "${'$'}code" = 0 ] && exit 40
        [ "${'$'}code" = 1 ] && exit 41
        exit 75
    """.trimIndent()

    private fun runRootProbe(): Int? {
        val process = runCatching { ProcessBuilder("su", "-c", CHECK_BOTH)
            .redirectErrorStream(true).start() }.getOrNull() ?: return null
        return try {
            if (process.waitFor(4, TimeUnit.SECONDS)) process.exitValue()
            else { process.destroyForcibly(); null }
        } catch (_: Exception) { null }
        finally { process.destroy() }
    }
}
