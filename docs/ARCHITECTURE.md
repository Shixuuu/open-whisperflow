# Open WhisperFlow — Architecture

Open-source native Android dictation app (Kotlin + Jetpack Compose) built around a single on-device ASR runtime (`sherpa-onnx` v2.0.4), zero-cold-start assistant triggering, a transparent dot-wave overlay, and real text injection into any focused app.

> **Premise Fact-Check (flagged 2026-12-20)**
> - **`coqui/XTTS-v2` is Text-to-Speech (TTS), not dictation/ASR** (`pipeline_tag=text-to-speech`, non-commercial CPML license, 1.99 GB). Excluded from Open WhisperFlow.
> - **Default model = Cohere Transcribe 2.0 Nano (Apache 2.0, 450M, 14 languages):** `Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4` (`457.7 MB`) is the default recommended model, with the official k2-fsa `csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8` (`910.5 MB`) alongside it in the catalog. It runs natively on Android via `sherpa-onnx` v2.0.4's `OfflineCohereTranscribeModelConfig`. Standard GitHub release APKs stay thin with a **one-tap first-launch download** of Cohere Transcribe 2.0 Nano int4, and `-PbundleDefaultModel=true` optionally bundles it inside the APK for a fully offline self-contained build.

---

## 1. Design Principles

1. **Single runtime for v1 (`sherpa-onnx` v2.0.4):** Covers true streaming transducers (Zipformer), Cohere 2.0 Nano, Moonshine, SenseVoice, Whisper, and Parakeet through one verified native library. Dual-runtime NDK complexity (e.g. `whisper.cpp` / `transcribe.cpp` for GGUF) is deferred out of v1; `.gguf` imports are rejected with an actionable message pointing users to ONNX exports.
2. **State machine over scattered booleans:** All dictation lifecycle and engine warmth transitions live in sealed Kotlin types reduced through a single pure function (`DictationReducer`).
3. **Zero cold start by design:** The assistant service pre-warms the active recognizer in memory. Audio capture begins into a pre-allocated ring buffer at `t=0` of the trigger, before the UI finishes drawing or the engine finishes waking.
4. **Stay out of the user's way:** Two screens in the main app (Status / Home and Models). No history feed, no analytics, no accounts, no cloud sync, no settings maze.
5. **Pure Kotlin core:** State transitions, token diffing, silence tracking, ring buffer, and rate-limit parsing have zero Android UI or JNI dependencies and are unit-tested on the JVM.

---

## 2. Core Domain Model (`org.openwhisperflow.app.core`)

### 2.1 Model Catalog & Import Types

```kotlin
@JvmInline value class ModelId(val value: String)

enum class EngineKind {
    ONLINE_TRANSDUCER,   // Zipformer streaming via OnlineRecognizer
    OFFLINE_COHERE,      // Cohere Transcribe 2.0 Nano via OfflineRecognizer
    OFFLINE_MOONSHINE,   // Moonshine tiny/base int8
    OFFLINE_SENSE_VOICE, // SenseVoice zh/en/ja/ko/yue int8 (built-in punct + ITN)
    OFFLINE_WHISPER,     // Whisper tiny/base/small int8
    OFFLINE_PARAKEET,    // NeMo Parakeet TDT transducer int8
}

enum class Quantization { INT4, INT8, FP16, FP32, UNKNOWN }

enum class ModelOrigin { BUNDLED, CURATED_REMOTE, HF_BROWSED, LOCAL_IMPORT }

data class ModelFileSpec(
    val relativePath: String,
    val sizeBytes: Long,
    val sha256: String? = null,
    val role: FileRole,
)

enum class FileRole {
    TOKENS,
    ENCODER,
    DECODER,
    JOINER,
    MODEL,
    PREPROCESS,
    UNCACHED_DECODE,
    CACHED_DECODE,
    EXTERNAL_DATA,
    OTHER,
}

data class ModelSpec(
    val id: ModelId,
    val displayName: String,
    val repoId: String,
    val engineKind: EngineKind,
    val quantization: Quantization,
    val languages: List<String>,
    val totalSizeBytes: Long,
    val license: String,
    val origin: ModelOrigin,
    val streaming: Boolean,
    val files: List<ModelFileSpec>,
    val tagline: String,
    val recommended: Boolean = false,
)

sealed interface InstalledModelState {
    data object NotInstalled : InstalledModelState
    data class Downloading(val bytesRead: Long, val totalBytes: Long, val speedBps: Long) : InstalledModelState
    data class Extracting(val progress: Float) : InstalledModelState
    data class Ready(val localDirPath: String, val installedAtMs: Long) : InstalledModelState
    data class Failed(val reason: String, val retryable: Boolean) : InstalledModelState
}
```

