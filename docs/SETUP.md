# Setup, Models & Building from Source

## Device Setup

1. **Install the APK**: Sideload `app/build/outputs/apk/release/app-release.apk` (`arm64-v8a`, signed and directly installable).
2. **Download the default models**: Open the app and tap **Download** on **Cohere Transcribe 2.0 Nano (int8)** (~911 MB, official self-contained k2-fsa export). The companion contextual autocorrect model (**LFM2.5 350M Q4F16**, ~246 MiB) downloads automatically alongside it (and automatically on startup for existing installs with an ASR model).
3. **Grant permissions** (directly from the Home screen checklist):
   - **Microphone** (`RECORD_AUDIO`) — captures 16 kHz mono audio immediately on trigger.
   - **Power Button Trigger** — **Settings > Apps > Default apps > Digital assistant app > Open WhisperFlow**.
   - **Text Injection** — **Settings > Accessibility > Open WhisperFlow** so finalized text is inserted into the focused input field (falls back to clipboard if no field is focused).
4. **Optional — Dynamic Island & Live Updates (Android 16/17 / OriginOS 7)**:
   - Switch **Overlay Style** to **Dynamic Island** on the Home tab.
   - Grant **Notifications** (`POST_NOTIFICATIONS`) and enable **Live Updates** promotion when prompted. The interactive cutout-hugging pill works immediately on Android 8+, while the native Android 16/17 Promoted Ongoing Notification (`POST_PROMOTED_NOTIFICATIONS`) integrates with system Live Updates / Origin Island where permitted by the ROM.

---

## Models & Hugging Face Integration

### Curated Catalog (`app/src/main/assets/catalog.json`)
First launch makes **zero network calls**. Included models:

| Model | Engine | Quant | Size | Languages |
| --- | --- | --- | ---: | --- |
| `csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8` *(default)* | Cohere Transcribe | `INT8` | 911 MB | 14 |
| `csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17` | Zipformer Streaming | `INT8` | 42 MB | EN |
| `csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26` | Zipformer Streaming | `INT8` | 69 MB | EN |
| `csukuangfj/sherpa-onnx-moonshine-tiny-en-int8` | Moonshine | `INT8` | 119 MB | EN |
| `csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17` | SenseVoice | `INT8` | 228 MB | ZH/EN/JA/KO/YUE |
| `csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8` | Parakeet TDT | `INT8` | 641 MB | Multilingual |
| `csukuangfj/sherpa-onnx-whisper-tiny.en` | Whisper | `INT8` | 98 MB | EN |

### Rate-Limit-Safe Hugging Face Browsing
- Local disk cache with `ETag` (`If-None-Match` -> `304 Not Modified`) and 15-minute TTL.
- 400 ms search debounce, `Link: rel="next"` cursor pagination, and graceful `429 Retry-After` backoff serving stale cache.
- Optional Hugging Face access token stored via `EncryptedSharedPreferences`.
- HTTP `Range` resumable downloads with `.part` atomic rename and SHA-256 verification.

### Importing Local Models
Tap **Import** in the Models tab to pick a downloaded Hugging Face folder or file set via Android Storage Access Framework (SAF). Architecture and quantization (`INT4`, `INT8`, `FP16`, `FP32`) are auto-detected; unsupported formats (`.gguf`, `.pth`, `.safetensors`) are rejected before copying.

---

## Building from Source

### Prerequisites
- **JDK 17** (`JAVA_HOME`)
- **Android SDK** (`ANDROID_HOME` or `local.properties` with `sdk.dir=...`): `platform-tools`, `platforms;android-35`, `build-tools;35.0.0`, `ndk;27.2.12479018`, `cmake;3.22.1`.

On first build, Gradle automatically downloads and SHA-256 verifies:
- `sherpa-onnx-2.0.4-cohere2.aar` (official `v2.0.4` + upstream Cohere 2.0 Nano commit `6c0b71b6`) into gitignored `app/libs/`
- ONNX Runtime `1.28.2` C headers into `app/build/ort-headers/` (to compile the 22.0 KiB `libowf_ort_jni.so` bridge).

### Build Commands

```bash
# Thin release APK (arm64-v8a, ~48 MB; downloads models on first launch)
./gradlew assembleRelease

# Offline release APK with Cohere Transcribe 2.0 Nano INT8 bundled (+911 MB)
./gradlew assembleRelease -PbundleDefaultModel=true

# Offline release APK with both Cohere Nano INT8 and LFM2.5-350M Q4F16 bundled
./gradlew assembleRelease -PbundleDefaultModel=true -PbundleAutocorrectModel=true

# Debug APK (arm64-v8a + x86_64; pass -PallAbis=true for all 4 ABIs)
./gradlew assembleDebug

# Full unit test suite + headless Roborazzi screenshot verification
./gradlew testDebugUnitTest verifyRoborazziDebug
```

### Release Signing
Without custom signing properties, `assembleRelease` signs with the Android debug keystore so the output APK installs immediately. For production releases, set `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD` as Gradle properties or environment variables.
