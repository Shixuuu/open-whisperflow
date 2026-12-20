# Open WhisperFlow — Empirical Acceptance Criteria

Every check below must be proven with real execution artifacts (command output, test logs, rendered PNGs inspected visually, or APK inspection) — never "should work" or "it compiles".

---

## 1. Premise & Model Integrity

| ID | Criterion | Verification Method |
|----|-----------|---------------------|
| M1 | `coqui/XTTS-v2` is **not** referenced as an ASR/dictation model anywhere in app code, `catalog.json`, or UI. | `grep -ri "xtts" app/src/` returns zero matches (only flagged in `docs/`). |
| M2 | Curated catalog (`app/src/main/assets/catalog.json`) sets **Cohere Transcribe 2.0 Nano int4** (`Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4`, 457.7 MB) as the **default recommended** model, includes official k2-fsa `csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8` (910.5 MB), plus Zipformer, Moonshine, SenseVoice, Parakeet, and Whisper. | Unit test parses `catalog.json`, asserts Cohere 2.0 Nano int4 is marked `default`/`recommended`, and validates all repo IDs, non-empty `files`, positive byte counts, and `engineKind`. |
| M3 | Thin standard GitHub release APK builds cleanly with default `bundleDefaultModel=false` (1-tap Cohere 2.0 Nano download on first launch), and optional `-PbundleDefaultModel=true` bundles **Cohere Transcribe 2.0 Nano int4** into `app/src/main/assets/models/cohere-nano-int4/`. | Inspect APK zip entries (`unzip -l`) confirming thin default APK excludes large model blobs, and verify `bundleDefaultModel=true` Gradle task targets `Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4`. |
| M4 | HF Hub browser avoids rate limits: 0 API calls on Curated tab; Browse uses `pipeline_tag=automatic-speech-recognition&filter=onnx`, `ETag` + `If-None-Match` (`304 Not Modified`), 15 min TTL, 400 ms search debounce, cursor pagination, and `429 Retry-After` backoff with stale cache fallback. | Unit tests with fake HTTP server / MockWebServer verify: (a) 2nd request sends `If-None-Match` and serves cache on `304`, (b) `429` with `Retry-After` halts follow-up calls and returns stale cached payload + retry-in notice, (c) optional `HF_TOKEN` attaches `Authorization: Bearer`. |
| M5 | Local user model import detects ONNX architecture + quantization (`int4`/`int8`/`fp16`/`fp32`) and rejects `.gguf`/`.pth` cleanly with actionable message before copying. | Unit tests for `ModelManifestInspector` covering Zipformer, Cohere 2.0 Nano, Moonshine, SenseVoice, Whisper, Parakeet, `.gguf` rejection, and missing `tokens.txt` rejection. |
| M6 | Resumable download uses HTTP `Range` into `.part` file and atomically renames only when complete. | Unit test simulates partial stream interruption + retry with `Range: bytes=N-`, asserts completed file hash matches and partial `.part` never registers as `Ready`. |

---

## 2. Core State Machine & Zero Cold Start