### 2.2 Streaming Transcript & Telemetry Types

```kotlin
data class TranscriptToken(
    val index: Int,
    val text: String,
    val isStable: Boolean,
    val enteredAtMs: Long,
)

data class StreamingTranscript(
    val tokens: List<TranscriptToken> = emptyList(),
    val rawText: String = "",
) {
    val isEmpty: Boolean get() = rawText.isBlank()
}

data class AudioMeter(
    val rmsNormalized: Float = 0f,     // 0f..1f smoothed RMS for dot-wave border
    val peakNormalized: Float = 0f,    // 0f..1f short-attack peak
    val isSpeechActive: Boolean = false,
    val sampleTimestampMs: Long = 0L,
)

data class SilenceCountdown(
    val elapsedSilenceMs: Long = 0L,
    val timeoutMs: Long = DEFAULT_SILENCE_TIMEOUT_MS, // 5_000L
    val armed: Boolean = false,        // True only after speech/transcript detected
) {
    val remainingFraction: Float
        get() = if (!armed) 1f else (1f - elapsedSilenceMs.toFloat() / timeoutMs).coerceIn(0f, 1f)
    val shouldShowCue: Boolean
        get() = armed && elapsedSilenceMs >= SILENCE_CUE_THRESHOLD_MS // 1_000L
}

enum class TriggerSource { VOICE_ASSISTANT, ASSIST_FALLBACK, IN_APP_TEST }
enum class FlushReason { USER_SEND, SILENCE_TIMEOUT }
enum class DeliveryMode { ACCESSIBILITY_NODE, CLIPBOARD_FALLBACK, EMPTY_DISMISS }
enum class DismissReason { USER_CANCEL, SILENCE_EMPTY, SYSTEM_HIDE, ERROR }
```

### 2.3 Dictation & Engine States (Two Parallel Regions)

Separating **engine warmth** from **session lifecycle** eliminates invalid combinations (for example, a power-button trigger arriving while a model is still finishing pre-warm).

```kotlin
sealed interface EngineState {
    data object Cold : EngineState
    data class Warming(val modelId: ModelId) : EngineState
    data class Prewarmed(val modelId: ModelId, val kind: EngineKind) : EngineState
    data class Failed(val modelId: ModelId, val reason: String) : EngineState
}

sealed interface DictationState {
    data object Idle : DictationState
    data class Armed(val trigger: TriggerSource, val armedAtMs: Long) : DictationState
    data class Listening(
        val trigger: TriggerSource,
        val startedAtMs: Long,
        val transcript: StreamingTranscript,
        val silence: SilenceCountdown,
    ) : DictationState
    data class Finalizing(
        val transcript: StreamingTranscript,
        val reason: FlushReason,
    ) : DictationState
    data class Injecting(
        val text: String,
        val preferredMode: DeliveryMode = DeliveryMode.ACCESSIBILITY_NODE,
    ) : DictationState
    data class Settling(
        val mode: DeliveryMode,
        val message: String?,
        val dismissAtMs: Long,
    ) : DictationState
}

data class DictationMachineState(
    val engine: EngineState = EngineState.Cold,
    val session: DictationState = DictationState.Idle,
)
```

Note: `AudioMeter` is intentionally kept on its own high-frequency `StateFlow<AudioMeter>` (60 Hz) so the dot-wave border animates smoothly without forcing the session reducer or transcript list to recompose every 16 ms.

### 2.4 Events & Reducer Contract

