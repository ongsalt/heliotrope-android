# Native Vulkan Haruka Engine — Engineering Handoff

Handoff blueprint for replacing (or augmenting) Heliotrope's LiteRT OpenCL backend with a native **Vulkan 1.3 compute engine** ported from `AlpinDale/foidfinder` (Apache-2.0) running the **187 MB `alpindale/haruka-compressed`** checkpoint directly on Android.

---

## 1. Motivation & Context

Measured on both target devices (`courbet` / Snapdragon 732G Adreno 618 and `S25` / Snapdragon 8 Elite Adreno 830):

- `com.google.ai.edge.litert:litert-gpu:2.5.0` ships only `libLiteRtClGlAccelerator.so` (OpenCL + OpenGL; no Android Dawn/WebGPU runtime in Maven).
- Observed speed & UX ranking on Haruka (`EVA02-B/14`, `448×448`, `98,782` tags):
  1. **LiteRT FP16 weights + FP32 compute (`DEFAULT` / `Priority.NORMAL`):** fastest raw latency, but **blocks Compose UI to 1–2 FPS** on both Qualcomm and Mesa drivers.
  2. **`foidfinder` (WebGPU on Vulkan):** faster than LiteRT `Priority.LOW` AND keeps the UI smooth.
  3. **LiteRT FP16 weights + FP32 compute (`Priority.LOW`):** keeps UI smooth, but is **~5× slower on S25** because `CL_QUEUE_PRIORITY_LOW_KHR` triggers Adreno KGSL devfreq downclocking.
- Why `foidfinder` wins:
  - **~108 fused compute dispatches** vs LiteRT's **1,449** kernels (fused Flash Attention, fused QKV+RoPE, fused residual add, fused SwiGLU+LayerNorm, fused head GEMV+sigmoid).
  - **Mixed FP16/FP32 compute:** FP16 register-tiled matmuls (`BM=32, BN=64, BK=16, TM=4, TN=4`) with periodic FP32 accumulator flushes (`flushK=8`) plus FP32 residual stream & LayerNorm — half the compute/bandwidth of FP32 with zero EVA02 overflow.
  - **187 MB compressed checkpoint (`alpindale/haruka-compressed`)** instead of 390 MB FP16 `.tflite`, reconstructed once on GPU at load time into FP16 weights (preserving tag quality on rare artists/characters where INT8 head quantization degraded).

---

## 2. Reference Sources & Local Environment

- **Reference repo (Apache-2.0):** cloned locally at `./foidfinder/` (gitignored in `.gitignore`).
  - Core Haruka engine (~1,050 lines total): `foidfinder/packages/engine/src/models/haruka/`
    - `config.ts`, `loader.ts`, `model.ts`
    - `wgsl/dequant.ts`, `wgsl/matmul.ts`, `wgsl/attention.ts`, `wgsl/norm.ts`, `wgsl/pool.ts`, `wgsl/head.ts`
  - Preprocessing & safetensors helpers: `foidfinder/packages/engine/src/webgpu/`
    - `bicubic.ts`, `preprocess.ts`, `weights.ts`
- **Model checkpoint:**
  - Repo: `alpindale/haruka-compressed`
  - Pinned revision: `c5fcbcb89b69a9a2453bc8825e3d8e0cb45dee4b`
  - Files: `config.json` + `model.safetensors` (~187 MB total; format `foidfinder-haruka-rowstep1`).
- **Build & SDK environment already installed:**
  - `minSdk = 35`, `targetSdk = 37`, `compileSdk = 37.1`, `abiFilters += "arm64-v8a"` (`app/build.gradle.kts`).
  - Android NDK: `/home/ongsalt/Android/Sdk/ndk/27.0.12077973` (and `30.0.16248370`), CMake in `/home/ongsalt/Android/Sdk/cmake/`.
  - Shader compilers: NDK `glslc` and `/opt/slang/bin/slangc`.

---

## 3. Device Vulkan Hardware Baseline (Live `vkprobe` Results)

Probed directly on both physical devices via a native arm64-v8a Vulkan probe binary:

