# Open WhisperFlow

An open-source, local-first WhisperFlow alternative for Android.

The whole point is simple: configure it once, forget it exists, and whenever you want to type with your voice, **long-press the power button and just start talking immediately**. No 3–5 second cold start, no cloud servers, no switching apps.

---

## Screenshots

| Full-Screen Liquid Overlay | Dynamic Island (Cutout) | Inline Edit |
| :---: | :---: | :---: |
| <img src="docs/screenshots/overlay_speaking_streaming.png" width="240" alt="Full-screen transparent liquid blue overlay" /> | <img src="docs/screenshots/island_speaking_streaming.png" width="240" alt="Cutout-integrated Dynamic Island pill" /> | <img src="docs/screenshots/island_editing.png" width="240" alt="Inline keyboard editing inside Dynamic Island" /> |

| 5s Auto-Send Countdown | Home & Setup | Hugging Face Models |
| :---: | :---: | :---: |
| <img src="docs/screenshots/island_silence_countdown.png" width="240" alt="5-second silence auto-send countdown" /> | <img src="docs/screenshots/home_light.png" width="240" alt="Home screen and overlay style selector" /> | <img src="docs/screenshots/models_dark.png" width="240" alt="Hugging Face model browser with quantization filters" /> |

---

## What it does

- **Instant power-button dictation** — hooks into Android's Digital Assistant (`VoiceInteractionService`) so long-pressing the power button opens a transparent overlay right over whatever app you're using.
- **Zero cold-start feel** — keeps the speech model pre-warmed in RAM and starts recording at `t=0` the instant you trigger it, streaming words in real time as you speak.
- **Two overlay styles** — switch anytime on the Home tab between:
  - **Full-Screen**: transparent liquid blue edge wave + drifting micro-particles with bottom-anchored fading text.
  - **Dynamic Island**: an obsidian pill that wraps right over your punch-hole camera cutout (with native Android 16/17 & OriginOS Live Updates support).
- **Edit or auto-send** — tap the transcribed text to edit with your keyboard, tap **Send**, or just stop talking for 5 seconds and it sends automatically into your active text field.
- **On-device contextual autocorrect** — pairs **Cohere Transcribe 2.0 Nano (INT8, official k2-fsa)** with **LiquidAI LFM2.5-350M (Q4F16, ~246 MiB)** running off-thread so grammar, spelling, capitalization, and punctuation get cleaned up in ~0.5s without slowing down transcription.
- **Local Hugging Face models** — one-tap download for the default model, rate-limit-safe browsing on Hugging Face, or import your own downloaded ONNX quantizations (`INT4`, `INT8`, `FP16`, `FP32`).

---

## How it works

1. Install the APK and open **Open WhisperFlow**.
2. Tap **Download** on **Cohere Transcribe 2.0 Nano** (this also pulls the **LFM2.5-350M Q4F16** contextual autocorrect companion).
3. Complete the 3-step setup on the Home screen: **Microphone**, **Default Digital Assistant** (power button trigger), and **Accessibility** (text injection).
4. Pick **Full-Screen** or **Dynamic Island**, leave the app, and long-press your power button anywhere to dictate.

---

## Documentation

- [**Setup, Models & Building from Source**](docs/SETUP.md) — permissions, OriginOS 7 / Android 16 Live Updates, importing HF models, and Gradle build flags.
- [**Android SoC & Runtime Optimizations**](docs/PERFORMANCE.md) — Snapdragon, MediaTek Dimensity, and Google Tensor tuning, TTFT pipeline, and the zero-conflict ORT JNI bridge.
- [**Architecture**](docs/ARCHITECTURE.md) — domain contracts, statechart, and threading model.
- [**UI Spec**](docs/UI_SPEC.md) — design tokens and overlay layout rules.
- [**Acceptance Criteria**](docs/ACCEPTANCE.md) — empirical test and visual verification checklist.

---

## License

Apache License 2.0 — see [LICENSE](LICENSE).
