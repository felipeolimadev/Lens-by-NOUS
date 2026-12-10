# F10 — JPEG vertical slice: implementation evidence

Status: implemented, acceptance pending. Prior run 48635600758 passed the 16 initial unit tests, lint, assembly and package inventory. It did not include F10. Current F10 code is being validated by the next CI run.

## Scope and source
- Public Camera2 API, rear JPEG camera only, supported preview size <=2.1 MP and JPEG <=16 MP. First compatible rear ID is a provisional selection, not a proven main-lens identity.
- Preview + JPEG in one session. Continuous-picture AF if advertised, automatic template AE/AWB, no manual control. Preview transform uses the platform TextureView orientation behavior, aspect-fit and compensation described in [Android camera preview](https://developer.android.com/media/camera/camera2/camera-preview) and [resizable surfaces codelab](https://developer.android.com/codelabs/android-camera2-preview). Independently implemented fit transform; no upstream camera app code copied.
- Actor serializes effects of SessionMachine, checks generation and sequence, handles timeout and late resource closure. One in-flight still, two HAL ImageReader slots. Global 32 MiB app-owned JPEG payload ledger; HAL/GPU allocations are not included. JPEG copied once into bounded payload, no decode or recompression. IO executor writes a MediaStore IS_PENDING transaction; a matched shot already queued for saving may finish after the screen closes.
- Exact SENSOR_TIMESTAMP/image.timestamp equality before saving (see [CaptureResult](https://developer.android.com/reference/android/hardware/camera2/CaptureResult)). Failed/mismatched shots are not published as successful. No RAW yet, no multi-frame, no model inference.
- Local capture report schema lens-next-jpeg-probe-v1, bounded to last 200 completed attempts, includes generation/sequence, exposure and ISO when reported, timestamps, JPEG dimensions/bytes, elapsed ms, status, process-wide JPEG ledger snapshot. No photos, account, GPS, output URI or device serial in JSON. Duration begins at actor capture effect, not UI touch. This is not PSS or real GPU timing.

## Physical acceptance protocol
1. Install the newest successful Lens Next Lab APK. Verify original Lens remains installed and its data unchanged. CI debug key may differ across runner builds; do not uninstall original Lens. If Next update is incompatible, preserve its evidence before replacing experimental app.
2. Investigate cameras from home and export CameraInventory JSON. Then open JPEG lab. Observe actual preview and compare orientation/framing against OEM camera, including upright and landscape. Use bright, dim and backlit static scenes.
3. Capture at least 20 JPEGs (mix portrait/landscape); verify count and actual files under Pictures/LensNext; compare orientation in independent gallery. Check no duplicates or missing shots. Repeat background/foreground, rotate, exit during opening and after tapping shutter, revoke permission then reenter, and force camera busy if practical. Record explicit failures.
4. Export JPEG probe report before leaving each capture session. Reports are per-Activity session, not persisted across process death/rotation. Save both JSON reports and representative nonprivate photographs if willingly shared.
5. Evaluate timestamp matching, capture count, timing distributions and ledger closure; physical PSS/thermal remain F13. Confirm no leak/crash/ANR and actual combinations. Only then proceed to F11/F12 RAW stream negotiation and DNG.

## Known limits
No real hardware or visual screenshots in current CI. First JPEG session combination may be rejected by a HAL. Retry is manual after close; no silent substitution. No complete 3A convergence state machine, camera ID picker, zoom, flash, front lens, RAW or tested simultaneous streams. The lab uses library NousTheme and NousButton, not final viewfinder layout. Design System changes are not needed for these basic controls. Acceptance remains open until physical evidence and completed CI.