```kotlin
sealed interface DictationEvent {
    // Engine lifecycle
    data class EngineWarmStarted(val modelId: ModelId) : DictationEvent
    data class EngineReady(val modelId: ModelId, val kind: EngineKind) : DictationEvent
    data class EngineFailed(val modelId: ModelId, val reason: String) : DictationEvent
    data object EngineEvicted : DictationEvent

    // Session lifecycle
    data class Triggered(val source: TriggerSource, val nowMs: Long) : DictationEvent
    data class CaptureReady(val nowMs: Long) : DictationEvent
    data class PartialTranscript(val text: String, val nowMs: Long) : DictationEvent
    data class SpeechActivity(val active: Boolean, val nowMs: Long) : DictationEvent
    data class SilenceTick(val nowMs: Long) : DictationEvent
    data object SendPressed : DictationEvent
    data object CancelPressed : DictationEvent
    data object SystemDismissed : DictationEvent
    data class FinalTranscriptReady(val text: String) : DictationEvent
    data class DeliveryFinished(val mode: DeliveryMode, val message: String?, val nowMs: Long) : DictationEvent
    data class SettleElapsed(val nowMs: Long) : DictationEvent
}

sealed interface DictationEffect {
    data object StartAudioRingBuffer : DictationEffect
    data object StopAudioCapture : DictationEffect
    data object EnsureEngineWarm : DictationEffect
    data class BeginAsrStream(val drainBufferedAudio: Boolean) : DictationEffect
    data object FinalizeAsrStream : DictationEffect
    data class DeliverText(val text: String) : DictationEffect
    data object ResetAsrStream : DictationEffect
    data object ShowOverlay : DictationEffect
    data object HideOverlay : DictationEffect
    data class ScheduleSettleDismiss(val delayMs: Long) : DictationEffect
}

data class ReduceResult(
    val state: DictationMachineState,
    val effects: List<DictationEffect>,
)
```

---

## 3. Statechart

```mermaid
stateDiagram-v2
    direction LR

    state "Engine Warmth (Background)" as Engine {
        [*] --> Cold
        Cold --> Warming : EnsureEngineWarm
        Warming --> Prewarmed : EngineReady
        Warming --> EngineFailed : EngineFailed
        Prewarmed --> Cold : TrimMemory / ModelChanged
        EngineFailed --> Warming : Retry / ModelChanged
    }

    state "Dictation Session (Foreground)" as Session {
        [*] --> Idle
        Idle --> Armed : Triggered (power long-press / assist / test)\n[StartAudioRingBuffer at t=0, ShowOverlay]
        Armed --> Listening : CaptureReady & EngineReady\n[BeginAsrStream(drainBufferedAudio=true)]
        Armed --> Idle : CancelPressed / SystemDismissed\n[StopAudioCapture, HideOverlay]
        Listening --> Listening : PartialTranscript / SpeechActivity\n[reset silence timer]
        Listening --> Finalizing : SendPressed\n[FinalizeAsrStream]
        Listening --> Finalizing : SilenceTick >= 5000ms (with text)\n[FinalizeAsrStream]
        Listening --> Idle : SilenceTick >= 6000ms (empty)\n[StopAudioCapture, ResetAsrStream, HideOverlay]
        Listening --> Idle : CancelPressed / SystemDismissed\n[StopAudioCapture, ResetAsrStream, HideOverlay]
        Finalizing --> Injecting : FinalTranscriptReady (non-empty)\n[DeliverText]
        Finalizing --> Idle : FinalTranscriptReady (empty)\n[HideOverlay]
        Injecting --> Settling : DeliveryFinished\n[ScheduleSettleDismiss(450ms)]
        Settling --> Idle : SettleElapsed\n[HideOverlay]
    }
```

### Invariants Verified by Unit Tests

1. **No lost trigger audio:** Every `Triggered` transition from `Idle` emits `StartAudioRingBuffer` before `BeginAsrStream`. Even if `Engine` is still `Warming`, the app stays in `Armed` and buffers up to 5 s (80,000 samples @ 16 kHz) in `FloatRingBuffer`; once `EngineReady` arrives, buffered samples drain into ASR in chronological order.
2. **Never inject empty text:** `SilenceTick` when `transcript.isEmpty` and no speech occurred dismisses to `Idle` without calling `DeliverText`. `FinalTranscriptReady("")` also exits to `Idle`.
3. **Single active session:** `Triggered` while already in `Armed`/`Listening`/`Finalizing`/`Injecting` is a no-op (prevents double overlays on rapid power-button presses).
4. **Silence timer gated on speech:** `SilenceCountdown.armed` becomes `true` only after at least one speech activity frame or non-empty partial transcript. Any new speech or new text resets `elapsedSilenceMs` to `0`.
5. **Clean teardown on cancel:** `CancelPressed` or `SystemDismissed` from `Armed`/`Listening` always emits `StopAudioCapture`, `ResetAsrStream`, and `HideOverlay`.
6. **Engine failure never traps the overlay:** If `EngineFailed` fires while in `Armed`, the coordinator shows a brief error message in `Settling` and returns cleanly to `Idle` (or opens the Models screen prompt when tapped).

