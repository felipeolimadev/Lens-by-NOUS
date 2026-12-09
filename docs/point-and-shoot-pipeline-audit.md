# Lens Auto: pipeline review and validation contract

## Goal and decision

Lens Auto is a natural point-and-shoot camera. A good frame may require no editing. The capture/ISP path, temporal RAW fusion, exposure and color management are more important than generative restoration. Keep the original and all analysis local. Do not send photographs or face data to external services.

Base: main at 022542c3ea28f5bd343273bf17b5060f12f2b0ec. This branch preserves the newer diagnostic ZIP implementation on main and carries forward capture rotation and face detection diagnostics. The earlier diagnostic branch diverged from this base; do not merge it blindly.

## Source audit

| Component | Finding | Auto decision |
|---|---|---|
| CameraX / Camera2 | JPEG is the baseline, RAW capture is a sequential follow-up rather than ZSL; scene may move | Keep JPEG fallback; sync target rotation; measure capture latency and motion on device |
| RAW merger | Native alignment / motion rejection / Wiener fusion, Kotlin demosaic and camera AWB/CCM, structural compatibility gate | Keep eligible route, verify with physical scenes; never claim exact equivalence to Google HDR+ |
| ML Kit | Face failure formerly indistinguishable from zero faces | Distinguish detection status; verify rotated and backlit portraits |
| U2-Net | Salient-object segmentation, not necessarily person matting | Use soft masks and geometry; benchmark MODNet on portraits |
| AdaptivePhotoNet | 21-parameter output previously reduced to exposure only; 10 scene scores uncalibrated | Use existing recipe renderer with bounded natural parameters; do not assume model scores are calibrated |
| Zero-DCE | Existing LiteRT runner and native curve processor were not invoked by default router | Reconnect for underexposure; analytical SCI-inspired fallback and overexposure route |
| IAT | Flattened gain repeats across native pixels and CCM unused; artifact placeholder | Not in Auto; validate output contract and spatial resampling before reactivation |
| Adaptive 3D LUT | Mixes each RGB value with itself; basis LUTs and correct interpolation absent | Not in Auto |
| PurePhoto / SPAN | 4x SR model placeholder, texture tile loop can repeat last tile, failed tiles may remain blank | Not in Auto; not a denoiser |
| CodeFormer | Restores plausible facial details, not necessarily authentic; unverified artifact, non-commercial upstream terms | Not in Auto |
| Depth Anything V2 | Eager inference and bokeh alter background; depth geometry not calibrated | Reserved for future explicit portrait mode |
| MobileFaceNet | Artifact placeholder; face identity metric cannot certify real skin detail | No generated facial restoration; optional validation only |
| HVI-CIDNet | Directly blending an upscaled proxy attenuates native high frequencies | Transfer bounded, bilinearly interpolated RGB correction only; true native denoising remains separate |
| QualityGate | Previously returned unsafe candidates, notes could misstate intensity | Apply safety blend and revalidate once, revert when rejected; sample native RGB delta; safety != aesthetic improvement |

## Auto route

1. Capture camera JPEG and use verified eligible RAW result when available.
2. Compute luminance statistics, noise, face detections, subject masks. Skip eager depth inference. Run parametric recipe only for low-contrast, non-noisy, normally exposed scenes without competing tonal routes.
3. Plan deterministic operations with an exhaustive skipped audit. Natural policy overrides the older Photonic proposal; original proposal remains available for regression comparison.
4. Prefer local fill over global lift in backlight; choose HVI or exposure curves, not an unconditional cascade. Use conservative chroma filtering before tone when indicated. No automatic bokeh, synthesis, face reconstruction or blind white balance from global LAB means.
5. Render original-resolution pixels, avoid full-resolution float tensors for chroma and HVI transfer; reuse existing native renderer for curves.
6. Validate against original JPEG, attempt one weaker candidate when indicated, otherwise preserve original. Preview/export operate on the same safe candidate. Log plan, actual operation outcomes, executed models, detector status, safety alpha and sampled native RGB delta.

