package org.openwhisperflow.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ScaffoldScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun renderPlaceholderMainScreen() {
        composeRule.setContent {
            MaterialTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFFFAFAFA)),
                ) {
                    PlaceholderScreen()
                }
            }
        }
        composeRule.onRoot().captureRoboImage(
            filePath = "build/outputs/roborazzi/scaffold_main.png",
        )
    }

    @Test
    fun renderTransparentOverlaySample() {
        composeRule.setContent {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Transparent)
                    .border(
                        width = 6.dp,
                        color = Color(0xCC2563EB),
                        shape = RoundedCornerShape(36.dp),
                    )
                    .padding(bottom = 64.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Text(
                    text = "Transparent overlay check",
                    color = Color.White,
                    modifier = Modifier
                        .background(Color(0xB3000000), RoundedCornerShape(16.dp))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
        composeRule.onRoot().captureRoboImage(
            filePath = "build/outputs/roborazzi/scaffold_overlay_transparent.png",
            roborazziOptions = RoborazziOptions(),
        )
    }
}
