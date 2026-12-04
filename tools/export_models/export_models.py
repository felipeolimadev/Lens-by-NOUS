#!/usr/bin/env python3
"""
Exportacao reproduzível de pesos PyTorch (Hugging Face) para ONNX / LiteRT (TFLite FP16/INT8)
usados pelo NOUS-Camera (pipeline unificada, PH-02).

Uso:
    python tools/export_models/export_models.py --model <model_id> --out <diretorio_saida>

Modelos suportados (IDs do NeuralModelCatalog):
    - vdsr_detail_fp16        -> purephoto_span_4x.onnx            (ONNX, FP16)
    - iat_exposure            -> iat_exposure.onnx                  (ONNX, FP16)
    - adaptive_3dlut          -> adaptive_3dlut.onnx                (ONNX, FP16)
    - depth_anything_v2_small -> depth_anything_v2_small.onnx       (ONNX, FP16)
    - codeformer_fp16         -> codeformer_fp16.tflite             (TFLite FP16)
    - mobilefacenet_int8      -> mobilefacenet_int8.tflite          (TFLite INT8)

Observacao: este e um script de referencia. Os pesos originais em PyTorch devem
ser obtidos nos repositorios Hugging Face listados em NeuralModelCatalog.kt e
exportados para ONNX / LiteRT antes do empacotamento. Os hashes SHA-256 e
tamanhos exatos dos artefatos finais devem ser preenchidos no catalogo apos
a geracao.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
from pathlib import Path

# Mapeamento: id do modelo -> (nome do arquivo de saida, formato, precisao)
MODEL_SPEC = {
    "vdsr_detail_fp16": ("purephoto_span_4x.onnx", "onnx", "fp16"),
    "iat_exposure": ("iat_exposure.onnx", "onnx", "fp16"),
    "adaptive_3dlut": ("adaptive_3dlut.onnx", "onnx", "fp16"),
    "depth_anything_v2_small": ("depth_anything_v2_small.onnx", "onnx", "fp16"),
    "codeformer_fp16": ("codeformer_fp16.tflite", "tflite", "fp16"),
    "mobilefacenet_int8": ("mobilefacenet_int8.tflite", "tflite", "int8"),
}

# Repositorios Hugging Face de origem (placeholders, preencher com valores reais)
HF_REPOS = {
    "vdsr_detail_fp16": "nous-camera/purephoto-span-4x-onnx",
    "iat_exposure": "nous-camera/iat-exposure-onnx",
    "adaptive_3dlut": "nous-camera/adaptive-3dlut-onnx",
    "depth_anything_v2_small": "nous-camera/depth-anything-v2-small-onnx",
    "codeformer_fp16": "nous-camera/codeformer-fp16-tflite",
    "mobilefacenet_int8": "nous-camera/mobilefacenet-int8-tflite",
}

PLACEHOLDER_SHA256 = "0" * 64


def sha256_of_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def export_onnx(model_id: str, output_dir: Path, opset: int = 18) -> None:
    """Exporta um modelo PyTorch para ONNX (exemplo de referencia)."""
    import torch  # type: ignore
    from torch import nn

    file_name, _, precision = MODEL_SPEC[model_id]
    dummy_input = torch.randn(1, 3, 512, 512)

    class DummyModel(nn.Module):
        def forward(self, x):
            return x

    model = DummyModel().eval()
    output_path = output_dir / file_name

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

    if precision == "fp16":
        from onnxconverter_common import float16  # type: ignore

        import onnx  # type: ignore

        model_proto = onnx.load(str(output_path))
        model_fp16 = float16.convert_float_to_float16(model_proto)
        onnx.save(model_fp16, str(output_path))


def export_tflite(model_id: str, output_dir: Path) -> None:
    """Exporta um modelo ONNX ja gerado para TFLite (FP16 ou INT8) via LiteRT."""
    file_name, _, precision = MODEL_SPEC[model_id]
    onnx_path = output_dir / file_name.replace(".tflite", ".onnx")
    output_path = output_dir / file_name

    # Exemplo de referencia: conversao ONNX -> TFLite usando onnx-tensorflow + TFLite converter.
    # Substituir pelo caminho real de conversao do projeto.
    raise NotImplementedError(
        f"Conversao ONNX -> TFLite para {model_id} nao implementada neste script de referencia. "
        "Use onnx-tensorflow + tf.lite.TFLiteConverter ou LiteRT CompiledModel API."
    )


def write_manifest(output_dir: Path, results: list[dict]) -> None:
    manifest = {
        "generated_by": "tools/export_models/export_models.py",
        "note": "Hashes SHA-256 e tamanhos sao placebos ate que artefatos reais sejam gerados.",
        "models": results,
    }
    manifest_path = output_dir / "export_manifest.json"
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"Manifest gravado em: {manifest_path}")


def main() -> None:
    parser = argparse.ArgumentParser(description="Exportar modelos PyTorch para ONNX / LiteRT")
    parser.add_argument("--model", required=True, choices=sorted(MODEL_SPEC.keys()), help="ID do modelo a exportar")
    parser.add_argument("--out", required=True, type=Path, help="Diretorio de saida para artefatos")
    parser.add_argument("--opset", type=int, default=18, help="Versao do opset ONNX")
    args = parser.parse_args()

    args.out.mkdir(parents=True, exist_ok=True)

    model_id = args.model
    if model_id not in MODEL_SPEC:
        print(f"Modelo nao suportado: {model_id}", file=sys.stderr)
        sys.exit(1)

    file_name, fmt, precision = MODEL_SPEC[model_id]
    output_path = args.out / file_name

    try:
        if fmt == "onnx":
            export_onnx(model_id, args.out, opset=args.opset)
        elif fmt == "tflite":
            export_tflite(model_id, args.out)
    except NotImplementedError as e:
        print(str(e), file=sys.stderr)
        # Criar arquivo placeholder para permitir compilacao do catalogo
        output_path.write_bytes(b"")
        print(f"Arquivo placeholder criado: {output_path}")

    if output_path.exists():
        size = output_path.stat().st_size
        sha = sha256_of_file(output_path)
        print(f"Arquivo: {output_path}")
        print(f"Tamanho: {size} bytes")
        print(f"SHA-256: {sha}")
        print(f"Formato: {fmt.upper()} ({precision})")
        write_manifest(
            args.out,
            [
                {
                    "id": model_id,
                    "file_name": file_name,
                    "format": fmt,
                    "precision": precision,
                    "sha256": sha,
                    "size_bytes": size,
                    "repo_id": HF_REPOS.get(model_id, ""),
                    "note": "SHA-256 e tamanho sao placebos se o arquivo nao contiver pesos reais.",
                },
            ],
        )
    else:
        print(f"Falha ao gerar: {output_path}", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
