# Imaging algorithms and GPU execution

## Reference pipeline
Build CPU reference first on small fixtures. All operations must declare domain, input/output units, boundary handling, precision and metadata. Preserve linear headroom until output. Avoid converting RAW to 8-bit bitmap prematurely.

| Stage | Minimal method | Advanced candidate / acceptance |
|---|---|---|
| Normalize | per-CFA black subtraction, white normalization, bad pixel check, crop/phase, lens shading exactly once | dynamic black/white, per-channel noise propagation; flat field and clipping tests |
| Exposure match | scale by actual integration/gain estimate, reject inconsistent metadata | robust photometric registration, saturation masks; calibrated exposure step chart |
| Anchor | shutter proximity, sharpness, saturation, motion | gyro prior and regional confidence; no over-reliance on one global metric |
| Alignment | coarse-to-fine translation/block matching on green/luma proxy | pyramid LK, gyro homography, rolling-shutter correction if calibrated; residual/occlusion and CFA-aware resample |
| Merge | weighted mean with robust residual/outlier rejection, anchor fallback by tile | inverse variance weighting, Wiener or multiscale shrinkage after measured benefit; motion deghost and confidence map |
| Demosaic | bilinear baseline with CFA crop phase | edge-aware/Malvar-He-Cutler style from independent source; test zipper/false color, quad Bayer only if metadata supports |
| Color | white balance per CFA + camera matrices to XYZ/working RGB; correct illuminant interpolation | measured CCM/ColorChecker, chromatic adaptation, gamut compression; never double apply HAL gains |
| Spatial denoise | calibrated variance-dependent edge-aware filter in linear domain | multiscale luma/chroma, noise-vs-texture tradeoff; no generative reconstruction |
| Tone | monotonic shoulder/toe and highlight protection, scene-adaptive midtone | local tone mapping with halos/gamut guard and exposure-intent preservation; use SafeTonalCurve only SDR fallback |
| Output | sRGB JPEG with correct EXIF | scene-linear DNG where semantics valid, Ultra HDR paired SDR/HDR, optional SR after baseline |

## Numerical design
Shot/read variance model per channel in normalized linear units: var(x)=a*x+b where coefficients come from SENSOR_NOISE_PROFILE or calibrated flats. Correct for black level, gain, exposure scaling and shading multiplication (variance scales by gain²). For independent samples, weighted mean variance sum(w_i² sigma_i²)/(sum w_i)². Interpolation and temporal correlation violate independence; track uncertainty, empirical calibration; do not promise 1/sqrt(N) at edges or moving objects. Use clipped/invalid masks before merge. Reference synthetic Gaussian+Poisson simulation with seeded noise and known shift/exposure; report actual photo noise separately. SNR in dB defined 20log10(mean/std) on matched exposure patches; no global "noise score" as proof.

## Native memory layout
Process tiled CFA/linear RGB with halo appropriate to kernel and pyramid footprint; never cut borders without overlap. Stream input, retain anchor and incremental accumulators within budget, release borrowed frames. Initial 256/512 tile experiments; compute per-tile halo, stride and peak including scratch, not magic sizes. Avoid full-res RGB float arrays per candidate; consider half precision storage after validating float32 reference; accumulators float32 or wider if needed. Track transient and persistent buffers separately. If full-res algorithm impossible within budget, use safe fallback, not silent downscale. Compare tile vs full reference on manageable fixture, max/mean error and seams.

## GPU strategy
1. Probe GLES version, compute support, image load/store, texture sizes/formats, integer/FP16 renderability, workgroup limits, extensions, GPU timing support; smoke test actual formats on Mali and Adreno. EGL context single owner; shader compilation cache keyed by driver/source with invalidation; recover context loss.
2. Start GLES compute or fragment passes with measured compatibility. Use integer RAW / normalized textures, explicit barrier/fence, avoid readback between passes. Buffer import via AHardwareBuffer/EGLImage only if supported and verified; fallback staging copy. Profile transfer, dispatch, fence, readback separately. No performance claims based on enqueue time.
3. GPU CPU reference parity: random/adversarial images, exact integer unpack; float tolerances preregistered by stage, exposure/color errors and edge differences measured. No blanket tolerance to hide failures. Check shader precision, coordinates, CFA, odd sizes, tile edge, negative/highlight range, nonfinite.
4. Vulkan spike only if GLES bottleneck/driver issue measured; compare end-to-end on same input, complexity, binary size and maintenance, not theoretical FLOPS. Avoid two production GPU stacks until justified.
5. Thermal adaptation reduces queue depth/frames or falls back; record backend and reason. Profile sustained sequences with Android Performance Analyzer/AGI/Perfetto; no root requirement.
## Quality policy
No reference to OEM JPEG as truth for RAW exposure. Stage invariants: dimensions, metadata, saturation masks, color matrix finite, merge effective sample count/confidence, motion rejection and output headroom. Final JPEG guard P1 can serve SDR post-edit checks, not RAW gate wholesale; validate local artifacts, compare matched-luminance crops. Safe fallback single RAW or OEM JPEG for same shutter when available. Explicit creative intent; do not lift silhouettes, preserve lights' color, avoid excessive denoise/wax and oversharpen halos. Highlight reconstruction only where at least one unsaturated channel/frame supplies evidence; otherwise monotonic shoulder and no false detail.
## Optional research queue
HVI SICE/Generalization only after RAW pipeline baseline and license gate, as explicit low-light JPEG restoration experiment; LiteIE/SCI/IAT/DarkIR no default integration. HDRNet bilateral grid candidate for fast tone mapping, not exposure acquisition. SR via real subpixel evidence, compare with single frame and Lanczos; prohibit hallucination. Depth/segmentation for explicit portrait later, calibrated geometry, model provenance, face identity not a guarantee. All new models must beat deterministic control on held-out data with matched exposure and resource budget.
