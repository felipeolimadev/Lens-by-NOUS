# Laboratory: device diagnostics for Lens Auto

## User workflow

1. Synchronize the local workspace with origin/main. Build the full APK using the official android-vm workflow in AGENTS.md. Install as an update (adb install -r); do not clear app data.
2. Grant camera permission normally, then capture and reveal a few representative JPEG/RAW scenes in Lens: daylight, backlit portrait, dark night, moving scene, low-key night, indoor mixed light; include portrait and landscape orientation. The previous 12 successful reveals are kept as allowlisted technical metrics in private app storage.
3. Open Calibração e Hardware > Laboratório de diagnóstico. Run Executar diagnóstico completo; let the tests finish, then select Salvar relatório JSON. Choose Downloads in Android's document picker and attach Lens_Device_Diagnostics.json to the conversation.
4. Optionally run the inventory-only report if neural tests are slow or the device is hot. The Cancel button requests coroutine cancellation; native inference may finish the current call before cancellation is observed.
5. Use Limpar histórico de diagnóstico only if desired. It does not clear photographs, preferences or models.

## Contents and evidence boundaries

Schema v1 collects device/SoC/OS, RAM/heap/PSS snapshots, thermal status, Vulkan features, actual OpenGL driver strings and extension lists, public Camera2 sensor/stream metadata, RAW/burst capability, AE/AF/AWB, OIS, JPEG_R, dynamic-range profiles, Camera2 extension JPEG sizes and CameraX 1.5.1 extension availability (no session binding). Some devices no longer expose extensions to CameraX <= 1.5 since November 2026; report Camera2 separately.

Model inventory distinguishes catalog values, install state, and bundled asset presence; no claim of independent checksum verification. Full tests run three attempts on a synthetic 256x256 pattern for Zero-DCE (reported delegate vs analytical fallback), AdaptivePhotoNet, HVI and subject segmentation, with elapsed time and PSS after each attempt. Model absence is not an error requiring download. Tests are not photographs, nor representative of 12 MP tiled workloads.

Recent successful reveal records include source type, native dimensions, EXIF orientation/exposure/ISO/aperture/focal length, RAW payload presence and merge outcome, per-frame dimensions/stride/exposure/ISO/CFA/black-white levels/noise profile/AWB/CCM/motion and timestamp offsets, scene metrics, face count/status, adaptive inference status, quality report, output RGB delta and operation outcomes. No raw frame bytes, image pixels, face coordinates, source URI, GPS, serial, account, or absolute sensor timestamps. No network upload. The user explicitly exports via Android document picker. Existing photo diagnostic ZIP is a separate feature containing photographs; do not confuse the two.

## Follow-up decision gates

- P0: Compare Camera2 and CameraX extension availability, JPEG/RAW stream support, EXIF and orientation, RAW motion/offsets, and actual merge outcomes. Validate session binding and capture on device before switching default capture route.
- P1: Choose a verified neural denoiser only after memory/latency review; benchmark actual native-resolution tiles. Compare MODNet/U2-Net on real portraits. Calibrate exposure and white balance from test targets and real captures; never infer a sensor profile only from the model number.
- P2: Validate JPEG_R / Ultra HDR and gain map behavior, learned tonal rendering (HDRNet), sensor/lens profiles and quality acceptance.

## Validation status

Source edits committed directly to main at owner request. Full Android compilation, instrumentation, actual GPU benchmarks and camera session testing require android-vm and a physical device. Reported capability does not prove the extension can be bound or captures correctly.
