package com.sdvsync.fileaccess

import androidx.annotation.Keep
import java.io.DataInputStream
import java.io.DataOutputStream

@Keep
object RootModFolderProcess {
    @JvmStatic fun main(args: Array<String>) {
        require(args.isEmpty() && android.os.Process.myUid() == 0)
        val input = DataInputStream(System.`in`)
        val output = DataOutputStream(System.out)
        try {
            val length = input.readInt()
            require(length in 1..PrivilegedModFolderWorker.MAX_REQUEST)
            val request = ByteArray(length)
            input.readFully(request)
            val response = PrivilegedModFolderWorker.execute(request)
            output.writeInt(response.size)
            output.write(response)
            output.flush()
        } catch (_: Throwable) {
            // Never print private paths, manifest bytes, or exception details.
            runCatching { output.writeInt(0); output.flush() }
            kotlin.system.exitProcess(1)
        }
    }
}
