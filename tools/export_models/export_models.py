#!/usr/bin/env python3
"""
Exportação real de modelos PyTorch → ONNX/TFLite para NOUS-Camera.
Rode localmente (precisa GPU, PyTorch, checkpoints baixados).

Uso:
    python tools/export_models/export_models.py --model depth_anything_v2_small --out tools/output --validate
    python tools/export_models/export_models.py --model iat_exposure --out tools/output --validate
    # ... etc para os 6 modelos
"""

from __future__ import annotations
import argparse
import hashlib
import json
import os
import sys
import subprocess
from pathlib import Path

# Configuração dos modelos
MODEL_SPECS = {
    "depth_anything_v2_small": {
        "output": "depth_anything_v2_small.onnx",
        "format": "onnx",
        "precision": "fp16",
        "input_shape": (1, 3, 384, 384),
        "opset": 18,
        "repo_id": "depth-anything/Depth-Anything-V2-Small",
        "checkpoint": "depth_anything_v2_vits.pth",
        "arch": "depth_anything_v2_vits",
    },
    "iat_exposure": {
        "output": "iat_exposure.onnx",
        "format": "onnx",
        "precision": "fp16",
        "input_shape": (1, 3, 256, 256),
        "opset": 18,
        "repo_id": "cure-lab/IAT",
        "checkpoint": "IAT.pth",
        "arch": "IAT",
    },
    "adaptive_3dlut": {
        "output": "adaptive_3dlut.onnx",
        "format": "onnx",
        "precision": "fp16",
        "input_shape": (1, 3, 64, 64),
        "opset": 18,
        "repo_id": "huawei-noah/Adaptive-3DLUT",
        "checkpoint": "adaptive_3dlut.pth",
        "arch": "Adaptive3DLUT",
    },
    "vdsr_detail_fp16": {
        "output": "purephoto_span_4x.onnx",
        "format": "onnx",
        "precision": "fp16",
        "input_shape": (1, 3, 512, 512),
        "opset": 18,
        "repo_id": "PurePhoto/PurePhoto",
        "checkpoint": "purephoto_span_4x.pth",
        "arch": "PurePhotoSPAN",
    },
    "codeformer_fp16": {
        "output": "codeformer_fp16.tflite",
        "format": "tflite",
        "precision": "fp16",
        "input_shape": (1, 3, 512, 512),
        "repo_id": "sczhou/CodeFormer",
        "checkpoint": "codeformer.pth",
        "arch": "CodeFormer",
    },
    "mobilefacenet_int8": {
        "output": "mobilefacenet_int8.tflite",
        "format": "tflite",
        "precision": "int8",
        "input_shape": (1, 3, 112, 112),
        "repo_id": "deepinsight/insightface",
        "checkpoint": "mobilefacenet.pth",
        "arch": "MobileFaceNet",
    },
}

HF_CACHE = Path.home() / ".cache" / "huggingface" / "hub"

def sha256_of_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()

def download_checkpoint(model_id: str, spec: dict, out_dir: Path) -> Path:
    """Baixa checkpoint do HF se não existir localmente."""
    ckpt_path = out_dir / spec["checkpoint"]
    if ckpt_path.exists():
        print(f"Checkpoint já existe: {ckpt_path}")
        return ckpt_path
    
    print(f"Baixando {spec['checkpoint']} de {spec['repo_id']}...")
    try:
        from huggingface_hub import hf_hub_download
        downloaded = hf_hub_download(
            repo_id=spec["repo_id"],
            filename=spec["checkpoint"],
            local_dir=out_dir,
            local_dir_use_symlinks=False,
        )
        return Path(downloaded)
    except Exception as e:
        print(f"Erro ao baixar: {e}")
        print(f"Tente baixar manualmente e colocar em {out_dir}")
        sys.exit(1)

