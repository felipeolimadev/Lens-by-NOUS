# Bundled model assets

| File | Source | License | Size (bytes) | SHA-256 | Validation |
|---|---|---|---:|---|---|
| `depth_anything_v2_small.onnx` | [onnx-community/depth-anything-v2-small](https://huggingface.co/onnx-community/depth-anything-v2-small/blob/main/onnx/model_fp16.onnx) | Apache-2.0, inherited from Depth Anything V2 Small | 49,642,442 | `2df6223f206b5164e21f664ace61dabeb9bb6a49b8b5a3e00510b4807d0f5b04` | ONNX Runtime CPU; `pixel_values` float32 `[1,3,384,384]` produces `predicted_depth` float32 `[1,378,378]`; runner resizes to 384x384. |
| `zerodce_512_fp16.tflite` | [mlboydaisuke/zero-dce-litert](https://huggingface.co/mlboydaisuke/zero-dce-litert) | Apache-2.0 declared by model repository | 178,900 | `b440524026213a6e8c522232099ebb04ebb5b29c59ae90911df708e3208dbe0f` | TFLite FlatBuffer `TFL3` header; matches existing catalog SHA-256 and size. |
| `u2net_fp16.tflite` | [mlboydaisuke/U-2-Net-LiteRT](https://huggingface.co/mlboydaisuke/U-2-Net-LiteRT) | Apache-2.0 declared by model repository | 88,230,272 | `dd338f190a538ca3de9792b0b7617038cd56f8e440f38ff25da5554f32b9df2` | TFLite FlatBuffer `TFL3` header; matches existing catalog SHA-256 and size. |

The upstream filename says `model_fp16.onnx`, but inspected ONNX Runtime metadata reports float32 tensors. The local catalog retains the app's established filename `depth_anything_v2_small.onnx`. Zero-DCE and U2-Net repository cards declare Apache-2.0; confirm model-weight and training-dataset redistribution rights before a public/commercial release.