Thresholds are engineering starting values, not calibrated measurements. The choice to prioritize fidelity over strong aesthetic changes is intentional. True denoising, motion blur, highlight clipping and white balance need acquisition-aware treatment; no model can recover information that was never captured.

## Research and next model trials

- Google HDR+ / RAW temporal processing: https://research.google/pubs/burst-photography-for-high-dynamic-range-and-low-light-imaging-on-mobile-cameras/
- CameraX vendor HDR/Night extensions (availability depends on actual device): https://developer.android.com/media/camera/camerax/extensions-api
- HDRNet bilateral grid / local affine transforms: https://groups.csail.mit.edu/graphics/hdrnet/ . Strong architecture candidate for learned native-resolution tone and color; verify implementation and checkpoints.
- AdaptivePhotoNet: https://huggingface.co/Phitran21/AdaptivePhotoNet-6M-ONNX . Verify training dataset terms, pinned artifact and recipe fidelity before release.
- Zero-DCE: https://huggingface.co/mlboydaisuke/zero-dce-litert . Model card identifies Zero-DCE, not necessarily Zero-DCE++; verify model version and preprocessing.
- HVI-CIDNet: https://huggingface.co/Fediory/HVI-CIDNet-Generalization .
- Priority neural denoising candidate: https://huggingface.co/litert-community/NAFNet-SIDD-width32-LiteRT . Card reports FP16 62.5 MB, NCHW 256x256, GPU results on Pixel 8a; no verified Poco result. Use native overlapped tiles with halo crop or normalized window; benchmark latency, memory, seams and noise/texture before enabling. Not installed in this branch.
- Priority portrait matting candidate: https://huggingface.co/litert-community/MODNet-LiteRT . Card reports 26 MB, NCHW 512x512, soft person alpha; compare against existing U2-Net on hair, backlight, dark skin, multiple people and non-human subjects. Not installed.
- Avoid CodeFormer in Auto: https://github.com/sczhou/CodeFormer/blob/master/LICENSE .
- Benchmark datasets: https://www.hdrplusdata.org/dataset.html ; https://abdokamel.github.io/sidd/ ; https://huggingface.co/datasets/yuukicammy/MIT-Adobe-FiveK . Review dataset licenses and splits; never upload user photos.

## Validation

Completed: source inspection, targeted GitHub writes, isolated Kotlin/JVM smoke test of PointAndShootChromaDenoise.kt matching Git blob 3d013670b4d585576bc3cd34e7eaede5a567430a. Constant input identity, zero strength identity, chroma outlier and alpha, and strong edge preservation all passed.

Added JUnit regression cases for policy, chroma filtering and diagnostic privacy. Full Gradle build, JUnit suite, Compose previews and Poco validation not run in this environment. Use official android-vm build and adb install -r; never clear app data.

On device, capture baseline OEM/CameraX and Lens frames in daylight, low-key night, moving night, mixed tungsten/daylight, backlit portrait, dark and light skin, bright sky, food, foliage and document. Use portrait/landscape and 180-degree rotations. Check EXIF, raw alignment, ghosting, clipping, noise, sharpness, skin hue, exact execution outcomes, peak heap/RSS, P50/P95 latency and thermal throttling. Evaluate near-identical output as a legitimate preserve decision only when the plan or safety outcome explains it. Compare A/B blind, not just SSIM; use full-res crops and SIDD/HDR+ reference data for objective metrics. Validate model-present and model-absent cases. Do not publish until build and device tests pass.

## Known limits

No new weights downloaded or validated on the target GPU. Capture extension negotiation, ZSL/RAW improvements, Ultra HDR gain map, calibrated color/white balance, neural denoising and explicit portrait/creative mode are follow-up work. The earlier inactive texture/LUT/face runners still exist for research but are deliberately excluded from Auto. Changes have not been merged into main.