---

## 4. Concurrency & Thread Ownership

| Component | Thread / Dispatcher | Owned Mutable State | Notes |
|-----------|---------------------|---------------------|-------|
| `AudioCaptureController` | Dedicated `audio-capture` thread (`THREAD_PRIORITY_URGENT_AUDIO`) | `AudioRecord`, `FloatRingBuffer` (320 KB SPSC), adaptive EMA noise floor | Never allocates in loop, never touches Binder/disk/UI. Publishes `AudioMeter` via conflated `MutableStateFlow` (~60 Hz). |
| `AsrEngineHost` | `Dispatchers.Default.limitedParallelism(1)` | `sherpa-onnx` native recognizer & stream pointers | Strict single-thread confinement: load, unload, decode, finalize, and reset are serialized. Eliminates JNI races/use-after-free. |
| `DictationCoordinator` | `Dispatchers.Main.immediate` (serialized actor) | `DictationMachineState` | Sole owner of transitions and the 100 ms `SilenceTick` loop. All external callbacks post `DictationEvent`. |
| `OverlayWindowController` | Main thread | `VoiceInteractionSession` / `WindowManager` view | Pure renderer over `StateFlow<OverlayUiState>` and `StateFlow<AudioMeter>`. |
| `TextDeliveryEngine` | Main / Accessibility Binder thread | None (stateless call + optional clipboard restore coroutine) | Restores previous clipboard item after 250 ms if clipboard fallback was used. |
| `ModelRepository` | `Dispatchers.IO` | HTTP cache, `.part` downloads, SAF temp files | Atomic rename on download completion so half-written models can never become active. |

---

## 5. On-Device ASR Runtime & Audio Pipeline

### 5.1 Library Integration (`sherpa-onnx` v2.0.4)

- **Artifact:** `https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar` (55.4 MB, SHA-256 `1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc`; not published on Maven Central, JitPack returns 401).
- **Build setup (wired in scaffold):** Gradle `downloadSherpaOnnx` task (`preBuild.dependsOn(downloadSherpaOnnx)`) fetches the AAR into gitignored `app/libs/sherpa-onnx-2.0.4.aar` with SHA-256 verification and consumes it via `implementation(files("libs/sherpa-onnx-2.0.4.aar"))`.
- **ABI note:** The AAR bundles `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64` prebuilt `.so` libraries (no NDK required; universal debug APK is ~153 MB). Release packaging should enable ABI splits (`arm64-v8a` primary APK) to cut APK size by ~4×.
- **Optional static-link alternative:** `sherpa-onnx-static-link-onnxruntime-2.0.4.aar` (40.1 MB).
- **Supported Kotlin API classes verified in v2.0.4:**
  - `OnlineRecognizer` + `OnlineTransducerModelConfig` (true streaming Zipformer)
  - `OfflineRecognizer` + `OfflineCohereTranscribeModelConfig(encoder, decoder, language, usePunct=true, useItn=true)`
  - `OfflineRecognizer` + `OfflineMoonshineModelConfig`
  - `OfflineRecognizer` + `OfflineSenseVoiceModelConfig`
  - `OfflineRecognizer` + `OfflineWhisperModelConfig`
  - `OfflineRecognizer` + `OfflineTransducerModelConfig` (Parakeet TDT)

### 5.2 Real-Time Incremental Windowed Decoding & Prefix Stabilization

Because the default model (**Cohere Transcribe 2.0 Nano**) runs on `sherpa-onnx` `OfflineRecognizer`, it MUST still feel like live real-time dictation — never "wait until stop to see any text":

