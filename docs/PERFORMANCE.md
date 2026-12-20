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

- **Default Model**: `onnx-community/LFM2.5-350M-ONNX` (`onnx/model_q4f16.onnx` + `onnx/model_q4f16.onnx_data`, byte-identical to `LiquidAI/LFM2.5-350M-ONNX`, LFM-1.0, **246.5 MiB**, hybrid conv + GQA causal LM).
  - **MT6989 BF16 safety**: Verified **93/93 `MatMulNBits` ops include `zero_points`** (unlike `model_q4f32.onnx`, which has 92/92 without `zero_points` and triggers ORT 1.28.2's ArmKleidiAI BF16 `PrePack` null-dereference `SIGSEGV`).
  - **Verified on vivo X200 FE (`V2503` / `MT6989`, 4 threads, alongside Cohere Transcribe 2.0 Nano INT8)**:
    - Model load: **419 ms** in-app (`~225 ms` cold native), peak RSS **242 MB** standalone, **1.32 GB PSS / 1.45 GB RSS** combined with Cohere INT8 pre-warmed.
    - Latency: **~230–260 ms** prefill (~75 prompt tokens) + **~29 ms/token (~34.6–35.2 tok/s)** decode (**~430–750 ms** total per typical sentence).
    - Fallback legacy seq2seq T5 models remain supported in the catalog (`CoEdIT Small INT8`, 92.6 MiB; `T5 Tiny GEC Hone INT8`, 33.2 MiB).
- **22.0 KiB JNI bridge** ([`owf_ort_jni.cpp`](../app/src/main/cpp/owf_ort_jni.cpp)): Dynamically resolves `OrtGetApiBase` from `sherpa-onnx`'s already-loaded `libonnxruntime.so` via `dlopen("libonnxruntime.so", RTLD_NOLOAD)` + `dlsym`, 16 KB page-aligned (`0x4000`), `ANDROID_STL=none`. Supports both causal hybrid `past_conv.*` + `past_key_values.*` (FP16/FP32) and seq2seq T5 KV-cache graphs with zero duplicate `libonnxruntime.so`.
- **Zero ASR impact** ([`ContextualAutocorrectEngine.kt`](../app/src/main/java/org/openwhisperflow/app/autocorrect/ContextualAutocorrectEngine.kt)): Runs off-thread (`limitedParallelism(1)`, up to 4 threads for LFM2.5) on completed clauses (`.`, `?`, `!`) with LRU caching, **1,200 ms** live / **3,000 ms** final timeouts, non-blocking `RunOptionsSetTerminate` cancellation, pure-Kotlin byte-level BPE tokenization ([`BpeTokenizer.kt`](../app/src/main/java/org/openwhisperflow/app/autocorrect/BpeTokenizer.kt)), and `EditGuard` anti-hallucination protection (rejects >35% length drift, >0.45 normalized Levenshtein edit ratio, and strips stray quotes/chatter). Bypassed completely if you manually edit text with the keyboard.