| ID | Criterion | Verification Method |
|----|-----------|---------------------|
| S1 | All dictation states (`Idle`, `Armed`, `Listening`, `Finalizing`, `Injecting`, `Settling`) and engine states (`Cold`, `Warming`, `Prewarmed`, `Failed`) live in sealed Kotlin types reduced purely by `DictationReducer` with zero scattered booleans. | Unit test coverage of every transition & guard in `DictationReducerTest`. |
| S2 | Triggering dictation while `EngineState` is `Warming` emits `StartAudioRingBuffer` immediately at `t=0`, buffers PCM in `FloatRingBuffer`, and emits `BeginAsrStream(drainBufferedAudio=true)` once `EngineReady` arrives (zero lost opening words). | Unit test verifies ring buffer FIFO ordering, wrap-around capacity (80,000 samples / 5 s @ 16 kHz), and state transition sequence. |
| S3 | Duplicate `Triggered` events during an active session are ignored (no double overlay). | Unit test in `DictationReducerTest`. |
| S4 | Adaptive RMS VAD detects speech cleanly above noise floor with hysteresis, resets the 5 s silence countdown on speech or new transcript words, auto-sends at `5,000 ms` silence when transcript is non-empty, and auto-dismisses at `6,000 ms` without injecting when empty. | Unit tests for `AdaptiveVad` and `SilenceTracker` / `DictationReducerTest`. |
| S5 | Real-time incremental windowed decoding (`OfflineRecognizer` / Cohere 2.0 Nano) emits committed + live partial words every **`350–500 ms`** during active speech (plus final flush on Send / 5s silence) with **prefix stabilization** so committed words keep stable IDs and `enteredAtMs` (zero flicker while streaming). | Unit tests using fake incremental `OfflineRecognizer` + virtual clock assert periodic 350–500 ms partial emissions, silence decode skipping, prefix commitment/stabilization across consecutive passes, and final flush output. |

---

## 3. System Integration & Real Text Delivery

| ID | Criterion | Verification Method |
|----|-----------|---------------------|
| I1 | `AndroidManifest.xml` properly declares `VoiceInteractionService` (with `BIND_VOICE_INTERACTION` + `res/xml/voice_interaction_service.xml`), `VoiceInteractionSessionService`, `ACTION_ASSIST` fallback activity, and `AccessibilityService` (with `BIND_ACCESSIBILITY_SERVICE` + `res/xml/accessibility_service_config.xml`). | Automated XML / manifest assertion + `aapt2 dump badging` / `apkanalyzer` verification on built APK. |
| I2 | `TextDeliveryEngine` injects at cursor via `ACTION_SET_TEXT` when supported, falls back to `ClipboardManager` + `ACTION_PASTE` (with clipboard restore) when `ACTION_SET_TEXT` returns `false`, and copies to clipboard with fallback message when no editable node is focused or Accessibility is off. | Unit tests with faked node/clipboard adapters covering all 3 delivery paths + leading space insertion. |
| I3 | `AsrEngineHost` confines all native `sherpa-onnx` calls to a single thread (`limitedParallelism(1)`), supports `prewarm()`, and cleanly handles `TRIM_MEMORY_RUNNING_CRITICAL`. | Code review + concurrency unit test verifying serialized execution of load/decode/finalize/evict with fake `AsrEngine`. |

---

## 4. Visual & UI Acceptance (Inspected Real Screenshots)

Headless Compose screenshot renders must be generated and **visually inspected as PNGs** for EVERY state below:

| ID | Render | Must Visually Confirm |
|----|--------|-----------------------|
| V1 | `HomeStatusScreen` (Light & Dark) | Notion/obsidianui.dev aesthetic: quiet neutral canvas, `1dp` hairline borders, zero clutter, active model card, `Test dictation overlay` pill, 3-row setup checklist. Clean spacing and readable typography. |
| V2 | `ModelsScreen` — Curated tab (Light & Dark) | Bundled/active model clearly marked; Cohere Transcribe 2.0 Nano highlighted as recommended 1-tap download with quant/size/lang badges; zero overlapping badges or clipped text. |
| V3 | `ModelsScreen` — Hugging Face Browse tab (including rate-limit notice & download progress bar) | Minimal search bar, subtle cached/rate-limit status pill, crisp hairline model rows, thin download progress bar. |
| V4 | **Overlay — Active Listening (drawn over a simulated realistic phone app background — e.g. messaging chat)** | **#1 CRITERION:** Underlying app clearly visible (no dimmed modal card!). Blue dot-matrix wave border glows cleanly around **all 4 rounded screen edges** (`#1D4ED8` -> `#93C5FD`). Text anchored at the **BOTTOM** (NOT center) with crisp shadow readability and minimal Send pill + Cancel button. |
| V5 | **Overlay — High Amplitude Speech Burst** | Border dot-wave visibly expands inward with brighter crests (`#60A5FA`/`#93C5FD`) compared to idle/low-RMS state. |
| V6 | **Overlay — 5s Silence Auto-Send Countdown** | After `1s` silence, subtle `#93C5FD` countdown arc/timer clearly appears around/on the Send pill (`3s` remaining state) without cluttering the screen. |
| V7 | **Overlay — Idle/Empty Listening** | Gentle low-amplitude blue dot wave border + quiet bottom `"Listening…"` hint; no giant mic icon blocking the center of the screen. |

