package org.openwhisperflow.app.system

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwhisperflow.app.core.AudioMeter
import org.openwhisperflow.app.core.DeliveryMode
import org.openwhisperflow.app.core.DeliveryResult
import org.openwhisperflow.app.core.DictationState
import org.openwhisperflow.app.core.EngineKind
import org.openwhisperflow.app.core.EngineState
import org.openwhisperflow.app.core.FloatRingBuffer
import org.openwhisperflow.app.core.ModelId
import org.openwhisperflow.app.core.MonotonicClock
import org.openwhisperflow.app.core.SETTLE_DISMISS_DELAY_MS
import org.openwhisperflow.app.core.TextInjector
import org.openwhisperflow.app.core.TriggerSource

@OptIn(ExperimentalCoroutinesApi::class)
class DictationCoordinatorTest {

    private class FakeAudioCaptureSource : AudioCaptureSource {
        val meterFlow = MutableStateFlow(AudioMeter())
        override val audioMeter: StateFlow<AudioMeter> = meterFlow
        var startCount = 0
        var stopCount = 0
        var isStarted = false
        var activeRingBuffer: FloatRingBuffer? = null
        private var speechCallback: ((Boolean) -> Unit)? = null

        override fun start(
            ringBuffer: FloatRingBuffer,
            onSpeechActivity: (active: Boolean) -> Unit,
            onError: (Throwable) -> Unit,
        ): Boolean {
            startCount += 1
            isStarted = true
            activeRingBuffer = ringBuffer
            speechCallback = onSpeechActivity
            return true
        }

        override fun stop() {
            stopCount += 1
            isStarted = false
            speechCallback = null
        }

        fun writeSamples(samples: FloatArray) {
            activeRingBuffer?.write(samples)
        }

        fun emitSpeech(active: Boolean) {
            speechCallback?.invoke(active)
        }
    }

    private class FakeAsrSessionHost(
        private val modelId: ModelId = ModelId("cohere-nano-int4"),
        private val kind: EngineKind = EngineKind.OFFLINE_COHERE,
        private val displayName: String = "Cohere Transcribe 2.0 Nano",
    ) : AsrSessionHost {
        var prewarmCalls = 0
        var beginCalls = 0
        var finalizeCalls = 0
        var resetCalls = 0
        var evictCalls = 0
        var drainedSamples: FloatArray = FloatArray(0)
        var finalText: String = ""
        var delayPrewarm = false
        var pendingListener: AsrSessionListener? = null
        private var activeListener: AsrSessionListener? = null

        override suspend fun prewarmActiveModel(listener: AsrSessionListener): Result<AsrReadyInfo> {
            prewarmCalls += 1
            if (delayPrewarm) {
                pendingListener = listener
                kotlinx.coroutines.suspendCancellableCoroutine<Unit> { }
            }
            return Result.success(AsrReadyInfo(modelId, kind, displayName))
        }

        override suspend fun beginStream(
            ringBuffer: FloatRingBuffer,
            listener: AsrSessionListener,
        ) {
            beginCalls += 1
            activeListener = listener
            drainedSamples = ringBuffer.drainAll()
        }

        override suspend fun finalizeStream(): String {
            finalizeCalls += 1
            return finalText
        }

        override suspend fun resetStream() {
            resetCalls += 1
            activeListener = null
        }

        override suspend fun evict() {
            evictCalls += 1
            activeListener = null
        }

        fun emitPartial(text: String, committedPrefix: String? = null) {
            activeListener?.onPartialTranscript(text, committedPrefix)
        }
    }

    private class FakeTextInjector(
        private val result: DeliveryResult = DeliveryResult(DeliveryMode.ACCESSIBILITY_NODE, null),
    ) : TextInjector {
        val delivered = mutableListOf<String>()

        override suspend fun deliver(text: String): DeliveryResult {
            delivered.add(text)
            return result
        }
    }

    private fun TestScope.createCoordinator(
        host: FakeAsrSessionHost,
        capture: FakeAudioCaptureSource,
        injector: FakeTextInjector,
        ringBuffer: FloatRingBuffer = FloatRingBuffer(),
        onShow: () -> Unit = {},
        onHide: () -> Unit = {},
    ): DictationCoordinator {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = MonotonicClock { testScheduler.currentTime }
        return DictationCoordinator(
            asrHost = host,
            audioCapture = capture,
            textInjector = injector,
            ringBuffer = ringBuffer,
            clock = clock,
            mainDispatcher = dispatcher,
            scope = backgroundScope,
            onShowOverlay = onShow,
            onHideOverlay = onHide,
        )
    }

    @Test
    fun startsAudioCaptureAtT0WhileEngineWarmingAndDrainsBufferWhenReady() = runTest {
        val host = FakeAsrSessionHost().apply { delayPrewarm = true }
        val capture = FakeAudioCaptureSource()
        val injector = FakeTextInjector()
        var shown = 0
        val coordinator = createCoordinator(host, capture, injector, onShow = { shown += 1 })

        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        runCurrent()

        assertEquals(1, capture.startCount)
        assertTrue(capture.isStarted)
        assertEquals(1, shown)
        assertTrue(coordinator.currentState.session is DictationState.Armed)
        assertTrue(coordinator.currentState.engine is EngineState.Warming)

        val openingPcm = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f)
        capture.writeSamples(openingPcm)

