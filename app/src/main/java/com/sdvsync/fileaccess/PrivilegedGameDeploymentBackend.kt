package com.sdvsync.fileaccess

import android.content.Context
import android.os.ParcelFileDescriptor
import java.io.*
import java.nio.file.Files
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking

/** Provider-bound descriptor transport; only the fixed GameFiles protocol is exposed. */
internal class PrivilegedGameDeploymentBackend(private val context: Context, val id: String) {
    data class Probe(val parentKey: String, val absent: Boolean)

    companion object {
        fun candidates(context: Context): List<String> {
            val ids = PrivilegedFolderBackend.candidates(context)
            val preferred = FileAccessDetector(context).getPreferredStrategy()?.uppercase(java.util.Locale.ROOT)
            return ids.sortedBy { if (it == preferred) 0 else 1 }
        }
    }

    private fun <T> request(op: String, write: (DataOutputStream) -> Unit = {},
                            read: (DataInputStream) -> T): T {
        check(id in candidates(context)) { "Reviewed GameFiles provider is no longer available" }
        val session = Files.createTempDirectory(context.cacheDir.toPath(), "game-deploy-ipc-").toFile()
        val request = File(session, "request")
        val response = File(session, "response")
        val timeout = if (op == "probe") 20L else 900L
        try {
            DataOutputStream(request.outputStream().buffered()).use {
                it.writeInt(GameDeploymentPhysical.MAGIC); it.writeUTF(op); write(it)
            }
            require(request.length() in 1..(GameDeploymentPhysical.MAX_BYTES + 536870912L))
            if (id == "SHIZUKU") {
                val service = runBlocking { ShizukuFileAccess.localReadService() }
                    ?: error("Shizuku GameFiles service unavailable")
                val task = FutureTask<Unit> {
                    ParcelFileDescriptor.open(request, ParcelFileDescriptor.MODE_READ_ONLY).use { incoming ->
                        ParcelFileDescriptor.open(response, ParcelFileDescriptor.MODE_CREATE or
                            ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY).use { outgoing ->
                            service.transactGameDeployment(incoming, outgoing)
                        }
                    }
                }
                Thread(task, "cinderbox-shizuku-game-deploy").apply { isDaemon = true; start() }
                try { task.get(timeout, TimeUnit.SECONDS) } finally { task.cancel(true) }
            } else {
                require(id == "ROOT")
                val apk = context.applicationInfo.sourceDir
                require(apk.startsWith("/data/app/") && File(apk).isFile)
                val command = "CLASSPATH=" + RootShell.quote(apk) +
                    " exec /system/bin/app_process /system/bin com.sdvsync.fileaccess.RootGameDeploymentProcess"
                val process = ProcessBuilder("su", "-c", command).redirectInput(request)
                    .redirectOutput(response).redirectError(File("/dev/null")).start()
                try { check(process.waitFor(timeout, TimeUnit.SECONDS) && process.exitValue() == 0) }
                finally { process.destroyForcibly() }
            }
            require(response.length() in 5..8192)
            return DataInputStream(response.inputStream().buffered()).use {
                require(it.readInt() == GameDeploymentPhysical.MAGIC)
                val result = read(it); ArchiveWire.requireEnd(it); result
            }
        } finally { session.deleteRecursively() }
    }

    fun probe(): Probe = request("probe") { Probe(it.readUTF(), it.readBoolean()) }
    private fun plan(out: DataOutputStream, key: String, token: String, digest: String) {
        require(key.length in 1..4096 && ArchiveWire.validId(token))
        out.writeUTF(key); out.writeUTF(token); out.writeUTF(ArchiveWire.hash(digest))
    }

    fun publish(key: String, token: String, digest: String, privateStage: File) {
        val status = request("status", { plan(it, key, token, digest) }) { it.readInt() }
        when (status) {
            2 -> return // lost reply from previous publication
            1 -> check(request("resume-stage", { plan(it, key, token, digest) }) { it.readBoolean() })
            0, 3 -> check(request(if (status == 3) "retry-stage" else "publish", {
                plan(it, key, token, digest)
                ArchiveWire.writeTree(it, privateStage, ArchiveWire.Budget(GameDeploymentPhysical.MAX_BYTES))
            }) { it.readBoolean() })
            else -> error("Unknown game deployment state")
        }
        verifyPublished(key, token, digest)
    }

    fun verifyPublished(key: String, token: String, digest: String) {
        check(request("verify", { plan(it, key, token, digest) }) { it.readBoolean() }) {
            "Published GameFiles no longer matches the reviewed tree"
        }
    }
}
