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
import org.openwhisperflow.app.core.TranscriptAutocorrector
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

    private class FakeAutocorrector(
        ready: Boolean = true,
        private val transform: (String) -> String = { it },
    ) : TranscriptAutocorrector {
        val readyFlow = MutableStateFlow(ready)
        override val isReady: StateFlow<Boolean> = readyFlow
        val calls = mutableListOf<String>()

        override suspend fun correct(text: String): String {
            calls.add(text)
            return transform(text)
        }
    }

    private fun TestScope.createCoordinator(
        host: FakeAsrSessionHost,
        capture: FakeAudioCaptureSource,
        injector: FakeTextInjector,
        ringBuffer: FloatRingBuffer = FloatRingBuffer(),
        autocorrector: TranscriptAutocorrector? = null,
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
            autocorrector = autocorrector,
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

    @Test
    fun beginEditingStopsCaptureSuppressesAutoSendUpdatesDraftAndSendsEditedText() = runTest {
        val host = FakeAsrSessionHost().apply { finalText = "Stale ASR text" }
        val capture = FakeAudioCaptureSource()
        val injector = FakeTextInjector()
        val coordinator = createCoordinator(host, capture, injector)

        coordinator.prewarmActiveModel()
        runCurrent()
        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        runCurrent()

        host.emitPartial("Initial transcrpt")
        runCurrent()
        assertFalse(coordinator.uiState.value.isEditing)

        coordinator.beginEditing()
        runCurrent()

        assertFalse(capture.isStarted)
        assertEquals(1, capture.stopCount)
        assertEquals(1, host.resetCalls)
        assertTrue(coordinator.currentState.session is DictationState.Editing)
        assertTrue(coordinator.uiState.value.isEditing)
        assertEquals("Initial transcrpt", coordinator.uiState.value.editableText)

        advanceTimeBy(10_000L)
        host.emitPartial("Late ASR overwrite")
        runCurrent()

        assertTrue(coordinator.currentState.session is DictationState.Editing)
        assertEquals("Initial transcrpt", coordinator.uiState.value.editableText)
        assertTrue(injector.delivered.isEmpty())

        coordinator.updateDraft("Corrected transcript!")
        runCurrent()
        assertEquals("Corrected transcript!", coordinator.uiState.value.editableText)
        assertTrue(coordinator.uiState.value.canSend)

        coordinator.sendNow()
        runCurrent()

        assertEquals(0, host.finalizeCalls)
        assertEquals(listOf("Corrected transcript!"), injector.delivered)
        assertTrue(coordinator.currentState.session is DictationState.Settling)

        advanceTimeBy(SETTLE_DISMISS_DELAY_MS)
        runCurrent()
        assertTrue(coordinator.currentState.session is DictationState.Idle)
        assertFalse(coordinator.uiState.value.isEditing)
    }

    @Test
    fun cancelWhileEditingDiscardsDraftWithoutInjecting() = runTest {
        val host = FakeAsrSessionHost()
        val capture = FakeAudioCaptureSource()
        val injector = FakeTextInjector()
        var hidden = 0
        val coordinator = createCoordinator(host, capture, injector, onHide = { hidden += 1 })

        coordinator.prewarmActiveModel()
        runCurrent()
        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        runCurrent()
        host.emitPartial("Draft to discard")
        runCurrent()

        coordinator.beginEditing()
        runCurrent()
        coordinator.updateDraft("Edited draft to discard")
        runCurrent()

        coordinator.cancelSession()
        runCurrent()

        assertFalse(capture.isStarted)
        assertEquals(0, host.finalizeCalls)
        assertTrue(injector.delivered.isEmpty())
        assertTrue(coordinator.currentState.session is DictationState.Idle)
        assertFalse(coordinator.uiState.value.isEditing)
        assertEquals("", coordinator.uiState.value.editableText)
        assertEquals(1, hidden)
    }

    @Test
    fun disablingAutocorrectSkipsLiveAndFinalCorrection() = runTest {
        val host = FakeAsrSessionHost().apply { finalText = "she go to work." }
        val capture = FakeAudioCaptureSource()
        val injector = FakeTextInjector()
        val corrector = FakeAutocorrector { "She goes to work." }
        val coordinator = createCoordinator(host, capture, injector, autocorrector = corrector)

        coordinator.setAutocorrectEnabled(false)
        coordinator.prewarmActiveModel()
        runCurrent()
        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        runCurrent()
        host.emitPartial("she go to work.", committedPrefix = "she go to work.")
        runCurrent()
        coordinator.sendNow()
        runCurrent()

        assertTrue(corrector.calls.isEmpty())
        assertEquals(listOf("she go to work."), injector.delivered)
    }

    @Test
    fun liveStreamingClauseAutocorrectUpdatesCommittedTranscriptAndPreservesPrefix() = runTest {
        val host = FakeAsrSessionHost()
        val capture = FakeAudioCaptureSource()
        val injector = FakeTextInjector()
        val corrector = FakeAutocorrector(ready = true) { input ->
            input.replace("he go to school.", "He goes to school.")
        }
        val coordinator = createCoordinator(host, capture, injector, autocorrector = corrector)

        coordinator.prewarmActiveModel()
        runCurrent()
        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        runCurrent()

        host.emitPartial("he go to school", committedPrefix = "he go to")
        runCurrent()
        assertTrue(corrector.calls.isEmpty())

        host.emitPartial("he go to school. then", committedPrefix = "he go to school.")
        runCurrent()
        assertEquals(listOf("he go to school."), corrector.calls)
        assertEquals("He goes to school.", coordinator.uiState.value.transcript.committedText)
        assertEquals("then", coordinator.uiState.value.transcript.liveTailText)

        host.emitPartial("he go to school. then I leave", committedPrefix = "he go to school.")
        runCurrent()
        assertEquals(listOf("he go to school."), corrector.calls)
        assertEquals("He goes to school.", coordinator.uiState.value.transcript.committedText)
        assertEquals("then I leave", coordinator.uiState.value.transcript.liveTailText)
    }

    @Test
    fun finalSendAppliesAutocorrectBeforeInjection() = runTest {
        val host = FakeAsrSessionHost().apply { finalText = "she dont like rain." }
        val capture = FakeAudioCaptureSource()
        val injector = FakeTextInjector()
        val corrector = FakeAutocorrector(ready = true) { "She doesn't like rain." }
        val coordinator = createCoordinator(host, capture, injector, autocorrector = corrector)

        coordinator.prewarmActiveModel()
        runCurrent()
        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        runCurrent()

        host.emitPartial("she dont like rain")
        runCurrent()

        coordinator.sendNow()
        runCurrent()

        assertEquals(1, host.finalizeCalls)
        assertEquals(listOf("she dont like rain."), corrector.calls)
        assertEquals(listOf("She doesn't like rain."), injector.delivered)
        assertTrue(coordinator.currentState.session is DictationState.Settling)
    }

    @Test
    fun editingManualSendBypassesAutocorrectAndPreservesUserEditsVerbatim() = runTest {
        val host = FakeAsrSessionHost().apply { finalText = "ignored asr" }
        val capture = FakeAudioCaptureSource()
        val injector = FakeTextInjector()
        val corrector = FakeAutocorrector(ready = true) { "SHOULD NOT OVERWRITE" }
        val coordinator = createCoordinator(host, capture, injector, autocorrector = corrector)

        coordinator.prewarmActiveModel()
        runCurrent()
        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        runCurrent()

        host.emitPartial("initial words")
        runCurrent()

        coordinator.beginEditing()
        runCurrent()
        coordinator.updateDraft("my exact manual phrasing")
        runCurrent()

        coordinator.sendNow()
        runCurrent()

        assertEquals(0, host.finalizeCalls)
        assertTrue(corrector.calls.isEmpty())
        assertEquals(listOf("my exact manual phrasing"), injector.delivered)
    }

    @Test
    fun sendReleasesOverlayFocusAndWaitsBeforeInjecting() = runTest {
        val events = mutableListOf<String>()
        val host = FakeAsrSessionHost().apply { finalText = "Ready to inject" }
        val capture = FakeAudioCaptureSource()
        val injector = object : TextInjector {
            override suspend fun deliver(text: String): DeliveryResult {
                events.add("deliver:$text")
                return DeliveryResult(DeliveryMode.ACCESSIBILITY_NODE, null)
            }
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = MonotonicClock { testScheduler.currentTime }
        val coordinator = DictationCoordinator(
            asrHost = host,
            audioCapture = capture,
            textInjector = injector,
            clock = clock,
            mainDispatcher = dispatcher,
            scope = backgroundScope,
            deliverySettleDelayMs = 100L,
        )
        coordinator.setPrepareOverlayForDelivery {
            events.add("prepare@${testScheduler.currentTime}")
        }

        coordinator.prewarmActiveModel()
        runCurrent()
        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        runCurrent()
        host.emitPartial("Ready to inject")
        runCurrent()
        coordinator.beginEditing()
        runCurrent()

        coordinator.sendNow()
        runCurrent()
        assertEquals(listOf("prepare@0"), events)

        advanceTimeBy(99L)
        runCurrent()
        assertEquals(listOf("prepare@0"), events)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf("prepare@0", "deliver:Ready to inject"), events)
        assertTrue(coordinator.currentState.session is DictationState.Settling)
    }

    @Test
    fun clearPrepareOverlayForDeliveryOnlyClearsMatchingHandler() = runTest {
        val host = FakeAsrSessionHost()
        val capture = FakeAudioCaptureSource()
        val injector = FakeTextInjector()
        val coordinator = createCoordinator(host, capture, injector)
        val calls = mutableListOf<String>()
        val oldHandler: suspend () -> Unit = { calls.add("old") }
        val newHandler: suspend () -> Unit = { calls.add("new") }

        coordinator.setPrepareOverlayForDelivery(oldHandler)
        coordinator.setPrepareOverlayForDelivery(newHandler)
        coordinator.clearPrepareOverlayForDelivery(oldHandler)

        coordinator.prewarmActiveModel()
        runCurrent()
        coordinator.startSession(TriggerSource.VOICE_ASSISTANT)
        runCurrent()
        coordinator.beginEditing()
        runCurrent()
        coordinator.updateDraft("hello")
        runCurrent()
        coordinator.sendNow()
        advanceTimeBy(DictationCoordinator.DELIVERY_SETTLE_DELAY_MS)
        runCurrent()

        assertEquals(listOf("new"), calls)
    }
}