        coordinator.onEngineReady(AsrReadyInfo(ModelId("cohere-nano-int4"), EngineKind.OFFLINE_COHERE, "Cohere"))
        runCurrent()

        assertTrue(coordinator.currentState.engine is EngineState.Prewarmed)
        assertTrue(coordinator.currentState.session is DictationState.Listening)
        assertEquals(1, host.beginCalls)
        assertEquals(openingPcm.toList(), host.drainedSamples.toList())
    }

    @Test
    fun streamsPartialsAndManualSendInjectsWhileKeepingEnginePrewarmed() = runTest {
        val host = FakeAsrSessionHost().apply { finalText = "Hello world." }
        val capture = FakeAudioCaptureSource()
        val injector = FakeTextInjector()
        var hidden = 0
        val coordinator = createCoordinator(host, capture, injector, onHide = { hidden += 1 })

        coordinator.prewarmActiveModel()
        runCurrent()
        assertTrue(coordinator.currentState.engine is EngineState.Prewarmed)

        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        runCurrent()
        assertTrue(coordinator.currentState.session is DictationState.Listening)

        host.emitPartial("Hello wor", committedPrefix = "Hello")
        runCurrent()
        assertEquals("Hello", coordinator.uiState.value.transcript.committedText)
        assertEquals("wor", coordinator.uiState.value.transcript.liveTailText)

        host.emitPartial("Hello world", committedPrefix = "Hello world")
        runCurrent()
        assertEquals("Hello world", coordinator.uiState.value.transcript.committedText)

        coordinator.sendNow()
        runCurrent()

        assertEquals(1, host.finalizeCalls)
        assertEquals(listOf("Hello world."), injector.delivered)
        assertTrue(coordinator.currentState.session is DictationState.Settling)
        assertTrue(coordinator.currentState.engine is EngineState.Prewarmed)
        assertEquals(0, host.evictCalls)

        advanceTimeBy(SETTLE_DISMISS_DELAY_MS)
        runCurrent()

        assertTrue(coordinator.currentState.session is DictationState.Idle)
        assertTrue(coordinator.currentState.engine is EngineState.Prewarmed)
        assertEquals(1, hidden)

        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        runCurrent()
        assertEquals(1, host.prewarmCalls)
        assertEquals(2, host.beginCalls)
        assertTrue(coordinator.currentState.session is DictationState.Listening)
    }

    @Test
    fun silenceTimeoutAutoSendsAfterFiveSeconds() = runTest {
        val host = FakeAsrSessionHost().apply { finalText = "Auto sent note" }
        val capture = FakeAudioCaptureSource()
        val injector = FakeTextInjector()
        val coordinator = createCoordinator(host, capture, injector)

        coordinator.prewarmActiveModel()
        runCurrent()
        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        runCurrent()

        host.emitPartial("Auto sent note")
        runCurrent()

        advanceTimeBy(4_900L)
        runCurrent()
        assertTrue(coordinator.currentState.session is DictationState.Listening)
        assertTrue(injector.delivered.isEmpty())

        advanceTimeBy(200L)
        runCurrent()
        assertEquals(1, host.finalizeCalls)
        assertEquals(listOf("Auto sent note"), injector.delivered)
        assertTrue(coordinator.currentState.session is DictationState.Settling)

        advanceTimeBy(SETTLE_DISMISS_DELAY_MS)
        runCurrent()
        assertTrue(coordinator.currentState.session is DictationState.Idle)
        assertTrue(coordinator.currentState.engine is EngineState.Prewarmed)
    }

    @Test
    fun cancelStopsCaptureClearsBufferAndDoesNotInject() = runTest {
        val host = FakeAsrSessionHost().apply { finalText = "Should not inject" }
        val capture = FakeAudioCaptureSource()
        val injector = FakeTextInjector()
        val ringBuffer = FloatRingBuffer()
        var hidden = 0
        val coordinator = createCoordinator(host, capture, injector, ringBuffer = ringBuffer, onHide = { hidden += 1 })

        coordinator.prewarmActiveModel()
        runCurrent()
        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        runCurrent()
        host.emitPartial("Draft text")
        capture.writeSamples(floatArrayOf(0.5f, -0.5f))
        runCurrent()

        coordinator.cancelSession()
        runCurrent()

        assertFalse(capture.isStarted)
        assertTrue(ringBuffer.isEmpty)
        assertEquals(1, host.resetCalls)
        assertEquals(0, host.finalizeCalls)
        assertTrue(injector.delivered.isEmpty())
        assertTrue(coordinator.currentState.session is DictationState.Idle)
        assertTrue(coordinator.currentState.engine is EngineState.Prewarmed)
        assertEquals(1, hidden)
    }

    @Test
    fun emptySessionDismissesAtSixSecondsWithoutInjecting() = runTest {
        val host = FakeAsrSessionHost()
        val capture = FakeAudioCaptureSource()
        val injector = FakeTextInjector()
        var hidden = 0
        val coordinator = createCoordinator(host, capture, injector, onHide = { hidden += 1 })

        coordinator.prewarmActiveModel()
        runCurrent()
        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        runCurrent()

        advanceTimeBy(6_100L)
        advanceUntilIdle()

        assertEquals(0, host.finalizeCalls)
        assertTrue(injector.delivered.isEmpty())
        assertTrue(coordinator.currentState.session is DictationState.Idle)
        assertEquals(1, hidden)
    }
}
