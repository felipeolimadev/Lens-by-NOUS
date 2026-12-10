# Architecture: bounded RAW-first engine

## Principle
Own the path from capture intent to exported image. Do not build a single post-JPEG orchestrator or replace it with a single giant Camera2 controller. Compose is independent from pixels. Prefer simple reproducible algorithms first, research features after measured bottlenecks.

## Proposed module graph (names provisional)
```mermaid
flowchart TD
  UI[app / NOUS Compose] --> API[imaging-api]
  UI --> STORE[photo-store]
  API --> CO[CaptureCoordinator]
  CO --> CAP[camera2-backend]
  CO --> PLAN[capture-planner]
  CO --> Q[bounded processing queue]
  CAP --> BUF[frame-pool + metadata matcher]
  BUF --> Q
  Q --> ISP[imaging-core]
  ISP --> GPU[imaging-gles]
  ISP --> CPU[imaging-cpu reference]
  ISP --> CHECK[quality + provenance]
  CHECK --> STORE
  REPLAY[replay-cli / fixtures] --> ISP
```
Start as isolated packages :app/next and pure :imaging-core JVM + small NDK library if needed; split Gradle modules only when boundaries stabilize. No dependency on legacy ModelRouter, no Android dependency in pure math, no dependency on UI in engine. Keep dependency DAG explicit. Prefer stable current toolchain pinned via NOUS build infra, no unrelated upgrades.

## Contracts
- CameraDescriptor: stable session camera ID, lens facing, physical IDs, active array/crop, focal lengths, intrinsics, CFA, orientation, ranges, supported stream specs, capability confidence (advertised/tested/failed).
- SessionPlan: camera ID, preview/analysis/capture format sizes, dynamic range, physical camera selection, target FPS, candidate fallback order; immutable, generation ID.
- CaptureIntent: monotonic shutter timestamp, framing/zoom, focus point, requested mode, target output, latency and memory budget.
- FrameMetadata: sensor timestamp/timebase, frame number, exposure, ISO, black/white levels, CFA and crop, shading map/applied flag, color transforms/gains, noise model, OIS, gyro window, orientation. Optional values remain unknown, no invented defaults unless clearly marked.
- FrameLease: explicit owner, stride/pixel format, plane lengths, timestamp, byte cost, close exactly once; no access after close. Bounded pool and ownership transfer. Native allocations use RAII. No full-size ByteArray duplication. A GPU fence owns lifetime until completion.
- Burst: ordered immutable references, selected anchor, exposure ratios, admission/rejection reasons, source identity. Never combine different shutter sessions/cameras accidentally.
- LinearFrame: sensor-linear CFA or scene-linear RGB in known working space, black subtraction state, white level, exposure reference, validity/saturation mask, variance map/coefficients. Distinguish normalized sensor value, radiance proxy, display-linear and encoded sRGB. Type/format tags mandatory.
- RenderResult: SDR pixels and optional HDR linear counterpart, geometry transform, per-stage times, effective backend, calibration ID, fallback/rejected tiles, provenance and hash.
- CaptureResult: success with durable URI or recoverable failure; fallback explicitly identified. Legacy JPEG is separate comparison asset, not ground truth.

## State and lifecycle
Single session actor serializes open/configure/close/capture/reconfigure; callbacks tagged with generation ID; stale callbacks release image. States Closed/Opening/Configuring/Preview/Capturing/Closing/Failure; processing runs independently on bounded queue (initial max 1 in-flight + one pending only if budget permits). StateFlow immutable UI snapshots. IO dispatcher for storage, single camera handler/executor, GPU dedicated thread/context, CPU pool bounded. Cancellation on lifecycle switch, timeout or session failure propagates; no work touches destroyed surfaces. Never block main thread on fences or files. Permission and camera disconnect cleanly release all resources.

## Routing
1. Try a measured simultaneous preview+RAW+JPEG combination; fallback preview+RAW with JPEG generated from that RAW, or preview+JPEG/YUV from same shutter. Do not assume combos supported.
2. Choose OEM extension session only if probed and warranted; never concurrently run unsupported sessions or claim raw access inside vendor extension.
3. A single RAW frame is valid result. Burst count from scene, motion, time and budget. If alignment fails, preserve anchor and render it.
4. Stage graph: acquire -> match metadata -> normalize -> align -> merge -> demosaic -> calibrated color -> spatial denoise -> tone/gamut -> output encode. Exact order of lens shading and color depends on noise model propagation; document per backend.
5. Quality checks stage-specific, not compare every RAW-developed output to OEM JPEG using a single SSIM. Validate input integrity, alignment residual, variance, clipping, color, transform geometry and final rendering. Degrade gracefully, prefer last verified stage rather than revert blindly.
6. Optional enhancements are separate post-ISP plugins only after M4 and release gate; no required model runtime or downloads in core.

## Storage
Capture transaction with temporary files and atomic rename/MediaStore IS_PENDING; EXIF/DNG orientation consistent, ICC/color metadata correct, file size/checksum validated, permission errors surfaced. Database migration additive; don't clear existing gallery, preserve originals. App-private diagnostic artifacts expire by explicit retention policy, can be manually removed, opt-in export redacts identifiers/GPS/paths. Test app ID suffix .next and private storage separate from legacy; stable signing unchanged; never publish on main until authorized.

## Observability and testing
Stage spans shutter intent, request submit, exposure timestamps, last frame, anchor selection, normalize, align, merge, demosaic, color, tone, encode, media publish; wall/CPU/GPU completion separately. Buffer bytes high-watermark + Java/native/GPU estimates/PSS, thermal, dropped/matched frames, fallback code. JSON versioned and machine-readable with safe fields. Replay uses same pure stages and kernel parameters, not Python facsimile for final acceptance. Reference CPU double/float32, GPU tolerance agreed per stage (not universal byte equality); deterministic seed and fixed reduction order where practical. Test vectors include odd sizes, Bayer phase shifts, padded strides, invalid metadata, nonfinite numbers, huge dimensions, discontinuities. Device emulator validates lifecycle only, not sensor/ISP quality.

## Migration
No fork wholesale. Leave legacy sources untouched at first; new code in isolated source set or package. Inventory and remove dead dependencies only after next path works; prefer delete from new variant rather than erase history. M0 lab -> M1 single RAW -> M2 burst -> M3 GPU -> M4 auto -> M5 parity/competition. Each milestone merge gated, no release or promotion from this branch by default.
