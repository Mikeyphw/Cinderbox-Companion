package com.sdvsync.qualification

import android.os.Build
import androidx.compose.material3.Button
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sdvsync.ui.theme.CinderboxDarkTokens
import com.sdvsync.ui.theme.CinderboxColors
import com.sdvsync.ui.theme.SdvSyncTheme
import com.sdvsync.ui.theme.contrastRatio
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic visual contract only. Never touches persisted prefs, user saves, Steam or root. */
@RunWith(AndroidJUnit4::class)
class EarthyUiDeviceTest {
    @get:Rule val rule = createComposeRule()

    @Test fun fallbackRootAndFilledButtonUseReadableContentColors() {
        var rootContrast = 0f
        var buttonContrast = 0f
        rule.setContent {
            SdvSyncTheme(dynamicColor = false) {
                val scheme = MaterialTheme.colorScheme
                val rootColor = LocalContentColor.current
                SideEffect { rootContrast = contrastRatio(rootColor, scheme.background) }
                Column {
                    Text("Dark background")
                    Button(onClick = {}) {
                        val buttonColor = LocalContentColor.current
                        SideEffect { buttonContrast = contrastRatio(buttonColor, scheme.primary) }
                        Text("Filled action")
                    }
                }
            }
        }
        rule.onNodeWithText("Dark background").assertIsDisplayed()
        rule.onNodeWithText("Filled action").assertIsDisplayed()
        rule.runOnIdle {
            assertTrue(rootContrast >= 4.5f)
            assertTrue(buttonContrast >= 4.5f)
        }
    }

    @Test fun customSurfacesFollowPlatformMaterialYouOrFallback() {
        var actual = Color.Unspecified
        var expected = Color.Unspecified
        var surfaceMatches = false
        rule.setContent {
            val context = LocalContext.current
            val platform = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) dynamicDarkColorScheme(context)
                else CinderboxDarkTokens.colorScheme
            SdvSyncTheme {
                val scheme = MaterialTheme.colorScheme
                val palette = CinderboxColors
                SideEffect {
                    expected = platform.primary
                    actual = scheme.primary
                    surfaceMatches = palette.Background == scheme.background && palette.Mint == scheme.primaryContainer
                }
                Text("Material You")
            }
        }
        rule.onNodeWithText("Material You").assertIsDisplayed()
        rule.runOnIdle { assertEquals(expected, actual); assertTrue(surfaceMatches) }
    }
}
