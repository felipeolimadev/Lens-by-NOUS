# Poco X8 Pro: first device evidence and P0 changes

Source: owner-provided schema 1 device diagnostic JSON, December 9, 2026. No raw report or personal data committed.

## Measured
- MT6899, Mali-G720 MC8 r49p1, SDK 37. Java heap ceiling 256 MiB.
- Rear camera 0: 4096x3072 RAW_SENSOR, 10-bit white level 1023, OIS, f/1.5, 4.95 mm. Front camera 1: 2592x1944 RAW_SENSOR.
- Both report CameraX Night, Auto, Bokeh; no HDR or Face Retouch. Enumeration only; not bound or captured. JPEG_R available on both.
- Zero-DCE GPU: 58/57/54 ms inference; 534/73/71 ms wall. HVI returned synthetic output in 1396/585/559 ms. AdaptivePhotoNet unavailable. U2-Net returned no mask on synthetic input (not evidence of malfunction): 2300/150/132 ms.
- PSS initial 235176 KiB, max observed 964487 KiB, final 920104 KiB. These are cumulative process measurements, not isolated model footprints or actual peak memory.
- No recent reveals recorded. Persisted last photo metric 10282 ms, old FrequencySeparation label, is not evidence of new pipeline performance.

## Confirmed source issues and changes
- RAW cap 4 MP and minimum six frames excludes both advertised RAW streams. Rear six RAW16 frames require at least 144 MiB before row padding, exceeding 64 MiB retained budget. Do not raise cap without streaming/compact storage and native scratch profiling. Report size eligibility and estimated byte cost.
- Skip neural subject inference except plausible backlit scenes without detected face; use existing geometric fallback otherwise. Initial policy is provisional. Release heavyweight segmenter and HVI sessions after use; diagnostic benchmarks release each session and record PSS after release. Latency tradeoff: cold initialization may recur. Need actual follow-up measurements.
- AdaptivePhotoNet was bundledOnly but asset absent. Enable explicit optional installation through existing HTTPS + SHA-256 verification, pinned HF revision d699666a7ffccf68f36a9543a497d28e67f23a82 (same catalog SHA). Verify install and real inference. Do not silently download images or models.
- Diagnostic schema 2 identifies pipeline revision, new records and RAW size rejection. Added policy regression cases; full Android build and tests not run.

## Next evidence required
Install updated main via official android-vm. Install AdaptivePhotoNet from Settings. Capture at least a daylight scene, underexposed night, and backlit portrait, including portrait and landscape; finish each reveal. Run full lab and send JSON with nonempty recent_reveals. A separate photo diagnostic ZIP is optional if user consents to sending images.

P0: validate actual orientation and new pipeline; test Night and Auto binding separately before enabling automatic selection. Design streaming RAW fusion with bounded memory. P1: benchmark smaller matting model and native-resolution tiled NAFNet after resource gating, not blindly enable; use calibrated exposure/white balance evidence. P2: test actual JPEG_R gain maps and export preservation before enabling Ultra HDR. Do not claim HDR, RAW merging, or neural quality gains from synthetic availability alone.
