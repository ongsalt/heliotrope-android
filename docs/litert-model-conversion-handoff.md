# Heliotrope — LiteRT Model Conversion Notes

Specification and verified local conversion pipeline for converting **`KaraKaraWitch/haruka-tagger`** (`EVA02-Base`, `448×448`, `98,782` tags across `general`, `character`, `copyright`, `artist`, `meta`, `rating`) to **Google LiteRT (`.tflite`)** for on-device Android inference (`NPU → GPU → CPU` via LiteRT `CompiledModel`).

---

## 1. Model Size & Quantization Benchmarks (Verified Locally)

Haruka has **~200.1M parameters** (`86.3M` EVA02-Base backbone + `113.8M` `nn.Linear(1152, 98782)` head). All variants export with **zero Flex / Select TF Ops** (pure LiteRT builtins) and static shapes `in=[1, 448, 448, 3]` / `out=[1, 98782]`.

| Variant | Recipe (`litert-quantizer 0.13`) | Size | Max Prob Diff vs PyTorch | Top-20 Overlap | `>=0.35` F1 | 4-Thread x86 CPU |
|---|---|---:|---:|---:|---:|---:|
| **`fp32`** (reference) | Unquantized export | 772.5 MB | `0.00000` | 20/20 | 1.000 | ~870 ms |
| **`fp16`** *(Lossless / Flagship GPU)* | `FLOAT_CASTING` FP16 weights (`explicit_dequantize=True`) | **390.4 MB** | **`0.00054`** | **20/20** (50/50 top-50) | **1.000** | ~866 ms |
| **`int8` Weight-Only** *(Recommended Default)* | `weight_only` INT8 channelwise on `FULLY_CONNECTED` + `CONV_2D` | **201.5 MB** | **`0.035`** | **20/20** (49/50 top-50) | **0.976** | ~880 ms |
| **`int8` Dynamic** *(Fastest CPU)* | `dynamic` INT8 channelwise on `FULLY_CONNECTED` + `CONV_2D` | **201.5 MB** | `0.053` | **20/20** (48/50 top-50) | **0.976** | **~787 ms** |
| `int4` / `int4-b32` *(Not recommended)* | INT4 channelwise / blockwise-32 on FC | 106–116 MB | `0.31–0.64` | 11–17/20 | 0.52–0.83 | 715–1100 ms |

> **Important `BATCH_MATMUL` quirk in Haruka's `MHAttnPool`:**
> Do **not** run `dynamic_wi8_afp32()` on `TFLOperationName.ALL_SUPPORTED`. `MHAttnPool` computes `torch.matmul(q_coarse, k.transpose(-2, -1))` where the small constant query tensor `q_coarse` (`[16, 6, 48]`, 18 KB) is on the **LHS**. Quantizing `BATCH_MATMUL` produces `(lhs=int8, rhs=float32)`, which fails LiteRT's `batch_matmul.cc` prepare check (`(lhs == fp32 && rhs == int8) || lhs == rhs`). Targeting only `FULLY_CONNECTED` + `CONV_2D` covers >99.5% of weights while keeping every `BATCH_MATMUL` clean in FP32.

---

## 2. Hard Model Contract (Android LiteRT)

1. **Standard LiteRT builtins only:** Zero `Flex` / `Select TF Ops`.
2. **Static batch size = `1`:** Required for GPU & NPU delegates.
3. **Preprocessing & Sigmoid baked inside the graph:**
   - **Input tensor:** `float32[1, 448, 448, 3]` (**NHWC**, RGB, `[0.0, 1.0]`).
     - Wrapper permutes `NHWC → NCHW` and applies Haruka's exact ImageNet normalization (`mean=[0.485, 0.456, 0.406]`, `std=[0.229, 0.224, 0.225]`).
     - Android only performs: alpha-composite onto `#FFFFFF` (white), aspect-preserving resize + white letterbox pad to `448×448`, normalize RGB bytes to `[0.0, 1.0]`.
   - **Output tensor:** `float32[1, 98782]` with `torch.sigmoid(logits)` baked in.

---

## 3. Deliverable Bundle Format

Each model pack is a folder (or `.zip`) containing 3 files:

```text
haruka-tagger-int8/
├── model.tflite
├── tags.csv
└── manifest.json
```

### `tags.csv`
Exact row order matches output index `0 .. 98781` (UTF-8, header row required):
```csv
index,name,category
0,1girl,0
1,hatsune_miku,4
2,vocaloid,3
...
```
Danbooru category IDs: `0 = general`, `1 = artist`, `3 = copyright`, `4 = character`, `5 = meta` (`year` mapped to `5`), `9 = rating`.

### `manifest.json`
```json
{
  "schemaVersion": 1,
  "modelId": "haruka-tagger-int8",
  "displayName": "Haruka Tagger (INT8 Weight-Only)",
  "shortName": "Haruka INT8",
  "sourceRepo": "KaraKaraWitch/haruka-tagger",
  "inputSizePx": 448,
  "inputLayout": "NHWC",
  "colorOrder": "RGB",
  "inputRange": "0_1",
  "padColorRgb": [255, 255, 255],
  "outputIncludesSigmoid": true,
  "tagCount": 98782,
  "files": {
    "model": { "name": "model.tflite", "sha256": "<hex>", "bytes": 0 },
    "tags": { "name": "tags.csv", "sha256": "<hex>", "bytes": 0 }
  }
}
```

---

## 4. Reproducible Local Conversion (`uv` + Python 3.12, No TensorFlow Needed)

Modern `litert-torch` + `litert-quantizer` converts directly on CPU in ~30 seconds (~8 GB peak RAM):

```bash
uv venv --python 3.12 .venv
uv pip install --python .venv/bin/python \
  --extra-index-url https://download.pytorch.org/whl/cpu \
  torch timm safetensors litert-torch litert-quantizer ai-edge-litert pillow
```

1. Export FP32 graph via `litert_torch.convert(wrapper, (sample_nhwc,), delete_in_memory_params=True)` → `haruka_fp32.tflite`.
2. Quantize with `litert_quantizer.Quantizer("haruka_fp32.tflite")` using either:
   - **FP16:** `AlgorithmName.FLOAT_CASTING` (`num_bits=16`, `TensorDataType.FLOAT`, `explicit_dequantize=True`), or
   - **INT8 (Weight-Only / Dynamic):** `RecipeManager` adding `FULLY_CONNECTED` + `CONV_2D` (`num_bits=8`, `QuantGranularity.CHANNELWISE`).
3. Verify zero `NaN`/`Inf`, static shapes, and parity against PyTorch via `ai_edge_litert.interpreter.Interpreter`.