- **Online models (`ONLINE_TRANSDUCER`):** Feed 80 ms PCM chunks (`1,280` samples @ 16 kHz) directly into `OnlineStream.acceptWaveform()`, call `recognizer.decode(stream)`, emit `recognizer.getResult(stream).text`. Typical latency: `<150 ms` per word.
- **Offline models (`OFFLINE_*`, including Cohere 2.0 Nano):** Keep the active utterance in a growing float buffer (soft segment cap 25 s) and run **real-time incremental windowed decoding every `350–500 ms`** while speech is active (whenever new speech audio has arrived since the last pass, skipping redundant decodes on silence). Use **prefix stabilization** (agreement across consecutive passes / LocalAgreement-style LCP) to split output into:
  - **Committed words** (stable IDs, locked `enteredAtMs`, zero flicker on re-decode)
  - **Live partial tail** (newly arrived or still-settling words animating in smoothly)
  - On `FinalizeAsrStream` (manual Send or 5s silence), run one final flush pass over the complete utterance so punctuation/ITN are finalized cleanly.
- **Token Fade-In Diffing (`StreamingTranscriptDiff`):** Pure function comparing the previous `committed + partial` tokens with the incoming decoded text (longest common prefix). Matching committed tokens keep their original IDs and `enteredAtMs`; newly promoted or trailing suffix tokens animate in smoothly (`180 ms` alpha + upward drift) without flickering already-displayed text.

### 5.3 Adaptive RMS Silence Detection (5s Auto-Send)

- Audio sampled at `16,000 Hz`, `CHANNEL_IN_MONO`, `ENCODING_PCM_16BIT`, normalized to `-1f..1f`.
- Frame RMS computed per 20 ms window (`320` samples), converted to dBFS: `db = 20 * log10(max(rms, 1e-5))`.
- EMA noise floor initializes to `-52 dBFS` and adapts slowly (`alpha = 0.02`) only during non-speech frames (clamped `-68..-30 dBFS`).
- Speech gate with hysteresis:
  - Enter speech: `db >= max(-42 dBFS, noiseFloor + 10 dB)`
  - Leave speech: `db < max(-46 dBFS, noiseFloor + 6 dB)` for `>= 250 ms`
- `audioMeter.rmsNormalized` maps `[-55 dBFS, -10 dBFS]` linearly to `[0f, 1f]`, smoothed with fast attack (`0.55`) and gentle decay (`0.14`) so the blue dot-wave border reacts crisply to voice onset and settles smoothly on pauses.
- Receiving new recognized words also resets `SilenceCountdown.elapsedSilenceMs` to `0`.
- Auto-send fires at **`5,000 ms`** continuous silence once speech/text has occurred; silent no-input sessions auto-dismiss at **`6,000 ms`**.

### 5.4 APK Bundling Strategy

Controlled via Gradle property `-PbundleDefaultModel=true|false` (so CI/GitHub Releases can publish both builds from one source tree):

| Variant | Bundled Model | Approx. APK Size | First-Launch Experience |
|---------|---------------|------------------|-------------------------|
| `lite` (`bundleDefaultModel=false`, **default GitHub release APK**) | None | ~22–30 MB (`arm64-v8a` split) | Thin installable APK + prominent **1-tap download of Cohere Transcribe 2.0 Nano int4** (457.7 MB) |
| `full` (`bundleDefaultModel=true`, optional self-contained build) | `Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4` (457.7 MB) | ~485 MB (`arm64-v8a` split) | Instant zero-download Cohere 2.0 Nano dictation after granting permissions |

On first launch of `full`, `ModelStore` copies `assets/models/cohere-nano-int4/*` to `filesDir/models/cohere-nano-int4/` once (atomic marker file `.ready`) so `sherpa-onnx` loads directly from filesystem paths.

---

## 6. Hugging Face Hub & Local Model Import (`org.openwhisperflow.app.models`)

### 6.1 Curated Catalog (0 API Calls on First Launch)

Bundled at `app/src/main/assets/catalog.json`:

