# Android SoC & Runtime Optimizations

Open WhisperFlow is engineered for **zero perceived cold start** and **minimal Time-To-First-Token (TTFT)** on Android phones running **Cohere Transcribe 2.0 Nano (INT4)**.

---

## 1. Binary-Verified ONNX Runtime Stack

Direct ELF/symbol inspection (`nm -D`, `readelf -V`) of `libonnxruntime.so` (**ONNX Runtime 1.28.2**, `arm64-v8a`) inside `sherpa-onnx-2.0.4.aar` confirmed:
- **CPU Execution Provider** includes **ARM KleidiAI** (`kai_run_imatmul_clamp_f32_*_sme_mopa`, `sme2_mopa`, `sme2_mla`) and fused INT4 **`MatMulNBits`** ops (`DQFusedMatMulNBits`, `MatMulNBitsQkvFusion`, `MatMulNBitsMlpFusion`).
- **NNAPI Execution Provider** is compiled in.
- **XNNPACK** and **QNN** are *not* compiled into the upstream AAR, so Open WhisperFlow never wastes time attempting uncompiled provider fallbacks.

---

## 2. Snapdragon, MediaTek Dimensity & Google Tensor Tuning

[`SocRuntimeOptimizer.kt`](../app/src/main/java/org/openwhisperflow/app/asr/SocRuntimeOptimizer.kt) classifies the device at runtime using `Build.SOC_MANUFACTURER`, `Build.SOC_MODEL`, `Build.HARDWARE`, and live per-core `/sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq` frequency clusters:

- **Qualcomm Snapdragon** (8 Elite / 8 Gen 3 / 8 Gen 2 / 7+ Gen 3): Pins ORT threads strictly to prime + performance cores, avoiding LITTLE efficiency-core straggler stalls.
- **MediaTek Dimensity**: Distinguishes hybrid clusters (e.g. MT6983 / Dimensity 9000) from **all-big-core** topologies (e.g. MT6989 / MT6991 / Dimensity 9300 / 9400 / 8400) so thread counts match actual high-clock clusters.
- **Google Tensor** (G2–G5): Selects prime + mid performance cores without spilling onto efficiency cores.
- **Cache-locality cap & provider routing**: Caps `numThreads` at **4** for Cohere Transcribe 2.0 Nano to preserve L2/L3 cache locality, keeps `OFFLINE_COHERE` and `INT4` models on the KleidiAI CPU EP (avoiding NNAPI graph-partition overhead on INT4 subgraphs), and falls back automatically from `nnapi -> cpu` for compatible models if initialization fails.

---

## 3. Time-To-First-Token (TTFT) & Real-Time Streaming

- **Pre-warmed RAM engine + 0.3 s dummy pass** ([`SherpaOnnxAsrEngine.kt`](../app/src/main/java/org/openwhisperflow/app/asr/SherpaOnnxAsrEngine.kt)): `VoiceInteractionService.onReady()` loads the active model into RAM and runs a 0.3-second silent inference pass while idle so ORT memory arenas and KleidiAI kernels are already hot before you press the power button.
- **`t=0` audio capture** ([`AudioCaptureController.kt`](../app/src/main/java/org/openwhisperflow/app/asr/AudioCaptureController.kt), [`FloatRingBuffer.kt`](../app/src/main/java/org/openwhisperflow/app/core/FloatRingBuffer.kt)): Opens 16 kHz mono PCM on a `THREAD_PRIORITY_URGENT_AUDIO` thread into an 80,000-sample (5 s) ring buffer with zero per-frame allocations.
- **Incremental windowed decoding** ([`IncrementalWindowDecoder.kt`](../app/src/main/java/org/openwhisperflow/app/asr/IncrementalWindowDecoder.kt)):
  - Fires the first Cohere pass after **200 ms** (3,200 samples) of voiced speech.
  - Uses **EWMA latency-adaptive cadence** (`max(baseInterval, ewma * 1.45)`, capped at 1,200 ms) so inference never queues behind real time.
  - Stabilizes committed words via **LocalAgreement-2** (preventing flicker in the overlay).
  - Checkpoints committed text on **900 ms pauses** and caps the active audio window at **12 s** so long dictations stay $O(1)$ per pass.

---

## 4. Zero-Conflict Contextual Autocorrect (`libowf_ort_jni.so`)

- **Model**: `vikasghodke/quietchip-grammar-coedit-small-onnx` (`flan-t5-small` 77M fine-tuned on Grammarly CoEdIT, Apache 2.0, **92.6 MiB** INT8 merged KV-cache ONNX; optional 33.2 MiB MIT fallback `rabden/t5-tiny-gec-hone`).
- **14.3 KiB JNI bridge** ([`owf_ort_jni.cpp`](../app/src/main/cpp/owf_ort_jni.cpp)): Dynamically resolves `OrtGetApiBase` from `sherpa-onnx`'s already-loaded `libonnxruntime.so` via `dlopen("libonnxruntime.so", RTLD_NOLOAD)` + `dlsym`. Avoids duplicating the 22 MB ORT binary and avoids Maven `onnxruntime-android` `VERS_1.28.0` symbol-version crashes.
- **Zero ASR impact** ([`ContextualAutocorrectEngine.kt`](../app/src/main/java/org/openwhisperflow/app/autocorrect/ContextualAutocorrectEngine.kt)): Runs off-thread (`limitedParallelism(1)`, ≤ 2 cores) on completed clauses (`.`, `?`, `!`) with LRU caching, strict **250 ms** live / **400 ms** final timeouts, non-blocking `RunOptionsSetTerminate` cancellation, and an anti-hallucination guard (rejects >35% length drift or >0.45 normalized Levenshtein edit ratio). Bypassed completely if you manually edit text with the keyboard.
