package com.sdvsync.fileaccess

import androidx.annotation.Keep
import com.sdvsync.console.ConsoleLogFiles
import com.sdvsync.console.ConsoleLogKind

@Keep
object RootConsoleReadProcess {
    @JvmStatic fun main(args: Array<String>) {
        require(android.os.Process.myUid() == 0 && args.size <= 1)
        try {
            val bytes = when (args.singleOrNull()) {
                null -> ConsoleLogFiles.privileged()
                "upload" -> android.os.ParcelFileDescriptor.AutoCloseInputStream(ConsoleLogFiles.openUpload())
                    .use(ConsoleLogFiles::completeUpload)
                "live", "crash" -> ConsoleLogFiles.privileged(if (args[0] == "crash") ConsoleLogKind.CRASH else ConsoleLogKind.LIVE)
                "upload-live", "upload-crash" -> {
                    val kind = if (args[0] == "upload-crash") ConsoleLogKind.CRASH else ConsoleLogKind.LIVE
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(ConsoleLogFiles.openUpload(kind)).use {
                        ConsoleLogFiles.encodeComplete(ConsoleLogFiles.completeUpload(it,
                            ConsoleLogFiles.source(ConsoleLogFiles.Location.DESKTOP, kind.filename)))
                    }
                }
                else -> error("Invalid log selection")
            }
            System.out.write(bytes); System.out.flush()
        }
        catch (_: Throwable) { kotlin.system.exitProcess(1) }
    }
}
