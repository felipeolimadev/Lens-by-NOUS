# MI-GAN weights bundled by NOUS-Camera

- Model: `migan_pipeline_v2.onnx` (MI-GAN 512 Places2 pipeline)
- Source revision: [`andraniksargsyan/migan`, 406830d0fa60666da0071c342ad2fbc8f30c5c64](https://huggingface.co/andraniksargsyan/migan/tree/406830d0fa60666da0071c342ad2fbc8f30c5c64)
- Original project: [Picsart AI Research MI-GAN](https://github.com/Picsart-AI-Research/MI-GAN)
- Weights license: [LICENSE-WEIGHTS, MIT](https://github.com/Picsart-AI-Research/MI-GAN/blob/main/LICENSE-WEIGHTS)
- SHA-256: `6f1f3530a1a2324b19752018ce756088b07973cda8d7d890034ace5c8a48c40b`
- Size: 28,079,181 bytes
- ONNX contract: `image` uint8 `[1,3,512,512]` RGB, `mask` uint8 `[1,1,512,512]` (255 keep, 0 fill), `result` uint8 `[1,3,512,512]` RGB.

The upstream weights license explicitly permits use under MIT. The converted ONNX file is pinned to the author's model repository revision above; the runtime verifies its SHA-256 before loading. This model is not a general-purpose object detector. Automatic cleanup is gated by a separate conservative local salience check and only runs when the caller invokes `apply`.

Inference is CPU-only, serialized, and single-flight. The timeout defaults to a configurable 8-second cap, a fallback guard rather than a measured Android latency; device timing has not been run.

The tensor contract and CPU feasibility were exercised with procedural synthetic images in `%TEMP%/nous-migan-cpu-triage`. No personal photographs or network service were involved. Those results are not Android/ARM64 or photographic quality validation. No OCR is wired to the current analyzer; callers can pass a protected text mask. Without it, text-shaped or multiple aligned signals are treated conservatively as ambiguous, but a single glyph cannot be guaranteed to be recognized as text.
