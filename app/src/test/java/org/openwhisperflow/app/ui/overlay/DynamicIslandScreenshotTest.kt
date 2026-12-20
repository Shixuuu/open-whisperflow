package org.openwhisperflow.app.ui.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openwhisperflow.app.core.AudioMeter
import org.openwhisperflow.app.core.DeliveryMode
import org.openwhisperflow.app.core.DictationState
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.EngineState
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.OverlayUiState
import org.openwhisperflow.app.core.SilenceCountdown
import org.openwhisperflow.app.core.StreamingTranscript
import org.openwhisperflow.app.core.TranscriptToken
import org.openwhisperflow.app.core.TriggerSource
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class DynamicIslandScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val prewarmed = EngineState.Prewarmed(
        modelId = ModelId("Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4"),
        kind = EngineKind.OFFLINE_COHERE,
    )

    private fun sampleTranscript(
        committed: List<String>,
        live: List<String>,
        baseTimeMs: Long = 1_000L,
    ): StreamingTranscript {
        val tokens = mutableListOf<TranscriptToken>()
        var idx = 0
        committed.forEach { word ->
            tokens.add(
                TranscriptToken(
                    index = idx,
                    text = word,
                    isStable = true,
                    enteredAtMs = baseTimeMs + idx * 80L,
                    id = idx.toLong(),
                ),
            )
            idx++
        }
        live.forEachIndexed { liveIdx, word ->
            val entered = if (liveIdx == live.lastIndex) 2_920L else baseTimeMs + idx * 80L
            tokens.add(
                TranscriptToken(
                    index = idx,
                    text = word,
                    isStable = false,
                    enteredAtMs = entered,
                    id = idx.toLong(),
                ),
            )
            idx++
        }
        return StreamingTranscript(
            tokens = tokens,
            rawText = tokens.joinToString(" ") { it.text },
            nextTokenId = idx.toLong(),
        )
    }

    @Test
    fun island_listening_idle() {
        val state = OverlayUiState(
            session = DictationState.Listening(
                trigger = TriggerSource.VOICE_ASSISTANT,
                startedAtMs = 1_000L,
                transcript = StreamingTranscript(),
                silence = SilenceCountdown(elapsedSilenceMs = 200L, armed = false),
                isSpeechActive = false,
            ),
            engine = prewarmed,
            activeModelName = "Cohere Transcribe 2.0 Nano",
        )
        captureIsland(
            name = "island_listening_idle",
            state = state,
            audioMeter = AudioMeter(rmsNormalized = 0.08f, isSpeechActive = false),
            animationTimeMs = 1_450L,
            darkBackground = false,
        )
    }

    @Test
    fun island_speaking_streaming() {
        val transcript = sampleTranscript(
            committed = listOf("I'm", "heading", "to", "the", "coffee", "shop", "in", "about"),
            live = listOf("ten", "minutes"),
        )
        val state = OverlayUiState(
            session = DictationState.Listening(
                trigger = TriggerSource.VOICE_ASSISTANT,
                startedAtMs = 1_000L,
                transcript = transcript,
                silence = SilenceCountdown(elapsedSilenceMs = 0L, armed = false),
                isSpeechActive = true,
            ),
            engine = prewarmed,
            activeModelName = "Cohere Transcribe 2.0 Nano",
        )
        captureIsland(
            name = "island_speaking_streaming",
            state = state,
            audioMeter = AudioMeter(rmsNormalized = 0.88f, peakNormalized = 0.96f, isSpeechActive = true),
            animationTimeMs = 3_020L,
            darkBackground = false,
        )
    }

    @Test
    fun island_silence_countdown() {
        val transcript = sampleTranscript(
            committed = listOf("I'm", "heading", "to", "the", "coffee", "shop", "in", "about", "ten", "minutes."),
            live = emptyList(),
        )
        val state = OverlayUiState(
            session = DictationState.Listening(
                trigger = TriggerSource.VOICE_ASSISTANT,
                startedAtMs = 1_000L,
                transcript = transcript,
                silence = SilenceCountdown(
                    elapsedSilenceMs = 2_350L,
                    timeoutMs = 5_000L,
                    armed = true,
                ),
                isSpeechActive = false,
            ),
            engine = prewarmed,
            activeModelName = "Cohere Transcribe 2.0 Nano",
        )
        captureIsland(
            name = "island_silence_countdown",
            state = state,
            audioMeter = AudioMeter(rmsNormalized = 0.06f, isSpeechActive = false),
            animationTimeMs = 5_400L,
            darkBackground = false,
        )
    }

    @Test
    fun island_editing() {
        val state = OverlayUiState(
            session = DictationState.Editing(
                draftText = "I'm heading to the coffee shop in about ten minutes — grabbing two oat lattes!",
            ),
            engine = prewarmed,
            activeModelName = "Cohere Transcribe 2.0 Nano",
        )
        captureIsland(
            name = "island_editing",
            state = state,
            audioMeter = AudioMeter(rmsNormalized = 0.06f, isSpeechActive = false),
            animationTimeMs = 4_200L,
            darkBackground = false,
        )
    }

    @Test
    fun island_injecting() {
        val state = OverlayUiState(
            session = DictationState.Injecting(
                text = "I'm heading to the coffee shop in about ten minutes.",
                preferredMode = DeliveryMode.ACCESSIBILITY_NODE,
            ),
            engine = prewarmed,
            activeModelName = "Cohere Transcribe 2.0 Nano",
        )
        captureIsland(
            name = "island_injecting",
            state = state,
            audioMeter = AudioMeter(rmsNormalized = 0.12f, isSpeechActive = false),
            animationTimeMs = 6_100L,
            darkBackground = false,
        )
    }

    @Test
    fun island_speaking_dark_app() {
        val transcript = sampleTranscript(
            committed = listOf("Grabbing", "two", "oat", "lattes", "and", "a"),
            live = listOf("cardamom", "bun"),
        )
        val state = OverlayUiState(
            session = DictationState.Listening(
                trigger = TriggerSource.VOICE_ASSISTANT,
                startedAtMs = 1_000L,
                transcript = transcript,
                silence = SilenceCountdown(elapsedSilenceMs = 0L, armed = false),
                isSpeechActive = true,
            ),
            engine = prewarmed,
            activeModelName = "Cohere Transcribe 2.0 Nano",
        )
        captureIsland(
            name = "island_speaking_dark_app",
            state = state,
            audioMeter = AudioMeter(rmsNormalized = 0.84f, peakNormalized = 0.94f, isSpeechActive = true),
            animationTimeMs = 3_250L,
            darkBackground = true,
        )
    }

    private fun captureIsland(
        name: String,
        state: OverlayUiState,
        audioMeter: AudioMeter,
        animationTimeMs: Long,
        darkBackground: Boolean,
    ) {
        composeRule.setContent {
            Box(modifier = Modifier.fillMaxSize()) {
                IslandMockMessagingBackground(dark = darkBackground)
                DynamicIslandOverlayContent(
                    state = state,
                    audioMeter = audioMeter,
                    onSend = {},
                    onCancel = {},
                    animationTimeMsOverride = animationTimeMs,
                )
                SimulatedCameraPunchHole(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 11.dp),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }
}

@Composable
private fun SimulatedCameraPunchHole(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(Color(0xFF040507))
            .border(1.dp, Color(0xFF2B2F36), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(Color(0xFF0D111A))
                .border(0.5.dp, Color(0xFF1F2735), CircleShape),
        )
        Box(
            modifier = Modifier
                .offset(x = (-2.5).dp, y = (-2.5).dp)
                .size(3.5.dp)
                .clip(CircleShape)
                .background(Color(0xFF3A4E73).copy(alpha = 0.72f)),
        )
    }
}

