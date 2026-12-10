# F03: dependency and asset inventory, initial source audit
Base: f98fffd7e1bf0fb7cd730d588483fbf09dbf6c7b. Source tree inspected recursively; legacy APK metadata downloaded. Actual APK ZIP listing is not yet inspected, so F03 remains open.

| Legacy group | Next disposition |
|---|---|
| Shared Maven NOUS Design System + Compose BOM, UI, Material3, core/activity | Retain via verified published lock, no copied local tokens |
| CameraX / extensions / MLKit vision | Isolate legacy; use public Camera2 in new app, consider extension fallback after probe |
| ML Kit face, LiteRT + GPU, ONNX Runtime | Exclude from next initial module |
| OpenCV 4.10, CMake HDR+ JNI | Legacy only; revisit native math after F06 and M1 |
| Room, KSP, DataStore, Navigation3, Coil | Legacy only initially; add only as actual next requirements arise |
| ExifInterface, coroutines | Add when needed; not necessary for empty shell |
| Signing & build infrastructure | Keep legacy unchanged; separate experimental debug signing and no Releases. Temporary runner debug keys are not stable across runs. |

## Tracked binary weights
Git tree sizes and Git blob identifiers are source inventory, not independently recalculated SHA256. The four assets below have documented SHA256 in app/src/main/assets/models/MODEL_SOURCES.md. No weights will be copied into next.
| Path (under app/src/main/assets/models) | Bytes | Declared SHA256 | Decision |
|---|---:|---|---|
| depth_anything_v2_small.onnx | 49642442 | 2df6223f206b5164e21f664ace61dabeb9bb6a49b8b5a3e00510b4807d0f5b04 | Exclude; Small Apache2 declared, audit before reuse |
| hvi_cidnet_generalization.onnx | 8032991 | 448faa61764ef970f50c32ddf7f3ff6e501d471da5108b02346b8511ae9a38df | Exclude; MIT declared, optional future |
| u2net_fp16.tflite | 88230272 | dd338f190a538ca3de9792b20b7617038cd56f8e440f38ff25da5554f32b9df2 | Exclude; checkpoint rights unresolved |
| zerodce_512_fp16.tflite | 178900 | b440524026213a6e8c522232099ebb04ebb5b29c59ae90911df708e3208dbe0f | Exclude; noncommercial upstream conflict |

Other tracked files: models/2SQQO.onnx (50275441 bytes), models/iat_exposure.onnx (66820), models/purephoto_span_4x.onnx (1718958), tools/output/fc4_cwp_fold1.onnx (6840721), tools/output/hvi_cidnet_generalization.onnx (8032991), tools/output/nafnet_sidd_width32.onnx (134-byte pointer-like file, not verified as model). Exclude all; no assumption of redistribution permission or production bundling. AdaptivePhotoNet optional runtime download excluded. Legacy source retained untouched.

## Remaining evidence
Verify full legacy APK inventory and actual transitive graph; check next APK for no model assets, no legacy package classes/native imaging libraries, no INTERNET permission. Review full library transitive license list separately before publication. A clean next module can be drafted in parallel but acceptance of F04/F05 requires CI and physical co-installation.
