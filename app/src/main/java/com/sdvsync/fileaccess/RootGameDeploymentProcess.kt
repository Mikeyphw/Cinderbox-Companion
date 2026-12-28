package com.sdvsync.fileaccess

import androidx.annotation.Keep

@Keep
object RootGameDeploymentProcess {
    @JvmStatic fun main(args: Array<String>) {
        require(args.isEmpty() && android.os.Process.myUid() == 0)
        try { PrivilegedGameDeploymentWorker.execute(System.`in`, System.out) }
        catch (_: Throwable) { kotlin.system.exitProcess(1) }
    }
}