| ID | Repo ID | Engine | Quant | Size | License | Role |
|----|---------|--------|-------|------|---------|------|
| `cohere-nano-int4` | `Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4` | Offline Cohere | int4 | 457.7 MB | Apache-2.0 | **Default recommended** (14 langs, optional `-PbundleDefaultModel=true` bundle) |
| `cohere-nano-int8-official` | `csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8` | Offline Cohere | int8 | 910.5 MB | Apache-2.0 | Official k2-fsa Cohere 2.0 Nano (flagship accuracy) |
| `zipformer-en-20m` | `csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17` | Online Transducer | int8 | 41.6 MB | Apache-2.0 | Compact optional streaming EN |
| `zipformer-en-2023-06` | `csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26` | Online Transducer | int8 | 69.3 MB | Apache-2.0 | Higher-accuracy streaming EN |
| `moonshine-tiny-en` | `csukuangfj/sherpa-onnx-moonshine-tiny-en-int8` | Offline Moonshine | int8 | 119.0 MB | MIT | Fast compact EN |
| `sensevoice-multi` | `csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17` | Offline SenseVoice | int8 | 228.2 MB | Apache-2.0 | Fast CJK + EN with punct/ITN |
| `parakeet-tdt-0.6b-v3` | `csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8` | Offline Parakeet | int8 | 641.3 MB | CC-BY-4.0 | High-accuracy EN/EU |
| `whisper-tiny-en` | `csukuangfj/sherpa-onnx-whisper-tiny.en` | Offline Whisper | int8 | 98.0 MB | MIT | Compact Whisper EN fallback |

(Also includes `Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int8` at 494.0 MB as an alternate Cohere quant option.)

### 6.2 Rate-Limit-Safe HF Hub Client

Live-verified HF Hub limits (2026-12-20): API bucket `500 req / 5 min` anonymous (`1,000 / 5 min` with free `HF_TOKEN`); resolver downloads `3,000 / 5 min` anonymous (`5,000 / 5 min` with token).

1. **Zero-call start:** Curated tab reads solely from `assets/catalog.json`.
2. **Scoped Browse query:** `GET https://huggingface.co/api/models?pipeline_tag=automatic-speech-recognition&filter=onnx&sort=downloads&direction=-1&limit=20` (and optional `&search=...`), debounced `400 ms`, paginating only via `Link: rel="next"` cursor on user scroll.
3. **ETag + TTL local cache:** Store JSON body + `ETag` + timestamp per URL hash in `cacheDir/hf_cache/`. Skip network entirely within `15 min` TTL; after TTL send `If-None-Match` and reuse cached body on `304 Not Modified`.
4. **429 Backoff:** Parse `Retry-After` and `ratelimit: "api";r=<rem>;t=<resetSec>`. On `429`, freeze API calls until reset timestamp, serve stale cached results if available, and display a quiet inline status pill (`Rate limit reached — retrying in 42s · showing cached results`).
5. **Optional `HF_TOKEN`:** Stored via Android Keystore / EncryptedSharedPreferences; sent as `Authorization: Bearer <token>` to double quota and support gated repos.
6. **Resumable downloads:** Fetch files from `/resolve/main/<path>` using `Range: bytes=<existing>-` into `<target>.part`, track speed/progress, verify expected byte count, and atomically rename into `filesDir/models/<id>/`.

### 6.3 Local User Model Import (SAF)

Users can import models downloaded manually from Hugging Face via Android Storage Access Framework (`OpenDocumentTree` folder picker or `OpenMultipleDocuments` file picker).

`ModelManifestInspector` validates files and auto-detects:
- **Architecture:**
  - `tokens.txt` + `encoder*.onnx` + `decoder*.onnx` + `joiner*.onnx` (with `streaming`/online hint or user toggle) → `ONLINE_TRANSDUCER`
  - `tokens.txt` + `cohere-encoder*.onnx` / `encoder*.onnx` (+ `.onnx.data`) + `cohere-decoder*.onnx` / `decoder*.onnx` (name/metadata contains `cohere`) → `OFFLINE_COHERE`
  - `tokens.txt` + `preprocess*.onnx` + `encode*.onnx` + `uncached_decode*.onnx` + `cached_decode*.onnx` → `OFFLINE_MOONSHINE`
  - `tokens.txt` + `model*.onnx` (name contains `sense`) → `OFFLINE_SENSE_VOICE`
  - `tokens.txt` + `encoder*.onnx` + `decoder*.onnx` (name contains `whisper` or generic seq2seq) → `OFFLINE_WHISPER`
  - `tokens.txt` + `encoder*.onnx` + `decoder*.onnx` + `joiner*.onnx` (name contains `parakeet`/`nemo`) → `OFFLINE_PARAKEET`