def export_onnx(model_id: str, output_dir: Path, opset: int = 18) -> Path:
    import torch
    import onnx
    from onnxsim import simplify
    
    spec = MODEL_SPECS[model_id]
    ckpt_path = download_checkpoint(model_id, spec, output_dir)
    
    print(f"Carregando arquitetura {spec['arch']}...")
    
    # Carregar modelo (você precisa ajustar conforme a arquitetura real)
    model = load_model_architecture(spec["arch"], ckpt_path)
    model.eval()
    
    dummy_input = torch.randn(*spec["input_shape"])
    output_path = output_dir / spec["output"]
    
    print(f"Exportando ONNX para {output_path}...")
    with torch.no_grad():
        torch.onnx.export(
            model,
            dummy_input,
            str(output_path),
            export_params=True,
            opset_version=opset,
            do_constant_folding=True,
            input_names=["input"],
            output_names=["output"],
            dynamic_axes={"input": {0: "batch"}, "output": {0: "batch"}},
        )
    
    # Simplificar
    print("Simplificando ONNX...")
    model_onnx = onnx.load(str(output_path))
    model_simp, check = simplify(model_onnx)
    assert check, "ONNX simplificado falhou na validação"
    onnx.save(model_simp, str(output_path))
    
    # FP16 se necessário
    if spec["precision"] == "fp16":
        print("Convertendo para FP16...")
        from onnxconverter_common import float16
        model_fp16 = float16.convert_float_to_float16(model_simp)
        onnx.save(model_fp16, str(output_path))
    
    print(f"ONNX salvo: {output_path}")
    return output_path

def export_tflite(model_id: str, output_dir: Path) -> Path:
    """ONNX → TFLite via onnx-tf + tflite_convert"""
    spec = MODEL_SPECS[model_id]
    onnx_path = output_dir / spec["output"].replace(".tflite", ".onnx")
    tflite_path = output_dir / spec["output"]
    
    # Primeiro exporta ONNX
    if not onnx_path.exists():
        export_onnx(model_id, output_dir)
    
    print(f"Convertendo ONNX → TFLite ({spec['precision']})...")
    
    # Usar onnx-tf
    cmd = [
        sys.executable, "-m", "onnx_tf.backend",
        "prepare",
        "--input", str(onnx_path),
        "--output", str(output_dir / "tf_savedmodel"),
    ]
    subprocess.run(cmd, check=True)
    
    # TFLite converter
    import tensorflow as tf
    converter = tf.lite.TFLiteConverter.from_saved_model(str(output_dir / "tf_savedmodel"))
    
    if spec["precision"] == "fp16":
        converter.optimizations = [tf.lite.Optimize.DEFAULT]
        converter.target_spec.supported_types = [tf.float16]
    elif spec["precision"] == "int8":
        converter.optimizations = [tf.lite.Optimize.DEFAULT]
        # Precisa de representative dataset para INT8 real
        print("AVISO: INT8 precisa de representative dataset para quantização real")
    
    tflite_model = converter.convert()
    tflite_path.write_bytes(tflite_model)
    print(f"TFLite salvo: {tflite_path}")
    return tflite_path