| Property / Feature | `courbet` (Mi 11 Lite 4G, USB `10899408`) | `S25` (Galaxy S25, wireless ADB) |
|---|---|---|
| GPU | Adreno 618 (Snapdragon 732G) | Adreno 830 (Snapdragon 8 Elite) |
| Driver | **Turnip Mesa 26.2.3** | **Qualcomm Adreno** (`E031.47.18.56`, 2026-06-22) |
| Device API Version | **Vulkan 1.3.354** | **Vulkan 1.3.284** (Instance 1.4.0) |
| `maxStorageBufferRange` | **128 MB** | **2047 MB** |
| `maxComputeSharedMemorySize` | 32 KB | 32 KB |
| `maxComputeWorkGroupInvocations` | 2048 | 1024 |
| `maxPushConstantsSize` | 256 B | 256 B |
| Subgroup size | **128** (`sgSizeCtrl` min **64**, max **128**) | **64** (fixed **64**) |
| Subgroup ops | arith + shuffle + ballot | arith + shuffle + ballot + `subgroup_rotate` |
| `shaderFloat16` / `shaderInt8` | **1 / 1** | **1 / 1** |
| `storageBuffer16BitAccess` (`storage16`) | **0 (NOT SUPPORTED)** | **1** |
| `storageBuffer8BitAccess` (`storage8`) | **0 (NOT SUPPORTED)** | **1** |
| `shaderIntegerDotProduct` (`intDot`) | **1** | **1** |
| `bufferDeviceAddress` (`BDA`) | **1** | **1** |
| `VK_KHR_cooperative_matrix` | **0 (NOT SUPPORTED)** | **0 (NOT SUPPORTED)** |
| `VK_KHR_global_priority` / `EXT` | **1** | **1** |
| Queues | 1× `fam0` (`G+C+T`, shared) | 3× `fam0` (`G+C+T`) + **1× `fam1` (`C` only)** + 1× `fam2` (`SPARSE`) |
| Memory Heaps (UMA) | 1 heap (`5626 MB`, `DEVICE_LOCAL`); all 3 types are `HOST_VISIBLE` (`0x7`, `0xf`, `0xb`) | `h0=11113 MB` (`DEVICE_LOCAL`-only `t0..t2`, UMA `HOST_VISIBLE` `t3..t6`) |

### Hard Portability Rules Derived from the Probe

1. **NEVER declare `f16` or `i8` directly in SSBO / `buffer_reference` types.**
   - `courbet` Turnip reports `storage16 = 0` and `storage8 = 0`, even though `shaderFloat16 = 1` and `shaderInt8 = 1` ALU instructions work.
   - **Required pattern:** Store all FP16 tensors as packed `uint32` / `uvec2` / `uvec4` (2 / 4 / 8 `f16` values per load) and bitcast via `unpackFloat2x16` / `packFloat2x16` (`GL_EXT_shader_explicit_arithmetic_types_float16`, or `reinterpret<half2>` in Slang). On Adreno this is zero-cost (aliases `hr` half-registers), works identically on both GPUs, and enforces 64/128-bit coalesced vector loads.
2. **Do not assume `maxStorageBufferRange > 128 MB`.**
   - `head.weight` expanded to FP16 is `98,782 × 1,152 × 2 B = 227.6 MB`.
   - Using **`VK_KHR_buffer_device_address` (BDA)** (supported on both) cleanly indexes past 128 MB via 64-bit pointers with zero chunking logic. (If ever falling back to classic descriptor bindings, split `head.weight` into ≤128 MB chunks as `foidfinder` does.)
3. **Do not build a cooperative-matrix matmul path.**
   - `VK_KHR_cooperative_matrix = 0` on both GPUs. Register-tiled FP16 SIMT GEMM (`BM=32, BN=64, BK=16, TM=4, TN=4`, `flushK=8`) within 32 KB shared memory is the optimal baseline on both devices.
