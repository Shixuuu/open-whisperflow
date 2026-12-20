package org.openwhisperflow.app.asr

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.openwhisperflow.app.core.AUDIO_SAMPLE_RATE_HZ
import org.openwhisperflow.app.core.AudioMeter
import org.openwhisperflow.app.core.FloatRingBuffer
import org.openwhisperflow.app.core.MonotonicClock

interface AudioRecordSource {
    val sampleRate: Int
    val frameSamples: Int
    fun start()
    fun read(buffer: ShortArray, offset: Int, size: Int): Int
    fun stop()
    fun release()
}

class AndroidAudioRecordSource(
    override val sampleRate: Int = AUDIO_SAMPLE_RATE_HZ,
    override val frameSamples: Int = DEFAULT_FRAME_SAMPLES,
) : AudioRecordSource {
    private var recorder: AudioRecord? = null

    @SuppressLint("MissingPermission")
    override fun start() {
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBytes = AudioRecord.getMinBufferSize(sampleRate, channelConfig, encoding)
        if (minBytes <= 0) {
            throw IllegalStateException("AudioRecord.getMinBufferSize failed: $minBytes")
        }
        val targetBytes = maxOf(minBytes, frameSamples * BYTES_PER_SAMPLE * MIN_FRAME_BUFFERS)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRate,
            channelConfig,
            encoding,
            targetBytes,
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("AudioRecord failed to initialize")
        }
        recorder = record
        record.startRecording()
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            record.release()
            recorder = null
            throw IllegalStateException("AudioRecord failed to enter recording state")
        }
    }

    override fun read(buffer: ShortArray, offset: Int, size: Int): Int {
        val active = recorder ?: return -1
        return active.read(buffer, offset, size, AudioRecord.READ_BLOCKING)
    }

    override fun stop() {
        val active = recorder ?: return
        runCatching {
            if (active.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                active.stop()
            }
        }
    }

    override fun release() {
        val active = recorder ?: return
        recorder = null
        runCatching { active.release() }
    }

    companion object {
        const val DEFAULT_FRAME_SAMPLES = AUDIO_SAMPLE_RATE_HZ / 50
        private const val BYTES_PER_SAMPLE = 2
        private const val MIN_FRAME_BUFFERS = 2
    }
}

class AudioCaptureController(
    val ringBuffer: FloatRingBuffer = FloatRingBuffer(),
    private val vad: AdaptiveVad = AdaptiveVad(),
    private val clock: MonotonicClock = MonotonicClock { SystemClock.elapsedRealtime() },
    private val startupBlankMs: Long = DEFAULT_STARTUP_BLANK_MS,
    private val sourceFactory: () -> AudioRecordSource = { AndroidAudioRecordSource() },
) {
    private val running = AtomicBoolean(false)
    private val _audioMeter = MutableStateFlow(AudioMeter())
    val audioMeter: StateFlow<AudioMeter> = _audioMeter.asStateFlow()

    @Volatile
    private var captureThread: Thread? = null

    @Volatile
    private var activeSource: AudioRecordSource? = null

    @Volatile
    private var lastSpeechActive = false

    val isCapturing: Boolean
        get() = running.get()

    fun start(
        onCaptureReady: (Long) -> Unit = {},
        onSpeechActivityChanged: (Boolean, Long) -> Unit = { _, _ -> },
        onError: (Throwable) -> Unit = {},
    ) {
        if (!running.compareAndSet(false, true)) return

        vad.reset()
        lastSpeechActive = false
        _audioMeter.value = AudioMeter(sampleTimestampMs = clock.nowMs())

        val thread = Thread(
            {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
                val source = try {
                    sourceFactory().also {
                        activeSource = it
                        it.start()
                    }
                } catch (error: Throwable) {
                    running.set(false)
                    activeSource = null
                    onError(error)
                    return@Thread
                }

                val frameSize = source.frameSamples
                val pcmBuffer = ShortArray(frameSize)
                val floatBuffer = FloatArray(frameSize)
                var remainingBlankSamples = ((source.sampleRate * startupBlankMs) / 1_000L).toInt().coerceAtLeast(0)

                onCaptureReady(clock.nowMs())

                try {
                    while (running.get()) {
                        val readCount = source.read(pcmBuffer, 0, frameSize)
                        if (readCount > 0) {
                            if (remainingBlankSamples > 0) {
                                if (readCount <= remainingBlankSamples) {
                                    remainingBlankSamples -= readCount
                                    continue
                                }
                                val keepOffset = remainingBlankSamples
                                val keepLength = readCount - keepOffset
                                remainingBlankSamples = 0
                                AdaptiveVad.pcm16ToFloat(pcmBuffer, keepOffset, keepLength, floatBuffer)
                                ringBuffer.write(floatBuffer, 0, keepLength)
                                val nowMs = clock.nowMs()
                                val meter = vad.processFrame(floatBuffer, 0, keepLength, nowMs)
                                _audioMeter.value = meter
                                if (meter.isSpeechActive != lastSpeechActive) {
                                    lastSpeechActive = meter.isSpeechActive
                                    onSpeechActivityChanged(meter.isSpeechActive, nowMs)
                                }
                                continue
                            }
                            AdaptiveVad.pcm16ToFloat(pcmBuffer, readCount, floatBuffer)
                            ringBuffer.write(floatBuffer, 0, readCount)
                            val nowMs = clock.nowMs()
                            val meter = vad.processFrame(floatBuffer, 0, readCount, nowMs)
                            _audioMeter.value = meter
                            if (meter.isSpeechActive != lastSpeechActive) {
                                lastSpeechActive = meter.isSpeechActive
                                onSpeechActivityChanged(meter.isSpeechActive, nowMs)
                            }
                        } else if (readCount < 0 && running.get()) {
                            onError(IllegalStateException("AudioRecord read error: $readCount"))
                            break
                        }
                    }
                } catch (error: Throwable) {
                    if (running.get()) {
                        onError(error)
                    }
                } finally {
                    running.set(false)
                    source.stop()
                    source.release()
                    if (activeSource === source) {
                        activeSource = null
                    }
                    lastSpeechActive = false
                    _audioMeter.value = AudioMeter(sampleTimestampMs = clock.nowMs())
                }
            },
            CAPTURE_THREAD_NAME,
        )
        thread.isDaemon = true
        captureThread = thread
        thread.start()
    }

    fun drainBufferedAudio(): FloatArray = ringBuffer.drainAll()

    fun resetBuffer() {
        ringBuffer.clear()
        vad.reset()
        lastSpeechActive = false
        _audioMeter.value = AudioMeter(sampleTimestampMs = clock.nowMs())
    }

    fun stop() {
        running.set(false)
        activeSource?.stop()
        val thread = captureThread
        captureThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(STOP_JOIN_TIMEOUT_MS) }
        }
        activeSource?.release()
        activeSource = null
        lastSpeechActive = false
        _audioMeter.value = AudioMeter(sampleTimestampMs = clock.nowMs())
    }

    companion object {
        const val DEFAULT_STARTUP_BLANK_MS = 100L
        private const val CAPTURE_THREAD_NAME = "audio-capture"
        private const val STOP_JOIN_TIMEOUT_MS = 500L
    }
}
