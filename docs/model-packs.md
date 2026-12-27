# Heliotrope Model Packs

Reference for the on-device LiteRT classifier pack format, runtime contract, installation flow, and conversion pipeline for **`KaraKaraWitch/haruka-tagger`** (`EVA02-Base`, `448×448`, `98,782` Danbooru tags).

---

## 1. Bundle Format

A model pack is a folder or `.zip` archive containing three files:

```text
haruka-tagger-fp16/
├── model.tflite
├── tags.csv
└── manifest.json
```

### `manifest.json`

```json
{
  "schemaVersion": 1,
  "modelId": "haruka-tagger-fp16",
  "displayName": "Haruka Tagger (FP16)",
  "shortName": "Haruka FP16",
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

### `tags.csv`

UTF-8 CSV with header row, ordered to match output tensor indices `0 .. tagCount - 1`:

```csv
index,name,category
0,1girl,0
1,hatsune_miku,4
2,vocaloid,3
```

Category IDs follow Danbooru conventions: `0 = general`, `1 = artist`, `3 = copyright`, `4 = character`, `5 = meta`, `9 = rating` (mapped to `meta`).

---

## 2. Installing a Model Pack

Open **Settings → Classifier Models** in Heliotrope and choose either:
- **Import Folder** (select the unpacked directory containing `manifest.json`, `model.tflite`, and `tags.csv`), or
- **Import .zip** (streams and verifies SHA-256 checksums in a single pass before installing atomically into internal storage `files/models/<modelId>/`).

---

## 3. Runtime & Export Contract

Heliotrope runs packs via **Google LiteRT `CompiledModel`** (`GPU → CPU XNNPACK` fallback):

1. **Pure LiteRT builtins only:** no Flex / Select TF Ops.
2. **Static batch size `1` and max 4D tensors:** required for full GPU OpenCL delegation (reshape >4D attention ops to ≤4D before export).
3. **FP16 weights + FP32 compute:**
   - **Weights:** FP16 (`FLOAT_CASTING`, `explicit_dequantize=True`, ~390 MB) is effectively lossless against PyTorch (`0.00054` max probability diff, `1.000` F1, 50/50 top-50 overlap).
   - **GPU precision:** Always `GpuOptions.Precision.FP32`. FP16 GPU activations overflow in EVA02 `LayerNorm`/`SwiGLU`, and INT8 quantization noticeably degrades rarer artist/character tags in the `1152 → 98,782` classifier head.
4. **Preprocessing & Sigmoid baked into the graph:**
   - **Input:** `float32[1, 448, 448, 3]` (`NHWC`, `RGB`, `[0.0, 1.0]`). The Android host composites alpha onto `padColorRgb`, resizes with aspect-preserving letterbox padding, and scales bytes to `[0.0, 1.0]`. The model graph handles `NHWC → NCHW` and ImageNet normalization (`mean=[0.485, 0.456, 0.406]`, `std=[0.229, 0.224, 0.225]`).
   - **Output:** `float32[1, 98782]` post-sigmoid probabilities.

---

## 4. Reproducible Local Conversion (`uv` + Python 3.12)

Convert directly from PyTorch on CPU (~30s, ~8 GB peak RAM, no TensorFlow required):

```bash
uv venv --python 3.12 .venv
uv pip install --python .venv/bin/python \
  --extra-index-url https://download.pytorch.org/whl/cpu \
  torch timm safetensors litert-torch litert-quantizer ai-edge-litert pillow
```

1. Wrap the model with `NHWC → NCHW` permute, ImageNet normalization, ≤4D-safe attention reshapes, and trailing `torch.sigmoid(logits)`.
2. Export FP32 graph via `litert_torch.convert(wrapper, (sample_nhwc,), delete_in_memory_params=True)`.
3. Compress weights to FP16 with `litert_quantizer.Quantizer` (`AlgorithmName.FLOAT_CASTING`, `num_bits=16`, `TensorDataType.FLOAT`, `explicit_dequantize=True`).
4. Verify zero `NaN`/`Inf`, static shapes, and parity against PyTorch with `ai_edge_litert.interpreter.Interpreter`, then generate `manifest.json` with exact byte counts and SHA-256 digests.
