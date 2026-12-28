package com.sdvsync.fileaccess

import com.sdvsync.BuildConfig
import java.io.*

/** Separate fixed-root protocol. No arbitrary source path, destination or shell command. */
internal object PrivilegedGameDeploymentWorker {
    fun execute(rawInput: InputStream, rawOutput: OutputStream) {
        require(!BuildConfig.CBNX_LAB && android.os.Process.myUid() in setOf(0, 2000))
        val input = DataInputStream(rawInput.buffered())
        val output = DataOutputStream(rawOutput.buffered())
        require(input.readInt() == GameDeploymentPhysical.MAGIC)
        val target = PrivilegedLocalRead.target("GAME_FILES", "")
        val engine = GameDeploymentPhysical(target)
        val op = input.readUTF()
        output.writeInt(GameDeploymentPhysical.MAGIC)
        when (op) {
            "probe" -> {
                ArchiveWire.requireEnd(input)
                output.writeUTF(engine.identity())
                output.writeBoolean(!GameDeploymentPhysical.exists(target))
            }
            "status" -> {
                val key = input.readUTF(); val token = input.readUTF(); val hash = ArchiveWire.hash(input.readUTF())
                ArchiveWire.requireEnd(input)
                output.writeInt(engine.status(key, token, hash))
            }
            "verify" -> {
                val key = input.readUTF(); val token = input.readUTF(); val hash = ArchiveWire.hash(input.readUTF())
                ArchiveWire.requireEnd(input)
                output.writeBoolean(engine.published(key, token, hash))
            }
            "publish", "resume-stage", "retry-stage" -> {
                val key = input.readUTF(); val token = input.readUTF(); val hash = ArchiveWire.hash(input.readUTF())
                if (op == "resume-stage") ArchiveWire.requireEnd(input)
                PrivilegedModFolderWorker.withMutationLock(target) {
                    engine.publish(key, token, hash, if (op == "resume-stage") null else input,
                        retryPartial = op == "retry-stage", beforeRename = PrivilegedModFolderWorker::requireGameNotRunning)
                }
                output.writeBoolean(true)
            }
            else -> error("Unknown GameFiles deployment request")
        }
        output.flush()
    }
}
