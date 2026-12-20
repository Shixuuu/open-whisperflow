package org.openwhisperflow.app.asr

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt
import org.openwhisperflow.app.core.AudioMeter

class AdaptiveVad(
    private val initialNoiseFloorDb: Float = DEFAULT_INITIAL_NOISE_FLOOR_DB,
    private val hangoverMs: Long = DEFAULT_HANGOVER_MS,
    private val minSpeechOnsetMs: Long = DEFAULT_MIN_SPEECH_ONSET_MS,
    private val noiseFloorAlpha: Float = DEFAULT_NOISE_FLOOR_ALPHA,
    private val enterOffsetDb: Float = DEFAULT_ENTER_OFFSET_DB,
    private val leaveOffsetDb: Float = DEFAULT_LEAVE_OFFSET_DB,
    private val enterFloorDb: Float = DEFAULT_ENTER_FLOOR_DB,
    private val leaveFloorDb: Float = DEFAULT_LEAVE_FLOOR_DB,
    private val rmsAttack: Float = DEFAULT_RMS_ATTACK,
    private val rmsDecay: Float = DEFAULT_RMS_DECAY,
    private val peakAttack: Float = DEFAULT_PEAK_ATTACK,
    private val peakDecay: Float = DEFAULT_PEAK_DECAY,
) {
    private var noiseFloorDb = initialNoiseFloorDb
    private var smoothedRms = 0f
    private var smoothedPeak = 0f
    private var isSpeechActive = false
    private var aboveEnterSinceMs = NOT_SET_MS
    private var belowLeaveSinceMs = NOT_SET_MS

    val currentNoiseFloorDb: Float
        get() = noiseFloorDb

    fun processFrame(
        samples: FloatArray,
        offset: Int = 0,
        length: Int = samples.size - offset,
        timestampMs: Long,
    ): AudioMeter {
        if (length <= 0) {
            return AudioMeter(
                rmsNormalized = smoothedRms,
                peakNormalized = smoothedPeak,
                isSpeechActive = isSpeechActive,
                sampleTimestampMs = timestampMs,
            )
        }

        var sumSquares = 0.0
        var peak = 0f
        val end = offset + length
        for (i in offset until end) {
            val sample = samples[i]
            sumSquares += (sample * sample).toDouble()
            val magnitude = abs(sample)
            if (magnitude > peak) {
                peak = magnitude
            }
        }

        val rms = sqrt(sumSquares / length).toFloat()
        val rmsDb = linearToDb(rms)
        val peakDb = linearToDb(peak)

        val enterThresholdDb = max(enterFloorDb, noiseFloorDb + enterOffsetDb)
        val leaveThresholdDb = max(leaveFloorDb, noiseFloorDb + leaveOffsetDb)

        if (!isSpeechActive) {
            if (rmsDb >= enterThresholdDb) {
                if (aboveEnterSinceMs == NOT_SET_MS) {
                    aboveEnterSinceMs = timestampMs
                }
                if (minSpeechOnsetMs <= 0L || timestampMs - aboveEnterSinceMs >= minSpeechOnsetMs) {
                    isSpeechActive = true
                    aboveEnterSinceMs = NOT_SET_MS
                    belowLeaveSinceMs = NOT_SET_MS
                }
            } else {
                aboveEnterSinceMs = NOT_SET_MS
                val updatedFloor = noiseFloorDb + noiseFloorAlpha * (rmsDb - noiseFloorDb)
                noiseFloorDb = updatedFloor.coerceIn(MIN_NOISE_FLOOR_DB, MAX_NOISE_FLOOR_DB)
            }
        } else {
            if (rmsDb < leaveThresholdDb) {
                if (belowLeaveSinceMs == NOT_SET_MS) {
                    belowLeaveSinceMs = timestampMs
                } else if (timestampMs - belowLeaveSinceMs >= hangoverMs) {
                    isSpeechActive = false
                    belowLeaveSinceMs = NOT_SET_MS
                }
            } else {
                belowLeaveSinceMs = NOT_SET_MS
            }
        }

        val targetRms = mapDbToUnit(rmsDb, METER_MIN_DB, RMS_MAX_DB)
        val targetPeak = mapDbToUnit(peakDb, METER_MIN_DB, PEAK_MAX_DB)

        smoothedRms = smooth(smoothedRms, targetRms, rmsAttack, rmsDecay)
        smoothedPeak = smooth(smoothedPeak, targetPeak, peakAttack, peakDecay)

        return AudioMeter(
            rmsNormalized = smoothedRms,
            peakNormalized = smoothedPeak,
            isSpeechActive = isSpeechActive,
            sampleTimestampMs = timestampMs,
        )
    }

    fun reset() {
        noiseFloorDb = initialNoiseFloorDb
        smoothedRms = 0f
        smoothedPeak = 0f
        isSpeechActive = false
        aboveEnterSinceMs = NOT_SET_MS
        belowLeaveSinceMs = NOT_SET_MS
    }

    companion object {
        const val DEFAULT_INITIAL_NOISE_FLOOR_DB = -52f
        const val DEFAULT_HANGOVER_MS = 250L
        const val DEFAULT_MIN_SPEECH_ONSET_MS = 60L
        const val DEFAULT_NOISE_FLOOR_ALPHA = 0.02f
        const val DEFAULT_ENTER_OFFSET_DB = 10f
        const val DEFAULT_LEAVE_OFFSET_DB = 6f
        const val DEFAULT_ENTER_FLOOR_DB = -42f
        const val DEFAULT_LEAVE_FLOOR_DB = -46f
        const val DEFAULT_RMS_ATTACK = 0.55f
        const val DEFAULT_RMS_DECAY = 0.14f
        const val DEFAULT_PEAK_ATTACK = 0.85f
        const val DEFAULT_PEAK_DECAY = 0.20f

        private const val MIN_NOISE_FLOOR_DB = -68f
        private const val MAX_NOISE_FLOOR_DB = -30f
        private const val METER_MIN_DB = -55f
        private const val RMS_MAX_DB = -10f
        private const val PEAK_MAX_DB = -6f
        private const val MIN_AMPLITUDE = 1e-5f
        private const val NOT_SET_MS = Long.MIN_VALUE
        private const val PCM16_SCALE = 1f / 32768f

        fun linearToDb(amplitude: Float): Float =
            (20.0 * log10(max(amplitude, MIN_AMPLITUDE).toDouble())).toFloat()

        fun mapDbToUnit(db: Float, minDb: Float, maxDb: Float): Float {
            if (maxDb <= minDb) return 0f
            return ((db - minDb) / (maxDb - minDb)).coerceIn(0f, 1f)
        }

        fun pcm16ToFloat(src: ShortArray, length: Int, dest: FloatArray) {
            pcm16ToFloat(src, 0, length, dest)
        }

        fun pcm16ToFloat(src: ShortArray, offset: Int, length: Int, dest: FloatArray) {
            for (i in 0 until length) {
                dest[i] = (src[offset + i] * PCM16_SCALE).coerceIn(-1f, 1f)
            }
        }

        private fun smooth(current: Float, target: Float, attack: Float, decay: Float): Float {
            val alpha = if (target > current) attack else decay
            return (current + alpha * (target - current)).coerceIn(0f, 1f)
        }
    }
}