- **Quantization badge:** inferred from filenames (`int4`/`q4`, `int8`/`q8`, `fp16`/`f16`, `fp32`, else `UNKNOWN`).
- **Unsupported formats:** If a user picks `.gguf` (or `.pth`/`.safetensors` without ONNX graphs), fail cleanly before copying large files and show a concise message explaining what files `sherpa-onnx` expects.
- **Ambiguous encoder+decoder+joiner:** Show a compact 1-line selector ("Streaming Zipformer" vs "Offline Parakeet") only when filename heuristics cannot distinguish them.

---

## 7. System Integration & Real Text Delivery (`org.openwhisperflow.app.system`)

### 7.1 Digital Assistant Trigger (Zero Overlay Permission Needed)

- `DictationAssistantService : VoiceInteractionService`
  - Declared with `BIND_VOICE_INTERACTION` and `res/xml/voice_interaction_service.xml` pointing to `DictationVoiceSessionService`.
  - On `onReady()`: starts background `AsrEngineHost.prewarm(activeModel)` so power-button press has zero cold-start penalty.
  - On `onTrimMemory(TRIM_MEMORY_RUNNING_CRITICAL)`: releases native recognizer to `EngineState.Cold`; re-warms automatically on next session.
- `DictationVoiceSessionService : VoiceInteractionSessionService`
  - Creates `DictationVoiceSession` whose `onCreateContentView()` hosts our Compose `DictationOverlayContent` directly inside Android's transparent `TYPE_VOICE_INTERACTION` session window (`FLAG_LAYOUT_IN_SCREEN`, edge-to-edge, transparent background, status/nav bars translucent).
  - `onShow(args, showFlags)` emits `DictationEvent.Triggered(TriggerSource.VOICE_ASSISTANT)`.
  - `onHide()` emits `DictationEvent.SystemDismissed`.
  - User selects Open WhisperFlow under **Settings → Apps → Default apps → Digital assistant app**; long-pressing the power button then invokes Open WhisperFlow directly over whatever app is open.

### 7.2 Fallback Trigger (`ACTION_ASSIST` + In-App Test)

- `AssistFallbackActivity` (transparent, `excludeFromRecents`, `launchMode="singleInstance"`, handles `android.intent.action.ASSIST`) for devices/launchers that fire the legacy assist intent.
- In-app **"Test overlay"** button on `HomeStatusScreen` launches the exact same `DictationOverlayContent` inside a transparent activity window so users (and automated screenshot tests) can experience the full overlay even before changing their default assistant.

### 7.3 Real Text Injection (`WhisperFlowAccessibilityService` + `TextDeliveryEngine`)

1. `WhisperFlowAccessibilityService` exposes a weak/atomic reference to the active `AccessibilityService` instance (scoped purely to `TYPE_VIEW_FOCUSED` / `TYPE_WINDOW_STATE_CHANGED` — minimal event surface, no background screen scraping!).
2. On `DeliverText(text)`:
   - Look up `rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)`.
   - If not found, perform one bounded BFS (max depth 16, max nodes 120) for an `isEditable && isFocused` node (covers WebViews / Compose containers).
   - **If an editable node is found:**
     - Compute updated string inserting `text` at `textSelectionStart..textSelectionEnd` (adding a single leading space only when preceding char is non-whitespace and node is non-empty).
     - Try `ACTION_SET_TEXT` + `ACTION_SET_SELECTION` to place caret right after injected text.
     - If `ACTION_SET_TEXT` returns `false`, fall back to writing `text` to `ClipboardManager` → `ACTION_PASTE`, restoring the prior plain-text clipboard clip after `250 ms`.
     - Return `DeliveryMode.ACCESSIBILITY_NODE`.
   - **If no editable node is focused (or AccessibilityService is disabled):**
     - Copy `text` to `ClipboardManager`.
     - Return `DeliveryMode.CLIPBOARD_FALLBACK` with short message (`"Copied — paste anywhere"` or `"Copied · enable Accessibility for direct paste"`).

---

## 8. Package Boundaries & Phase 2 Parallel Worker Split

Single Gradle module (`:app`, namespace `org.openwhisperflow.app`) keeps Android build time fast while enforcing strict package ownership so Phase 2 workers run in parallel with **zero file collisions**:

| Phase 2 Worker | Owned Paths (Exclusive Write Access) | Contract / Imports |
|----------------|--------------------------------------|--------------------|
| `core-domain` | `app/src/main/java/org/openwhisperflow/app/core/**`<br>`app/src/test/java/org/openwhisperflow/app/core/**` | Pure Kotlin + Coroutines only. Defines `ModelSpec`, `EngineState`, `DictationState`, `DictationEvent`, `DictationEffect`, `DictationReducer`, `StreamingTranscriptDiff`, `SilenceTracker`, `FloatRingBuffer`. |
| `asr-engine` | `app/src/main/java/org/openwhisperflow/app/asr/**`<br>`app/src/test/java/org/openwhisperflow/app/asr/**` | Uses `core`, `sherpa-onnx` AAR. Implements `AsrEngine`, `SherpaOnlineEngine`, `SherpaOfflineEngine`, `AsrEngineHost`, `AudioCaptureController`, `AdaptiveVad`, `ModelManifestInspector`. |
| `model-hub` | `app/src/main/java/org/openwhisperflow/app/models/**`<br>`app/src/main/assets/catalog.json`<br>`app/src/test/java/org/openwhisperflow/app/models/**` | Uses `core`, OkHttp (or `HttpURLConnection`), `kotlinx.serialization`. Implements `BundledCatalogLoader`, `HuggingFaceClient`, `ModelDownloader`, `ModelImporter`, `ModelStore`, `TokenStore`. |
| `system-integration` | `app/src/main/java/org/openwhisperflow/app/system/**`<br>`app/src/main/AndroidManifest.xml`<br>`app/src/main/res/xml/**`<br>`app/src/test/java/org/openwhisperflow/app/system/**` | Uses `core`, `asr`, `models`, overlay renderer interface. Implements `DictationCoordinator`, `DictationAssistantService`, `DictationVoiceSessionService`, `DictationVoiceSession`, `AssistFallbackActivity`, `WhisperFlowAccessibilityService`, `TextDeliveryEngine`, `PermissionStatusProvider`. |
| `ui-theme-app` | `app/src/main/java/org/openwhisperflow/app/MainActivity.kt`<br>`app/src/main/java/org/openwhisperflow/app/ui/theme/**`<br>`app/src/main/java/org/openwhisperflow/app/ui/app/**`<br>`app/src/test/java/org/openwhisperflow/app/ui/app/**` | Uses `core`, `models`, `system` interfaces. Implements Notion/obsidianui.dev tokens, `HomeStatusScreen`, `ModelsScreen`, HF Browse tab, Import flow, Test Overlay launcher. |
| `ui-overlay` | `app/src/main/java/org/openwhisperflow/app/ui/overlay/**`<br>`app/src/test/java/org/openwhisperflow/app/ui/overlay/**` | Uses `core` (`OverlayUiState`, `AudioMeter`, `StreamingTranscript`, `SilenceCountdown`). Implements `DictationOverlayContent`, `BlueDotWaveBorder`, `BottomStreamingTranscript`, `OverlaySendBar`. |

**Pre-Phase-2 build note:** The scaffold (`env-setup`, commit `3982156`) uses Gradle `8.11.1`, AGP `8.9.1`, Kotlin `2.1.20`, Compose BOM `2025.03.01`, `compileSdk`/`targetSdk 35`, `minSdk 26`. Phase 2 should add `kotlinx-coroutines-android`, `kotlinx-serialization-json`, and `androidx-security-crypto` (or Android Keystore wrapper) once upfront before fanning out, or avoid touching `app/build.gradle.kts` from multiple workers simultaneously.

**Sequencing:**
1. Phase 1 complete: `env-setup` (toolchain + Gradle scaffold + `sherpa-onnx` AAR slot + screenshot runner), `researcher` (done), `architect` (these docs).
2. Phase 2a: `core-domain` lands first (tiny, fast — ~10 min, unblocks exact imports) while `ui-overlay` & `ui-theme-app` can start simultaneously once `core` contracts are written (or against the exact signatures in §2).
3. Phase 2b (full parallel): `asr-engine`, `model-hub`, `system-integration`, `ui-theme-app`, `ui-overlay` execute in parallel with zero overlapping files.
4. Phase 3: Integration wiring check (`Application` DI container + `./gradlew assembleDebug testDebugUnitTest`), followed by `verifier` running headless Compose screenshot renders, inspecting every PNG visually, and verifying all checks in [ACCEPTANCE.md](file:///home/shixu/.gemini/antigravity/scratch/whisperflow-android/docs/ACCEPTANCE.md).
