# Local restoration model

- Model: Qualcomm `Real-ESRGAN-General-x4v3` ONNX float export.
- Hugging Face source: `qualcomm/Real-ESRGAN-General-x4v3`, pinned to commit `fe119b62b7cb27c3fa5fd3d992122f8e5a3a52c4`, file `Real-ESRGAN-General-x4v3.onnx`.
- File: `Real-ESRGAN-General-x4v3.onnx`, 4,872,481 bytes.
- SHA-256: `bea98dff749104082449888501454b85a05ace135c89249599caec7ef2dace23`.
- License: Qualcomm AI Hub identifies the model as BSD-3-Clause, and the pinned Qualcomm model card lists `bsd-3-clause`. The upstream Real-ESRGAN BSD-3-Clause notice is included in `RESTORATION_REAL_ESRGAN_BSD-3-CLAUSE.txt`.
- Upstream implementation: [xinntao/Real-ESRGAN](https://github.com/xinntao/Real-ESRGAN), `realesr-general-x4v3` checkpoint. Qualcomm's card names the upstream implementation and documents 128x128 input, 1.21M parameters, and 4x output.
- Model use is local. The app performs no model download and sends no image data over the network.

## Runtime contract

The exported ONNX graph uses input `image` with shape `[1, 3, 128, 128]` and output `upscaled_image` with shape `[1, 3, 512, 512]`, both float32 NCHW in the range 0..1. It was loaded and run with ONNX Runtime's CPU execution provider. The Android adapter confines the session and inference to one dedicated thread.

Each call analyzes a proxy capped at 512 pixels on the long side, selects at most one 128x128 noise-dominant crop, performs one inference, and blends its result into that crop only. The result remains the original image size. Luma-only blending, a feathered crop boundary, a strength cap, a runtime cap, and a noise threshold reduce changes to color and already-good areas. The model can create plausible texture; it cannot recover the exact scene detail the sensor failed to record. Fine texture and faces may still gain false detail, so the normal automatic selection and quality gates must remain active.

## Synthetic CPU check

Deterministic 256x256 fixture, seed `20261207`, dark exposure multiplier `0.20`, additive Gaussian RGB noise `sigma=0.035`, two color regions, a 24-pixel line grid, and a small random-texture region. HVI-CIDNet ran first on CPU; Real-ESRGAN then ran once on a 128x128 crop selected from the HVI output. The same model output was blended at each tested strength.

| Result | PSNR vs. clean fixture | Flat-region error std | Line contrast in selected crop | Mean chroma change vs. HVI |
| --- | ---: | ---: | ---: | ---: |
| HVI baseline | 13.931 dB | 0.11537 | 0.21721 | 0 |
| HVI + local restoration, 0.25 | 13.973 dB | 0.11255 | 0.23446 | 0.000009 |
| HVI + local restoration, 0.35 | 13.989 dB | 0.11160 | 0.24136 | 0.000013 |
| HVI + local restoration, 0.55 | 14.017 dB | 0.10999 | 0.25516 | 0.000021 |

The stronger blend improved these fixture metrics further but was not promoted: it also increased line contrast, and this synthetic target cannot reveal whether a fine edge or texture would look fabricated in a real photograph. The production cap remains 0.35. CPU inference on this Windows host took 900 ms for the restoration crop in this run; this is a host measurement, not an Android benchmark. No Android device benchmark is claimed.