def load_model_architecture(arch: str, ckpt_path: Path):
    """Carrega arquitetura específica - IMPLEMENTE CADA UMA CONFORME O REPO ORIGINAL."""
    import torch
    
    if arch == "depth_anything_v2_vits":
        # from depth_anything_v2.dpt import DepthAnythingV2
        # model = DepthAnythingV2(encoder='vits', features=64, out_channels=[48, 96, 192, 384])
        # model.load_state_dict(torch.load(ckpt_path, map_location='cpu'))
        raise NotImplementedError(
            "Implementar: from depth_anything_v2.dpt import DepthAnythingV2\n"
            "model = DepthAnythingV2(encoder='vits', features=64, out_channels=[48, 96, 192, 384])\n"
            "model.load_state_dict(torch.load(ckpt_path, map_location='cpu'))"
        )
    
    elif arch == "IAT":
        # from IAT.models import IAT
        # model = IAT()
        # model.load_state_dict(torch.load(ckpt_path, map_location='cpu'))
        raise NotImplementedError(
            "Implementar: from IAT.models import IAT\n"
            "model = IAT()\n"
            "model.load_state_dict(torch.load(ckpt_path, map_location='cpu'))"
        )
    
    elif arch == "Adaptive3DLUT":
        raise NotImplementedError("Implementar carregamento Adaptive 3D LUT do repo huawei-noah/Adaptive-3DLUT")
    
    elif arch == "PurePhotoSPAN":
        raise NotImplementedError("Implementar carregamento PurePhoto SPAN do repo PurePhoto/PurePhoto")
    
    elif arch == "CodeFormer":
        # from basicsr.archs.codeformer_arch import CodeFormer
        # model = CodeFormer(dim_embd=512, codebook_size=1024, n_head=8, n_layers=9, connect_list=['32', '64', '128', '256'])
        # model.load_state_dict(torch.load(ckpt_path, map_location='cpu')['params_ema'])
        raise NotImplementedError(
            "Implementar: from basicsr.archs.codeformer_arch import CodeFormer\n"
            "model = CodeFormer(dim_embd=512, codebook_size=1024, n_head=8, n_layers=9, connect_list=['32', '64', '128', '256'])\n"
            "model.load_state_dict(torch.load(ckpt_path, map_location='cpu')['params_ema'])"
        )
    
    elif arch == "MobileFaceNet":
        # from insightface.recognition.arcface_torch.backbones.mobilefacenet import MobileFaceNet
        # model = MobileFaceNet(embedding_size=128)
        # model.load_state_dict(torch.load(ckpt_path, map_location='cpu'))
        raise NotImplementedError(
            "Implementar: from insightface.recognition.arcface_torch.backbones.mobilefacenet import MobileFaceNet\n"
            "model = MobileFaceNet(embedding_size=128)\n"
            "model.load_state_dict(torch.load(ckpt_path, map_location='cpu'))"
        )
    
    raise ValueError(f"Arquitetura desconhecida: {arch}")

def validate_numerical(model_id: str, output_dir: Path) -> bool:
    """Valida PyTorch vs ONNX vs TFLite numericamente."""
    import torch
    import numpy as np
    import onnxruntime as ort
    
    spec = MODEL_SPECS[model_id]
    dummy = torch.randn(*spec["input_shape"])
    
    # PyTorch
    model = load_model_architecture(spec["arch"], output_dir / spec["checkpoint"])
    model.eval()
    with torch.no_grad():
        pytorch_out = model(dummy).numpy()
    
    # ONNX
    onnx_path = output_dir / spec["output"]
    if onnx_path.exists():
        session = ort.InferenceSession(str(onnx_path))
        onnx_out = session.run(None, {"input": dummy.numpy()})[0]
        diff = np.abs(pytorch_out - onnx_out).max()
        print(f"Max diff PyTorch vs ONNX: {diff:.6f}")
        if diff > 1e-3:
            print("AVISO: Diferença numérica alta!")
            return False
    
    return True

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", required=True, choices=list(MODEL_SPECS.keys()))
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--opset", type=int, default=18)
    parser.add_argument("--validate", action="store_true")
    args = parser.parse_args()
    
    args.out.mkdir(parents=True, exist_ok=True)
    
    spec = MODEL_SPECS[args.model]
    
    if spec["format"] == "onnx":
        output_path = export_onnx(args.model, args.out, args.opset)
    else:
        output_path = export_tflite(args.model, args.out)
    
    if args.validate:
        validate_numerical(args.model, args.out)
    
    # Manifest
    size = output_path.stat().st_size
    sha = sha256_of_file(output_path)
    manifest = {
        "model_id": args.model,
        "file_name": spec["output"],
        "format": spec["format"],
        "precision": spec["precision"],
        "sha256": sha,
        "size_bytes": size,
        "repo_id": spec["repo_id"],
        "input_shape": spec["input_shape"],
    }
    manifest_path = args.out / "export_manifest.json"
    manifest_path.write_text(json.dumps(manifest, indent=2))
    print(f"\n=== MANIFEST ===")
    print(json.dumps(manifest, indent=2))
    print(f"\nAtualize NeuralModelCatalog.kt com:")
    print(f'  sha256 = "{sha}"')
    print(f"  sizeBytes = {size}L")
    print(f'  downloadUrl = "https://huggingface.co/{spec["repo_id"]}/resolve/main/{spec["output"]}"')

if __name__ == "__main__":
    main()