4. **Control subgroup size explicitly on `courbet`.**
   - Use `VK_EXT_subgroup_size_control` (`VK_PIPELINE_SHADER_STAGE_CREATE_ALLOW_VARYING_SUBGROUP_SIZE_BIT` / `VkPipelineShaderStageRequiredSubgroupSizeCreateInfo` = `64`) for register-heavy matmul & Flash Attention shaders so `courbet` runs wave-64 (avoiding wave-128 register spills and matching `S25`'s native wave-64).

---

## 4. Modern Vulkan 1.3 Architecture & QoL Stack

Target **Vulkan 1.3** directly (both devices are 1.3+; `minSdk = 35`) to eliminate Vulkan 1.0/1.1 boilerplate:

- **Zero Descriptor Sets (`BDA` + 256 B Push Constants + `VK_EXT_scalar_block_layout`):**
  - Every shader receives a plain C-layout push-constant struct containing `uint64_t` device pointers (`A`, `B`, `bias`, `out`, optional `rope`) + integer dims/strides.
  - No `VkDescriptorPool`, `VkDescriptorSetLayout`, or `VkDescriptorSet` anywhere in the codebase.
- **Synchronization2 (core 1.3):**
  - Single 10-line `computeBarrier(cmd)` helper using `vkCmdPipelineBarrier2` (`COMPUTE_SHADER_BIT / SHADER_STORAGE_WRITE_BIT` → `COMPUTE_SHADER_BIT / SHADER_STORAGE_READ_BIT`).
- **Timeline Semaphores (core 1.2) + `vkQueueSubmit2`:**
  - Single `VkSemaphore` with monotonically increasing `uint64_t` counter for chunked submits and clean mid-inference cancellation between chunks.
- **Specialization Constants + `VK_KHR_maintenance4` (`LocalSizeId`, core 1.3):**
  - Compile ~7 static SPIR-V modules offline at Gradle/CMake build time (`glslc` or `slangc`), embedded as C++ headers. Specialize epilogue mode (`patch` / `qkv` / `residual` / `bias`) and workgroup dimensions at pipeline creation time instead of runtime shader string templating.
- **`VkPipelineCache` persisted to `context.cacheDir`:**
  - Serializes Adreno ISA binaries on first run so subsequent cold starts create all pipelines in < 5 ms.
- **2–3 Buffer UMA Arena Allocator (no VMA needed):**
  - `weightsArena` (`DEVICE_LOCAL`, ~350–400 MB static allocations, bump-aligned to 256 B).
  - `activationsArena` (`DEVICE_LOCAL`, ~25–35 MB reused across blocks).
  - `ioBuffer` (`DEVICE_LOCAL | HOST_VISIBLE | HOST_COHERENT`, or `HOST_CACHED` for readback) for `patches` upload + `probs[98782]` readback with zero staging copies.
- **Subgroup Reductions (`VK_KHR_shader_subgroup_uniform_control_flow` + `extended_types`):**
  - Replace `foidfinder`'s multi-barrier shared-memory reduction trees in `layerNorm`, `swigluNorm`, `poolMid`, `poolTail`, `headGemv`, and `attention` with `subgroupAdd` / `subgroupMax` / `subgroupShuffleXor` (64-lane wave on both devices!).

---

## 5. UI Smoothness & Queue Preemption Strategy

To prevent the 1–2 FPS UI freeze seen with LiteRT OpenCL **without** incurring OpenCL `Priority.LOW`'s ~5× devfreq downclock:

1. **Dedicated Async Compute Queue on S25:** Select `fam1` (`G=0, C=1`) when available; fall back to `fam0` (`G+C+T`) on `courbet`.
2. **Chunked `vkQueueSubmit2`:** Instead of submitting all ~108 dispatches in a single giant command buffer, record and submit in small chunks:
   - Chunk 0: `patch_embed` + blocks `0..1`
   - Chunks 1..5: 2 transformer blocks per submit (`2..3`, `4..5`, `6..7`, `8..9`, `10..11`)
   - Chunk 6: final norms + tree slot attention pool + classifier head GEMV
   - Wait on timeline semaphore between chunks (or keep at most 1–2 chunks in flight) so SurfaceFlinger / Compose UI frames can always preempt between ~3–15 ms GPU slices while keeping Adreno at normal boost clocks.
3. **Priority knob to benchmark:** Start with default (`MEDIUM`) queue priority + chunked submits; optionally benchmark `VK_QUEUE_GLOBAL_PRIORITY_LOW_KHR` on Vulkan to see whether Vulkan's queue priority avoids KGSL's OpenCL devfreq penalty.
4. **Thread affinity:** Run all Vulkan inference calls on a single dedicated background OS thread (`Process.THREAD_PRIORITY_BACKGROUND`), matching `LiteRtAutoTagger`'s pattern.

---

## 6. Haruka Checkpoint Format & Static Compute Graph

### Checkpoint (`alpindale/haruka-compressed`)
- `config.json`:
  - `model.architecture == "haruka-eva02-tree"`
  - `quantization.format == "foidfinder-haruka-rowstep1"`
  - `tags: string[98782]`, `categories: int[98782]`, `thresholds: Record<string, number>`
  - Model hyperparameters (confirm dynamically from `config.json`, defaults for Haruka EVA02-B/14):
    - `img_size = 448`, `patch_size = 14` → `grid = 32`, `N = 32*32 + 1 = 1025`
    - `dim = 768` (`D`), `heads = 12` (`H`, `head_dim = 64`), `depth = 12`, `mlp_hidden = 2048` (`HID`)
    - `pool_heads = 12` (`Hp`), `coarse_queries = 6` (`C`), `leaf_queries = 18` (`Q`), `leaf_dim = 64` (`E`) → `headCols = Q * E = 1152`
    - `rope_ref_grid` (from `config.json`, used in `buildRopeTable`)
- `model.safetensors`:
  - Standard safetensors header (`uint64_le headerLen` + UTF-8 JSON tensor descriptors).
  - Uncompressed `F16` tensors: `cls`, `patch_w`, `patch_b`, all `norm*.weight/bias`, `qkv/proj/fc1/fc2.bias`, `pool.*` queries/norms/leaf weights, `head.bias`, and per-matrix `<name>.step`.
  - Compressed matrices (`config.quantization.layers`): each has `planes` gzip-compressed `U8` byte-plane tensors (`<name>.plane0`, `<name>.plane1`, …).
  - **Load-time reconstruction (`loader.ts` + `dequant.ts`):**
    1. Gunzip each plane in C++ (`zlib`, ships in NDK `-lz`) using a small thread pool (streaming/overlapping `head.weight` with backbone layers to keep peak host RAM low).
    2. Upload temporary plane buffers → dispatch GPU `dequantT` (backbone + `pool.kv.weight`, transposed to `[cols, rows]` packed FP16) or `dequant` (`head.weight`, row-major `[98782, 1152]` packed FP16) → free temporary plane buffers immediately.
    3. Decode formula per element `(r, c)`: combine byte planes little-endian into unsigned integer `u`, zigzag-decode `signed = (u & 1) ? -((u >> 1) + 1) : (u >> 1)`, multiply by `f32(step[r])`, store as FP16.

### Important Numerical Details (Do Not Miss!)
1. **Preprocessing (`preprocess.ts` & `bicubic.ts`):**
   - Composite unpremultiplied RGBA onto white `(255, 255, 255)`, letterbox-resize with **Pillow-exact fixed-point `BICUBIC`** to `448×448`, and pack into `patches[1024, kpad]` (`kpad = ceil(14*14*3 / 16) * 16 = 592`, zero-padded tail).
   - **Subtlety:** `patches` stores raw **`0..255` values in FP16**, NOT `[0, 1]` or ImageNet-normalized floats! `alpindale/haruka-compressed` already has `1/255`, ImageNet `mean`/`std`, and `pos_embed[1:]` folded into `patch_w` and `patch_b` (`patch_b` has shape `[1024, 768]`, not `[768]`).
   - `cls` (`[768]` FP32) is copied into `resid[0]`; the `patch` matmul writes rows `1..1024` into `resid[1..1024]`.
   - Preprocessing can be implemented on CPU in C++ (448×448 Pillow bicubic takes ~3–6 ms in C++ NEON and eliminates Vulkan image/texture setup completely!) or as a 2-pass compute shader. **Recommendation: C++ CPU Pillow-exact bicubic directly into the mapped UMA `patches` buffer** — simpler, ~4 ms, zero `VkImage` boilerplate, bit-exact with `foidfinder/packages/engine/src/webgpu/bicubic.ts`.
2. **Matmul accumulation:** Keep FP16 tile accumulation with FP32 flush every `flushK = 8` K-steps (`matmul.ts`), and keep `resid` + all LayerNorm / SwiGLU-Norm / tree pool intermediates in **FP32**.
3. **RoPE table (`loader.ts:buildRopeTable`):** Axial EVA02 2D RoPE `[N, 32, 2]` FP32 with identity rotation `(1, 0)` on CLS token `0`, computed once at load time in `float32` arithmetic.

### Shader Modules to Port (~7 Small SPIR-V Kernels)
1. `dequant.comp` (spec const `TRANSPOSE` + `NUM_PLANES`) — load-time weight reconstruction from packed `uint32` planes + FP16 `step` → packed `uvec2` FP16.
2. `matmul.comp` (spec const `EPILOGUE`: `0=bias`, `1=residual`, `2=qkv_rope`, `3=patch`) — `BM=32, BN=64, BK=16, TM=4, TN=4`, `flushK=8`, packed `uvec2` FP16 loads/stores.
3. `attention.comp` — Flash Attention (`head_dim=64`, online softmax, wave-64 subgroup reductions, no materialized `1025×1025` matrix).
4. `norm.comp` (spec const `MODE`: `ln_f32_to_f16`, `ln_f32_to_f32`, `swiglu_norm`) — single-pass wave-64 subgroup reduction LayerNorm & fused SwiGLU+Norm.
5. `slot_pool.comp` — `slotLogits`, `slotGather`, `poolMid`, `poolTail` (from `pool.ts`).
6. `head_gemv.comp` — fused `[98782, 1152] · leaf[1152] + bias` + `sigmoid` → `probs[98782]` FP32, using `subgroupAdd` across K and packed `uvec4` (8× `f16`) loads.

---

## 7. Integration Plan for Heliotrope

1. **Native C++ Module (`app/src/main/cpp/`):**
   - `CMakeLists.txt` wired into `app/build.gradle.kts` (`externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }`), linking `vulkan`, `z`, `log`, `android`.
   - Add a CMake custom command compiling `shaders/*.comp` (or `.slang`) → `*.spv.h` embedded headers at build time.
   - Files:
     - `vk_context.h/.cpp` — Vulkan 1.3 instance/device/queue selection (preferring dedicated compute `fam1`, enabling BDA + Sync2 + Timeline + `shaderFloat16` + `scalarBlockLayout` + `subgroupSizeControl`), `VkPipelineCache`, 2-buffer UMA arena.
     - `safetensors.h/.cpp` — mmap-based safetensors parser + zlib gunzip helper.
     - `bicubic.h/.cpp` — Pillow-exact alpha-over-white + bicubic resizer writing directly into mapped `patches` FP16 buffer.
     - `haruka_engine.h/.cpp` — weight loader + static graph runner (chunked `vkQueueSubmit2`).
     - `jni_bridge.cpp` — thin JNI (`nativeCreate`, `nativeInferArgb`, `nativeDestroy`).
2. **Kotlin Auto-Tag Integration (`app/src/main/kotlin/lt/ongsa/heliotrope/android/data/autotag/`):**
   - Implement `VulkanHarukaAutoTagger : AutoTagger` alongside `LiteRtAutoTagger.kt` (keeping the exact same `AutoTagger` contract & `extractTopPredictions` / `AutoTagPredictionSet` output).
   - Extend `LiteRtModelPack.kt` / `AutoTagManager.kt` to recognize a second pack kind (`haruka-vulkan` folder/zip containing `config.json` + `model.safetensors`, or directly importable from `alpindale/haruka-compressed`) and route it to `VulkanHarukaAutoTagger`.
   - Keep `LiteRtAutoTagger` intact as fallback for non-Haruka `.tflite` packs or CPU-only mode.

---

## 8. Verification & Benchmarking Plan

> **CRITICAL BUILD/TEST RULE:** Debug builds install as **`lt.ongsa.heliotrope.android.debug`**. Always use `am force-stop lt.ongsa.heliotrope.android.debug` and `am start -n lt.ongsa.heliotrope.android.debug/lt.ongsa.heliotrope.android.MainActivity`. **NEVER** touch the stable package `lt.ongsa.heliotrope.android`.

1. **Standalone CLI Bring-Up First (Fastest Iteration Loop):**
   - Before wiring JNI/UI, build a tiny standalone arm64 test binary (`haruka_cli`, linking the exact same `haruka_engine.cpp` + `vk_context.cpp`), push it + `alpindale/haruka-compressed` + a sample test image to `/data/local/tmp/` on `courbet` and `S25`.
   - **Numerical parity check:** Compare top-50 tag probabilities against `foidfinder` / PyTorch reference on the same image (target max abs diff `< 0.002`, 50/50 top-50 overlap, zero `NaN`/`Inf`).
   - **Validation layers check:** Verify zero Vulkan validation errors on a desktop/Android validation layer run.
2. **Device Benchmarks (Record for Both `courbet` and `S25`):**
   - Cold model load time (gzip + GPU dequant + pipeline cache miss vs hit).
   - Warm single-image inference latency (ms), broken down by preprocess / 12 blocks / pool / head GEMV.
   - Peak RSS / GPU memory footprint.
   - **UI jank test inside Heliotrope debug APK:** Scroll `GalleryGrid` / detail sheet continuously while running back-to-back auto-tag jobs; confirm smooth 60/120 FPS (compare chunk size: 1 vs 2 vs 4 blocks per submit).
3. **Phase 2 Optimization (Optional, After v1 Works):**
   - Keep `head.weight` in its native compressed integer planes (or 8-bit quantized per-row + FP16 scale) and dequantize on the fly inside `head_gemv.comp` (optionally using `VK_KHR_shader_integer_dot_product` on packed `uint32` loads — supported on both GPUs without `storage8`). Cuts head DRAM bandwidth and memory usage by **~2×** (228 MB → ~114 MB).
