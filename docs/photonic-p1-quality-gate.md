# Photonic P1 — exposure-aware quality gate

Pipeline revision: `auto-poco-p1-photometric-v1`.

## Evidence and problem

The December 9 user-provided nine-scenario benchmark showed 1 effective chroma
denoise, 5 no-op plans and 3 exposure candidates rejected by quality validation.
The night, artificial-light and monochrome portrait samples had LF-SSIM 0.88030,
0.91948 and 0.90147 respectively. The logged rejection was the global sharpness
delta. The old validator passed zero rather than actual mean luminance into its
brightness-normalized Laplacian variance. The previous orchestrator attempted
only one attenuation and then reverted. A high structural-similarity value
alone does not prove adequate exposure or optical fidelity.

## Research basis (not claims of an exact published metric implementation)

- Wang et al., Image Quality Assessment: From Error Visibility to Structural
  Similarity, IEEE TIP 2004, doi:10.1109/TIP.2003.819861:
  https://eceweb.uwaterloo.ca/~z70wang/publications/ssim.html
- Xue et al., Gradient Magnitude Similarity Deviation, IEEE TIP 2014,
  doi:10.1109/TIP.2013.2293423:
  https://pubmed.ncbi.nlm.nih.gov/26270911/
- Guo et al., Zero-Reference Deep Curve Estimation for Low-Light Image Enhancement,
  CVPR 2020, doi:10.1109/CVPR42600.2020.00185:
  https://ieeexplore.ieee.org/document/9157813/
- Mertens et al., Exposure Fusion, doi:10.1111/j.1467-8659.2008.01171.x:
  https://www.tommertens.com/old-academic/exposure_fusion/index.html

These motivate separating illumination, spatial consistency and detail, checking
exposure direction, and retaining chromaticity. The implementation is a bounded
heuristic, not SSIM, GMSD or an aesthetic ground truth estimator. Numerical
thresholds are initial engineering defaults, subject to held-out paired and
device validation.

## Implementation

- Keep the 256-side LF-SSIM as comparable diagnostic telemetry. Evaluate intended
  exposure/tonal operations using local positive affine fits to smoothed luma,
  weighted correlation, signed gradient agreement and edge retention on a
  separate 512-side proxy. Non-tonal plans keep the old LF-SSIM requirement.
- Check normalized detail energy, excess high-frequency noise in flat tiles,
  fraction of heavily corrupted flat tiles, shadow/highlight clipping,
  single-channel clipping, chromaticity drift and monochrome preservation.
  Check expected exposure direction/range; reject ineffective dark-image gains.
  Correct brightness input to the legacy Laplacian variance.
- Skin hue guard uses a bounded proxy to locate problematic face regions, then
  corrects full-resolution scanlines. Highlight guard also works in scanlines.
  Do not claim embedding validation when embeddings are unavailable. No generative
  faces, bokeh, texture or global AWB is newly enabled.
- Search descending validated strengths 1.0, .75, .50, .25, .125. The first
  passing grid point is selected; this is not a continuous optimum. No rejected
  candidate is exported as a production image. If all fail and global exposure
  correction is indicated, try bounded deterministic curve strengths .65, .35,
  .18. Each must pass the same gate. No fallback for intentionally dark scenes,
  RAW-derived data or portrait-only selective fill.
- Fallback uses common channel gain, black preservation and a headroom shoulder.
  It cannot recover clipped or absent sensor information. Darkening is only
  selected for a broad overexposure signal, not clipped sky or white objects
  alone. Preserve well-lit portraits on intentionally dark backdrops.
- Record all trials, metrics, explicit rejection reasons and final operation
  outcome. Retain the previous result until replay succeeds.
- Imported benchmark samples with an older pipeline revision can be replayed
  from their exact saved originals, without a second network download. Export
  schema 3 includes optional `candidate-before-gate.jpg` (unchecked router
  preview, max side 1024, not a production output), plus final original/processed
  pair and metrics. Only benchmark runs request the preview. Real capture
  provenance is unchanged and RAW/camera behavior is not simulated.

## Validation and remaining limits

Local isolated JVM checks compiled the exact new PhotometricQuality and
SafeTonalCurve sources (verified blob hashes) and exercised legitimate exposure,
flattening, shifted edges, blur, flat noise and monochrome color drift. On
512-side proxies from the three rejected benchmark originals, the deterministic
curve at .65 gave source/candidate mean luma night .21847/.37571,
artificial-light .20945/.36930, monochrome portrait .27211/.41214. All passed
the isolated structure/texture/color checks with zero net channel-clipping
increase. These are proxy-only curve experiments, not full Android gate or neural
model results. The monochrome portrait and stylized colored lighting may
legitimately be preserved by scene policy instead.

Unit tests added for photometric metrics, bounded fallback and scene routing.
CI must compile, run tests and lint, verify signature and publish APK. Then rerun
the same nine images on Poco and compare candidate/output, selected strength,
latency, native peak PSS and clipping. Do not claim calibrated thresholds or
improved device output before this replay. Proxy analysis cannot catch all
full-resolution halos or artifacts. A separate held-out paired evaluation (e.g.
LOL/LOL-v2, subject to redistribution permission) and controlled synthetic
degradations with reference images are still needed. RAW streaming, native Night
extensions and additional neural models are independent work.
