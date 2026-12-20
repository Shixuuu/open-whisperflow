package org.openwhisperflow.app.system

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Minimal RecognitionService declaration required by Android's VoiceInteractionServiceInfo
 * validator before binding WhisperFlowVoiceInteractionService as the default Digital Assistant.
 *
 * All live dictation audio capture and on-device decoding run inside
 * [WhisperFlowVoiceInteractionSession] via [DictationCoordinator].
 */
class WhisperFlowRecognitionService : RecognitionService() {

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        listener?.error(SpeechRecognizer.ERROR_CLIENT)
    }

    override fun onCancel(listener: Callback?) = Unit

    override fun onStopListening(listener: Callback?) = Unit
}
