package com.sdvsync.console

import android.net.Uri
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConsoleCommandProviderDeviceTest {
    @Test fun evenCompanionUidCannotImpersonateCinderbox() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val denied = runCatching {
            context.contentResolver.call(Uri.parse("content://${context.packageName}.consolecommands"),
                "poll_v1", null, Bundle().apply { putString("request", "{}") })
        }.exceptionOrNull()
        assertTrue("Untrusted UID must not poll the provider: $denied", denied is SecurityException)
    }
}
