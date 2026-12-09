# Night model origin manifest

This manifest documents the two local runner contracts. The ONNX files under
`tools/output` are validation artifacts only. No checkpoint or converted model
is bundled in Android assets by this change.

## NAFNet-SIDD-width32

- Source: https://github.com/megvii-research/NAFNet
- Pinned source revision: `2b4af71ebe098a92a75910c233a3965a3e93ede4`
- Code licenses: NAFNet code is MIT; the pinned LICENSE also identifies
  included or derived BasicSR portions under Apache-2.0.
- Checkpoint: official README Google Drive file `NAFNet-SIDD-width32.pth`.
- Checkpoint SHA-256: `89c70e808d1783b6c07911306e106aaf0d4f7f3da8c61078b99ff7f8929a26f4`
- Checkpoint license: no separate pretrained-weight license or redistribution
  permission was established from the primary sources inspected. The runner
  therefore treats it as validation-only and does not bundle it.
- Contract: float32 NCHW `[1,3,H,W]`, H and W multiples of 16, output shape
  `[1,3,H,W]`. Android uses 512x512 edge-padded tiles with 32 pixels overlap.

## FC4 confidence-weighted pooling, fold 1

- Source: https://github.com/matteo-rizzo/fc4-pytorch
- Pinned source revision: `0189f6c2c3855019b71af0d380e7734b88afe149`
- Code license: MIT, as stated by the pinned repository LICENSE.
- Pretrained archive SHA-256: `a46f608011d1806ee66f7a0815ff58b5346774155bbc00d8bf187cbc67b826aa`
- Checkpoint: `trained_models/fc4_cwp/fold_1/model.pth`.
- Checkpoint SHA-256: `22f5760c9935f9a1010c9eecb7de6fc3f25d3dacf1bdd1d999d92eb08cff9d48`
- Checkpoint license: the repository documents the code license but does not
  state a separate pretrained-weight license in the pinned archive README.
  Redistribution remains blocked until checkpoint and dataset terms are
  confirmed.
- Contract: Android accepts an existing `LinearRgbFrame` as linear RGB, makes
  a 256x256 float32 NCHW proxy, and sends it directly to ONNX. The exported
  graph already contains `x ** (1/2.2)`, so Android does not gamma-encode it
  again. ONNX returns a normalized RGB illuminant `[1,3]`; gains are the
  inverse illuminant normalized by green, with epsilon and an 8x cap.

## Runtime policy

Both runners open `OrtSession` lazily on a dedicated single-thread dispatcher,
validate float32 tensor metadata and finite outputs, return null on missing
models or inference failure, and close a session only on that same dispatcher.
Cancellation is propagated so callers can fall back without leaving a partial
frame.
