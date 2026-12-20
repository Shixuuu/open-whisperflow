# Open WhisperFlow

Open WhisperFlow is a native Android dictation app written in Kotlin and Jetpack Compose. It runs local speech-to-text models on the device through `sherpa-onnx` 2.0.4 and keeps audio off remote servers.

## What it does

- Uses **Cohere Transcribe 2.0 Nano int4** (`Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4`, 457.7 MB, Apache 2.0, 14 languages) as the default recommended model, with one-tap download on first launch. Also lists official `csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8` (910.5 MB), streaming Zipformer, Moonshine, SenseVoice, Parakeet, and Whisper in `app/src/main/assets/catalog.json`.
- Browses Hugging Face ASR models without hitting rate limits. The curated tab makes zero network calls. The browse tab sends `If-None-Match` with cached ETags, applies a 15-minute TTL, debounces search by 400 ms, follows cursor pagination, and backs off cleanly on HTTP 429 responses using `Retry-After`.
- Imports user-downloaded ONNX model folders or files through the Android Storage Access Framework, detects architecture and quantization (`int4`, `int8`, `fp16`, `fp32`), and rejects unsupported `.gguf` and `.pth` files before copying.
- Triggers from the system power button as the default Digital Assistant (`VoiceInteractionService` and `VoiceInteractionSessionService`), with an `ACTION_ASSIST` fallback activity and an in-app test overlay launcher.
- Renders a transparent overlay directly over the active app with a smooth Google Assistant-style liquid blue aurora gradient wave (`#1D4ED8` to `#93C5FD`) and delicate drifting micro-particles reacting to live voice RMS amplitude around all four rounded screen edges.
- Supports **Dynamic Island Mode** from the Home **Overlay Style** selector: anchors a compact Astryx-inspired obsidian pill around the display cutout (leaving the underlying app clear) and posts a spec-compliant Android 16/17 Live Updates / OriginOS 7 Promoted Ongoing Notification companion (`android.requestPromotedOngoing`, `android.shortCriticalText`, `BigTextStyle`, no `RemoteViews`, no `colorized`, with `Send` and `Cancel` actions) whenever notifications are enabled. OriginOS 7 promotion visibility depends on system Live Updates settings and OEM policy, while the interactive in-session Dynamic Island pill works immediately on Android 8+.
- Anchors streamed transcript text at the bottom of the screen with per-word fade-in animation (`180 ms`). Tap the transcript to pause audio capture and edit inline with the Android keyboard (`BasicTextField` above the IME), or tap **Send** / wait 5 seconds of continuous silence to auto-send.
- Pairs Cohere Transcribe 2.0 Nano with **CoEdIT Small Grammar (INT8)** (`vikasghodke/quietchip-grammar-coedit-small-onnx`, 77M params, 92.6 MiB, Apache 2.0) for on-device contextual autocorrect as you speak (clause-cached, off-thread, 250 ms live / 400 ms final budget with hallucination edit guard; bypassed on manual keyboard edits). Runs via a 14.3 KiB zero-conflict C++ JNI bridge (`libowf_ort_jni.so`) that dynamically resolves `OrtGetApiBase` from `sherpa-onnx`'s loaded `libonnxruntime.so` (`RTLD_NOLOAD`).
- Injects recognized text into the focused editable field through `AccessibilityService` (`ACTION_SET_TEXT`, with `ACTION_PASTE` and previous-clipboard restore fallback). When no editable field is focused, it copies the text to the clipboard.

## Runtime note on model choice

`coqui/XTTS-v2` is a text-to-speech model under the non-commercial CPML license, so Open WhisperFlow excludes it. Open WhisperFlow uses real speech-to-text models led by Cohere Transcribe 2.0 Nano.

## On-device SoC optimization

Inspection of `libonnxruntime.so` (ONNX Runtime 1.28.2, `arm64-v8a`) inside `sherpa-onnx-2.0.4.aar` confirms that the CPU execution provider includes ARM KleidiAI kernels and INT4 `MatMulNBits` fused ops. The XNNPACK and QNN execution providers are not compiled into that AAR, so Open WhisperFlow avoids those fallback paths.

- `SocRuntimeOptimizer` detects Snapdragon, MediaTek Dimensity (hybrid and all-big-core layouts), Google Tensor, and generic ARM64 chips using Android build fields and `/sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq`. It pins `numThreads` to prime and performance cores (capped at 4 for Cohere cache locality) and keeps `OFFLINE_COHERE` and `INT4` models on `cpu`.
- `SherpaOnnxAsrEngine.prewarm()` runs a 0.3-second silent inference pass in memory while idle so ORT arenas and kernels are warm before the user triggers dictation.
- `AudioCaptureController` opens 16 kHz mono PCM capture into a 5-second `FloatRingBuffer` (80,000 samples) at `t=0` of the trigger.
- `IncrementalWindowDecoder` runs its first Cohere pass after 200 ms of speech, adapts subsequent decode intervals with an EWMA factor (`max(baseInterval, ewma * 1.45)`, capped at 1,200 ms), stabilizes committed words with LocalAgreement-2, checkpoints pauses after 900 ms, and caps the active window at 12 seconds for bounded latency.

## Quick start

1. Install the APK (`app/build/outputs/apk/release/app-release.apk` for `arm64-v8a` phones, or `app/build/outputs/apk/debug/app-debug.apk` for `arm64-v8a` and `x86_64` devices and emulators).
2. Open the app, grant microphone permission, and tap **Download** on **Cohere Transcribe 2.0 Nano (int4)** in the Models tab (or import your own ONNX export).
3. Open **Settings > Apps > Default apps > Digital assistant app** and select **Open WhisperFlow** to trigger dictation by long-pressing the power button.
4. Open **Settings > Accessibility > Open WhisperFlow** and enable the service for direct text injection into focused input fields.

## Build from source

Requirements: JDK 17 and Android SDK (`platform-tools`, `platforms;android-35`, `build-tools;35.0.0`). Set `JAVA_HOME` and `ANDROID_HOME` (or write `sdk.dir=...` into `local.properties`).

Gradle automatically downloads and SHA-256 verifies `sherpa-onnx-2.0.4.aar` into gitignored `app/libs/` on first build.

Build the standard thin release APK (`arm64-v8a`, downloads Cohere Transcribe 2.0 Nano on first launch):

```bash
./gradlew assembleRelease
```

Without signing properties, Gradle signs `app-release.apk` with the Android debug keystore so the output is immediately installable. For a production release key, pass `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD` as Gradle properties or environment variables.

Build an offline APK that bundles Cohere Transcribe 2.0 Nano int4 inside `app/src/main/assets/models/cohere-nano-int4/` (adds about 458 MB):

```bash
./gradlew assembleRelease -PbundleDefaultModel=true
```

Build the debug APK (`arm64-v8a` and `x86_64`; pass `-PallAbis=true` to include 32-bit `armeabi-v7a` and `x86`):

```bash
./gradlew assembleDebug
```

Run unit tests and verify headless Compose screenshot renders:

```bash
./gradlew testDebugUnitTest verifyRoborazziDebug
```

## Architecture and verification docs

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): domain types, statechart, thread ownership, and runtime pipeline.
- [docs/UI_SPEC.md](docs/UI_SPEC.md): light and dark palette tokens and transparent overlay layout rules.
- [docs/ACCEPTANCE.md](docs/ACCEPTANCE.md): empirical checks for models, state transitions, text injection, screenshots, and packaging.

## License

Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE).