---

## 5. Build, Packaging & GitHub Release Readiness

| ID | Criterion | Verification Method |
|----|-----------|---------------------|
| B1 | `./gradlew assembleDebug` exits `0` and outputs installable APK at `app/build/outputs/apk/debug/app-debug.apk`. | Run command and check file size + `sha256sum` + `aapt2 dump badging`. |
| B2 | `./gradlew testDebugUnitTest` exits `0` with all unit tests passing. | Run command and verify summary XML reports (`0 failures`, `0 errors`). |
| B3 | `sherpa-onnx` native `.so` libraries (`libsherpa-onnx-jni.so`, `libonnxruntime.so`) are packaged inside the built APK for `arm64-v8a`. | `unzip -l app/build/outputs/apk/debug/app-debug.apk | grep '\.so$'` confirms native libs present. |
| B4 | Open-source hygiene: valid `LICENSE` (Apache-2.0 or MIT), concise unslopped `README.md` (premise note on real ASR models, exact install + Digital Assistant setup steps, build instructions, screenshot preview), `.gitignore` excludes `local.properties` / build outputs / secrets. | Inspect repo root + `git status`. |
| B5 | No hardcoded secrets, API tokens, or absolute user-machine paths in tracked source files. | `git grep` check across repo. |

---

## 6. Environment & Verified Runner Commands

Verified by `@env-setup` (commit `3982156`):
- `JAVA_HOME`: `/home/shixu/.local/jdk-17` (Temurin `17.0.21.1+2`)
- `ANDROID_HOME`: `/home/shixu/.local/android-sdk` (`platform-tools`, `platforms;android-34`, `platforms;android-35`, `build-tools;34.0.0`, `build-tools;35.0.0`; `local.properties` written and gitignored)
- Build stack: Gradle `8.11.1`, AGP `8.9.1`, Kotlin `2.1.20`, Compose BOM `2025.03.01`, `compileSdk`/`targetSdk 35`, `minSdk 26`, namespace `org.openwhisperflow.app`
- Runtime AAR: `downloadSherpaOnnx` task fetches `sherpa-onnx-2.0.4.aar` (SHA-256 `1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc`) into `app/libs/` (gitignored)
- Headless screenshot runner: `Roborazzi 1.43.1` + `Robolectric 4.14.1` (`@GraphicsMode(NATIVE)`, `sdk = [35]`, `Pixel7`, `robolectric.pixelCopyRenderMode=hardware`)
  - Record & inspect PNGs: `JAVA_HOME=/home/shixu/.local/jdk-17 ANDROID_HOME=/home/shixu/.local/android-sdk ./gradlew recordRoborazziDebug --no-daemon`
  - Output directory: `app/build/outputs/roborazzi/*.png` (for transparent overlay states, composite over a realistic mock app background inside the test harness so alpha transparency and bottom readability scrim are empirically verified)
- Build & unit test command: `JAVA_HOME=/home/shixu/.local/jdk-17 ANDROID_HOME=/home/shixu/.local/android-sdk ./gradlew downloadSherpaOnnx assembleDebug testDebugUnitTest --no-daemon`
- KVM availability: `/dev/kvm` accessible (`crw-rw-rw-`) if Android emulator verification is needed later.