@Composable
private fun IslandMockMessagingBackground(dark: Boolean) {
    val bg = if (dark) Color(0xFF111318) else Color(0xFFFFFFFF)
    val headerBg = if (dark) Color(0xFF171A21) else Color(0xFFFDFDFD)
    val divider = if (dark) Color(0xFF262B36) else Color(0xFFE7E9EE)
    val primaryText = if (dark) Color(0xFFE8ECF2) else Color(0xFF181C24)
    val secondaryText = if (dark) Color(0xFF8B93A3) else Color(0xFF6B7280)
    val incomingBubble = if (dark) Color(0xFF1F242E) else Color(0xFFF1F3F7)
    val incomingText = if (dark) Color(0xFFE5E9F0) else Color(0xFF1E2430)
    val outgoingBubble = if (dark) Color(0xFF2563EB) else Color(0xFF2383E2)
    val inputBg = if (dark) Color(0xFF1C2028) else Color(0xFFF4F6F9)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bg),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .background(headerBg)
                .padding(horizontal = 20.dp),
        ) {
            Text(
                text = "9:41",
                fontFamily = FontFamily.SansSerif,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = primaryText,
                modifier = Modifier.align(Alignment.CenterStart),
            )
            Row(
                modifier = Modifier.align(Alignment.CenterEnd),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "5G",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryText,
                )
                Box(
                    modifier = Modifier
                        .width(20.dp)
                        .height(10.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .border(1.dp, primaryText.copy(alpha = 0.7f), RoundedCornerShape(3.dp))
                        .padding(1.5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(1.5.dp))
                            .background(primaryText),
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(headerBg)
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = null,
                tint = primaryText,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (dark) Color(0xFF334155) else Color(0xFFDBEAFE)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "ML",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (dark) Color(0xFFE2E8F0) else Color(0xFF1D4ED8),
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Maya Lin",
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryText,
                )
                Text(
                    text = "Active now",
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 12.sp,
                    color = if (dark) Color(0xFF4ADE80) else Color(0xFF0F7B6C),
                )
            }
            Icon(
                imageVector = Icons.Rounded.Call,
                contentDescription = null,
                tint = secondaryText,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(16.dp))
            Icon(
                imageVector = Icons.Rounded.Videocam,
                contentDescription = null,
                tint = secondaryText,
                modifier = Modifier.size(22.dp),
            )
        }

        HorizontalDivider(thickness = 1.dp, color = divider)

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Today · 10:42 AM",
                fontSize = 11.sp,
                color = secondaryText,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )

            IslandChatBubble(
                text = "Hey! Are we still on for the coffee run before the design review?",
                isOutgoing = false,
                bgColor = incomingBubble,
                textColor = incomingText,
            )

            IslandChatBubble(
                text = "Yeah definitely, just wrapping up a quick pull request.",
                isOutgoing = true,
                bgColor = outgoingBubble,
                textColor = Color.White,
            )

            IslandChatBubble(
                text = "No rush. I'm grabbing a table by the window so we can look at the mockups.",
                isOutgoing = false,
                bgColor = incomingBubble,
                textColor = incomingText,
            )

            IslandChatBubble(
                text = "Want me to order your usual?",
                isOutgoing = false,
                bgColor = incomingBubble,
                textColor = incomingText,
            )

            IslandChatBubble(
                text = "Sounds great, I'll let you know as soon as I head downstairs.",
                isOutgoing = true,
                bgColor = outgoingBubble,
                textColor = Color.White,
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "10:46 AM",
                fontSize = 11.sp,
                color = secondaryText,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )

            IslandChatBubble(
                text = "Cool, just ping me your ETA when you're walking out.",
                isOutgoing = false,
                bgColor = incomingBubble,
                textColor = incomingText,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(bg)
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(inputBg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = secondaryText,
                    modifier = Modifier.size(18.dp),
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(RoundedCornerShape(9999.dp))
                    .background(inputBg)
                    .border(1.dp, divider, RoundedCornerShape(9999.dp))
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = "Message Maya...",
                    fontSize = 14.sp,
                    color = secondaryText,
                )
            }

            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(inputBg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Mic,
                    contentDescription = null,
                    tint = secondaryText,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(bg)
                .padding(top = 6.dp, bottom = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .width(108.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(9999.dp))
                    .background(if (dark) Color(0xFF475569) else Color(0xFFCBD5E1)),
            )
        }
    }
}

@Composable
private fun IslandChatBubble(
    text: String,
    isOutgoing: Boolean,
    bgColor: Color,
    textColor: Color,
) {
    val shape = RoundedCornerShape(
        topStart = 18.dp,
        topEnd = 18.dp,
        bottomStart = if (isOutgoing) 18.dp else 4.dp,
        bottomEnd = if (isOutgoing) 4.dp else 18.dp,
    )
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = if (isOutgoing) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.76f)
                .clip(shape)
                .background(bgColor)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(
                text = text,
                fontFamily = FontFamily.SansSerif,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                color = textColor,
            )
        }
    }
}
