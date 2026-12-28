package com.sdvsync.fileaccess

import com.sdvsync.local.LocalFolderPreview
import com.sdvsync.local.LocalFolderReadPolicy
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Calls only fixed, bounded read commands, after FileAccessDetector's explicit root opt-in. */
internal class RootLocalReader(private val destination: LocalFolderReadPolicy.Destination) : LocalFolderPreview.Reader {
    private val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)

    /** Check every user-controlled component in the privileged process, not just the app sandbox. */
    private fun guard(file: File): String {
        val components = generateSequence(file) { it.parentFile }
            .takeWhile { it.path != "/storage/emulated/0" }.toList().asReversed()
        require(components.first().path == com.sdvsync.cinderbox.CinderboxPaths.ROOT_DIR)
        return components.joinToString("\n") { "[ ! -L ${RootShell.quote(it.path)} ] || exit 71" }
    }

    override fun children(relative: String): List<LocalFolderPreview.Child>? {
        val path = PrivilegedLocalRead.target(destination.name, relative)
        val script = """
            ${guard(path)}
            dir=${RootShell.quote(path.path)}
            [ -d "${'$'}dir" ] && [ -r "${'$'}dir" ] && [ -x "${'$'}dir" ] || exit 72
            count=0
            for entry in "${'$'}dir"/* "${'$'}dir"/.[!.]* "${'$'}dir"/..?*; do
                [ -e "${'$'}entry" ] || [ -L "${'$'}entry" ] || continue
                count=${'$'}((count + 1))
                [ "${'$'}count" -le ${LocalFolderPreview.MAX_CHILDREN} ] || exit 73
                if [ -L "${'$'}entry" ]; then kind=X
                elif [ -d "${'$'}entry" ]; then kind=D
                elif [ -f "${'$'}entry" ]; then kind=F
                else kind=X; fi
                printf '%s|%s\000' "${'$'}kind" "${'$'}{entry##*/}" || exit 74
            done
        """.trimIndent()
        val data = run(script, PrivilegedLocalRead.MAX_LIST_BYTES) ?: return null
        val value = data.toString(Charsets.UTF_8)
        if ('\uFFFD' in value || (value.isNotEmpty() && !value.endsWith('\u0000'))) return null
        return PrivilegedLocalRead.decode(value.split('\u0000').filter { it.isNotEmpty() })
    }

    override fun open(relative: String): InputStream? {
        val path = PrivilegedLocalRead.target(destination.name, relative, manifest = true)
        val arg = RootShell.quote(path.path)
        val script = """
            ${guard(path)}
            [ -f $arg ] && [ -r $arg ] || exit 72
            head -c ${PrivilegedLocalRead.MAX_MANIFEST_BYTES + 1} $arg
        """.trimIndent()
        return run(script, PrivilegedLocalRead.MAX_MANIFEST_BYTES)?.let(::ByteArrayInputStream)
    }

    private fun run(script: String, maxBytes: Int): ByteArray? {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0) return null
        val process = try {
            ProcessBuilder("su", "-c", script).redirectErrorStream(false).start()
        } catch (_: Exception) { return null }
        // Drain stdout independently so a full pipe cannot deadlock waitFor. Never
        // retain privileged stderr or allow an unbounded output/process wait.
        val task = FutureTask<ByteArray?> {
            process.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n == 0 || out.size() + n > maxBytes) return@FutureTask null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }
        return try {
            process.outputStream.close()
            // The shell uses no error output as data, and this bounded reader
            // stops the process if stdout exceeds its agreed cap.
            Thread(task, "cinderbox-read").apply { isDaemon = true; start() }
            Thread({
                runCatching { process.errorStream.use { input ->
                    val buffer = ByteArray(1024)
                    var remainingErrors = 8192
                    while (remainingErrors > 0) {
                        val n = input.read(buffer, 0, minOf(buffer.size, remainingErrors))
                        if (n <= 0) break
                        remainingErrors -= n
                    }
                } }
            }, "cinderbox-read-errors").apply { isDaemon = true; start() }
            val timeout = minOf(remaining, TimeUnit.SECONDS.toNanos(4))
            val result = task.get(timeout, TimeUnit.NANOSECONDS)
            if (result != null && process.waitFor(1, TimeUnit.SECONDS) && process.exitValue() == 0) result else null
        } catch (_: Exception) { null }
        finally { process.destroyForcibly(); task.cancel(true) }
    }
}
