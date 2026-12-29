package com.sdvsync.fileaccess

import androidx.annotation.Keep
import com.sdvsync.console.ConsoleLogFiles

@Keep
object RootConsoleReadProcess {
    @JvmStatic fun main(args: Array<String>) {
        require((args.isEmpty() || args.contentEquals(arrayOf("upload"))) && android.os.Process.myUid() == 0)
        try {
            val bytes = if (args.isEmpty()) ConsoleLogFiles.privileged()
                else android.os.ParcelFileDescriptor.AutoCloseInputStream(ConsoleLogFiles.openUpload())
                    .use(ConsoleLogFiles::completeUpload)
            System.out.write(bytes); System.out.flush()
        }
        catch (_: Throwable) { kotlin.system.exitProcess(1) }
    }
}
