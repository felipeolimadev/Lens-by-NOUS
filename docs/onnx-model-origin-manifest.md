# ONNX model origin manifest

This manifest covers the exported ONNX artifacts used only for local validation.
The Android runners are present without bundling either checkpoint.

## FC4 CWP fold 1

- Export: `tools/output/fc4_cwp_fold1.onnx`
- Export metadata: `tools/output/fc4_cwp_fold1.metadata.json`
- SHA-256: `7b1a729d47ae2de074fd8568072e4e50791c27601e929943b43e657607564cf0`
- Code source and revision: [matteo-rizzo/fc4-pytorch](https://github.com/matteo-rizzo/fc4-pytorch), revision `0189f6c2c3855019b71af0d380e7734b88afe149`
- Code license: the repository publishes an MIT license at [LICENSE](https://github.com/matteo-rizzo/fc4-pytorch/blob/0189f6c2c3855019b71af0d380e7734b88afe149/LICENSE).
- Checkpoint source: `trained_models.zip`, `trained_models/fc4_cwp/fold_1/model.pth`.
- Checkpoint status: the repository page documents the pretrained archive, but does not state a separate license for the checkpoint. Redistribution and APK bundling remain blocked until the checkpoint and dataset terms are confirmed in writing.

The export wrapper accepts linear RGB in `[0, 1]` and contains the documented
`x ** (1 / 2.2)` preprocessing. The Android runner must not apply that gamma
conversion a second time.

## NAFNet SIDD width 32

- Export: `tools/output/nafnet_sidd_width32.onnx`
- Export metadata: `tools/output/nafnet_sidd_width32.metadata.json`
- SHA-256: `664cd08b00fd63b5ad12f839e718c13e8a632833bc7ea702b94a7a209d528ba9`
- Code source and revision: [megvii-research/NAFNet](https://github.com/megvii-research/NAFNet), revision `2b4af71ebe098a92a75910c233a3965a3e93ede4`
- Code license: [NAFNet LICENSE](https://github.com/megvii-research/NAFNet/blob/2b4af71ebe098a92a75910c233a3965a3e93ede4/LICENSE) publishes MIT terms for the repository code and includes BasicSR Apache-2.0 text.
- Checkpoint source: the official README links `NAFNet-SIDD-width32.pth` from Google Drive, file id `1lsByk21Xw-6aW7epCwOQxvm6HYCQZPHZ`.
- Checkpoint status: the checkpoint license is not separately stated. The open upstream clarification request [NAFNet issue 194](https://github.com/megvii-research/NAFNet/issues/194) asks about commercial use, redistribution, converted ONNX forms, and SIDD terms. Until answered or replaced by written permission, redistribution and APK bundling remain blocked.

## Runtime policy

The runners resolve a model path lazily. Missing files, invalid contracts,
non-finite outputs, cancellation, or inference errors return the documented
fallback signal. RAW processing can therefore retain camera AWB and metadata
when FC4 is absent, and denoising can retain the input frame when NAFNet is
absent. No network download is performed by these runners.
