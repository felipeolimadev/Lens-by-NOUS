#!/usr/bin/env python3
"""Export the official HVI-CIDNet Generalization model to ONNX.

The exporter downloads the official source and weights when they are not
provided explicitly, writes a dynamic NCHW ONNX model, and validates it with
ONNX Runtime on two deterministic spatial sizes. The exported input is an RGB
tensor in [0, 1], matching the official evaluation path.

Example:
    python tools/export_night_models.py --output-dir tools/output
"""

from __future__ import annotations

import argparse
import hashlib
import json
import platform
import subprocess
import sys
import tempfile
import zipfile
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import numpy as np
import torch
from torch import nn
from torch.nn import functional as F


SOURCE_REPOSITORY = "https://github.com/Fediory/HVI-CIDNet.git"
SOURCE_REPOSITORY_URL = "https://github.com/Fediory/HVI-CIDNet"
WEIGHTS_REPOSITORY = "Fediory/HVI-CIDNet-Generalization"
WEIGHTS_FILE = "model.safetensors"
MODEL_FILENAME = "hvi_cidnet_generalization.onnx"
METADATA_FILENAME = "hvi_cidnet_generalization.metadata.json"
VALIDATION_FILENAME = "hvi_cidnet_generalization.validation.json"
PI = 3.141592653589793

NAF_SOURCE_REPOSITORY = "https://github.com/megvii-research/NAFNet.git"
NAF_SOURCE_REPOSITORY_URL = "https://github.com/megvii-research/NAFNet"
NAF_SOURCE_REVISION = "2b4af71ebe098a92a75910c233a3965a3e93ede4"
NAF_CHECKPOINT_ID = "1lsByk21Xw-6aW7epCwOQxvm6HYCQZPHZ"
NAF_CHECKPOINT_NAME = "NAFNet-SIDD-width32.pth"
NAF_MODEL_FILENAME = "nafnet_sidd_width32.onnx"
NAF_METADATA_FILENAME = "nafnet_sidd_width32.metadata.json"
NAF_VALIDATION_FILENAME = "nafnet_sidd_width32.validation.json"

FC4_SOURCE_REPOSITORY = "https://github.com/matteo-rizzo/fc4-pytorch.git"
FC4_SOURCE_REPOSITORY_URL = "https://github.com/matteo-rizzo/fc4-pytorch"
FC4_SOURCE_REVISION = "0189f6c2c3855019b71af0d380e7734b88afe149"
FC4_WEIGHTS_ARCHIVE = "trained_models.zip"
FC4_FOLD = 1
FC4_MODEL_FILENAME = "fc4_cwp_fold1.onnx"
FC4_METADATA_FILENAME = "fc4_cwp_fold1.metadata.json"
FC4_VALIDATION_FILENAME = "fc4_cwp_fold1.validation.json"
MANIFEST_FILENAME = "night_models.manifest.json"


def sha256_of_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def run_checked(command: list[str], cwd: Path | None = None) -> str:
    result = subprocess.run(
        command,
        cwd=cwd,
        check=True,
        text=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
    )
    return result.stdout.strip()


def resolve_source(source_dir: Path | None, revision: str, work_dir: Path) -> tuple[Path, str]:
    if source_dir is not None:
        source_dir = source_dir.resolve()
        if not (source_dir / "net" / "CIDNet.py").is_file():
            raise FileNotFoundError(f"official source not found under {source_dir}")
        try:
            commit = run_checked(["git", "rev-parse", "HEAD"], cwd=source_dir)
        except (OSError, subprocess.CalledProcessError):
            commit = "provided-local-source"
        return source_dir, commit

    checkout = work_dir / "HVI-CIDNet"
    run_checked(["git", "clone", "--depth", "1", "--branch", revision, SOURCE_REPOSITORY, str(checkout)])
    commit = run_checked(["git", "rev-parse", "HEAD"], cwd=checkout)
    return checkout, commit


def fetch_weights(revision: str, cache_dir: Path) -> dict[str, Any]:
    from huggingface_hub import HfApi, hf_hub_download

    cache_dir.mkdir(parents=True, exist_ok=True)
    config_path = Path(
        hf_hub_download(
            repo_id=WEIGHTS_REPOSITORY,
            filename="config.json",
            revision=revision,
            cache_dir=str(cache_dir),
        )
    )
    weights_path = Path(
        hf_hub_download(
            repo_id=WEIGHTS_REPOSITORY,
            filename=WEIGHTS_FILE,
            revision=revision,
            cache_dir=str(cache_dir),
        )
    )
    info = HfApi().model_info(WEIGHTS_REPOSITORY, revision=revision)
    config = json.loads(config_path.read_text(encoding="utf-8"))
    return {
        "config": config,
        "config_path": config_path,
        "weights_path": weights_path,
        "revision_requested": revision,
        "revision_resolved": info.sha,
        "weights_size_bytes": weights_path.stat().st_size,
        "weights_sha256": sha256_of_file(weights_path),
    }


class ExportableRGBHVI(nn.Module):
    """ONNX-friendly equivalent of the official RGB_HVI module.

    The reference implementation writes into tensors with boolean indexing.
    This implementation keeps the same branch priority using nested where
    operations, so dynamic height and width remain exportable.
    """

    def __init__(self, reference: nn.Module, alpha_s: float, alpha_i: float) -> None:
        super().__init__()
        self.density_k = reference.density_k
        self.alpha_s = float(alpha_s)
        self.alpha = float(alpha_i)
        self.gated = True
        self.gated2 = True

    def HVIT(self, image: torch.Tensor) -> torch.Tensor:
        eps = 1e-8
        value = image.amax(dim=1)
        image_min = image.amin(dim=1)
        denominator = value - image_min + eps
        red_max = image[:, 0] == value
        green_max = image[:, 1] == value
        blue_max = image[:, 2] == value
        hue_red = (image[:, 1] - image[:, 2]) / denominator
        hue_green = 2.0 + (image[:, 2] - image[:, 0]) / denominator
        hue_blue = 4.0 + (image[:, 0] - image[:, 1]) / denominator
        hue = torch.where(blue_max, hue_blue, torch.zeros_like(value))
        hue = torch.where(green_max, hue_green, hue)
        hue = torch.where(red_max, hue_red, hue)
        hue = torch.where(image.amin(dim=1) == value, torch.zeros_like(hue), hue)
        hue = torch.remainder(hue, 6.0) / 6.0

        saturation = (value - image_min) / (value + eps)
        saturation = torch.where(value == 0, torch.zeros_like(saturation), saturation)
        k = self.density_k.to(dtype=image.dtype)
        color_sensitive = (torch.sin(value * (0.5 * PI)) + eps).pow(k)
        h_channel = color_sensitive * saturation * torch.cos(2.0 * PI * hue)
        v_channel = color_sensitive * saturation * torch.sin(2.0 * PI * hue)
        return torch.cat(
            [h_channel.unsqueeze(1), v_channel.unsqueeze(1), value.unsqueeze(1)], dim=1
        )

    def PHVIT(self, image: torch.Tensor) -> torch.Tensor:
        eps = 1e-8
        h_channel, v_channel, intensity = image[:, 0], image[:, 1], image[:, 2]
        h_channel = torch.clamp(h_channel, -1.0, 1.0)
        v_channel = torch.clamp(v_channel, -1.0, 1.0)
        intensity = torch.clamp(intensity, 0.0, 1.0)
        k = self.density_k.to(dtype=image.dtype)
        color_sensitive = (torch.sin(intensity * (0.5 * PI)) + eps).pow(k)
        h_channel = torch.clamp(h_channel / (color_sensitive + eps), -1.0, 1.0)
        v_channel = torch.clamp(v_channel / (color_sensitive + eps), -1.0, 1.0)
        hue = torch.remainder(torch.atan2(v_channel + eps, h_channel + eps) / (2.0 * PI), 1.0)
        saturation = torch.clamp(torch.sqrt(h_channel**2 + v_channel**2 + eps) * self.alpha_s, 0.0, 1.0)
        intensity = torch.clamp(intensity, 0.0, 1.0)

        hi = torch.floor(hue * 6.0)
        fraction = hue * 6.0 - hi
        p = intensity * (1.0 - saturation)
        q = intensity * (1.0 - fraction * saturation)
        t = intensity * (1.0 - (1.0 - fraction) * saturation)
        red = torch.where(hi == 0, intensity, torch.zeros_like(intensity))
        green = torch.where(hi == 0, t, torch.zeros_like(intensity))
        blue = torch.where(hi == 0, p, torch.zeros_like(intensity))
        red = torch.where(hi == 1, q, red)
        green = torch.where(hi == 1, intensity, green)
        blue = torch.where(hi == 1, p, blue)
        red = torch.where(hi == 2, p, red)
        green = torch.where(hi == 2, intensity, green)
        blue = torch.where(hi == 2, t, blue)
        red = torch.where(hi == 3, p, red)
        green = torch.where(hi == 3, q, green)
        blue = torch.where(hi == 3, intensity, blue)
        red = torch.where(hi == 4, t, red)
        green = torch.where(hi == 4, p, green)
        blue = torch.where(hi == 4, intensity, blue)
        red = torch.where(hi == 5, intensity, red)
        green = torch.where(hi == 5, p, green)
        blue = torch.where(hi == 5, q, blue)
        rgb = torch.cat([red.unsqueeze(1), green.unsqueeze(1), blue.unsqueeze(1)], dim=1)
        return rgb * self.alpha


class ExportWrapper(nn.Module):
    def __init__(self, model: nn.Module, gamma: float) -> None:
        super().__init__()
        self.model = model
        self.gamma = float(gamma)

    def forward(self, image: torch.Tensor) -> torch.Tensor:
        return self.model(image.pow(self.gamma))


def parse_sizes(value: str) -> list[tuple[int, int]]:
    sizes: list[tuple[int, int]] = []
    for item in value.split(","):
        height_text, width_text = item.lower().split("x", maxsplit=1)
        height, width = int(height_text), int(width_text)
        if height <= 0 or width <= 0 or height % 16 != 0 or width % 16 != 0:
            raise ValueError(f"each size must be positive multiples of 16: {item}")
        sizes.append((height, width))
    if len(sizes) < 2:
        raise ValueError("at least two validation sizes are required")
    return sizes


def model_stats(session: Any) -> dict[str, Any]:
    inputs = session.get_inputs()
    outputs = session.get_outputs()
    return {
        "inputs": [{"name": item.name, "shape": item.shape, "dtype": item.type} for item in inputs],
        "outputs": [{"name": item.name, "shape": item.shape, "dtype": item.type} for item in outputs],
    }


def export_and_validate(
    model: nn.Module,
    official_model: nn.Module,
    output_path: Path,
    sizes: list[tuple[int, int]],
    gamma: float,
) -> dict[str, Any]:
    import onnx
    import onnxruntime as ort

    model.eval()
    official_model.eval()
    example = torch.rand(1, 3, sizes[0][0], sizes[0][1], dtype=torch.float32)
    torch.onnx.export(
        model,
        (example,),
        str(output_path),
        input_names=["input"],
        output_names=["output"],
        dynamic_axes={
            "input": {0: "batch", 2: "height", 3: "width"},
            "output": {0: "batch", 2: "height", 3: "width"},
        },
        opset_version=17,
        do_constant_folding=True,
        dynamo=False,
        verbose=False,
    )
    onnx_model = onnx.load(str(output_path))
    onnx.checker.check_model(onnx_model)
    session = ort.InferenceSession(str(output_path), providers=["CPUExecutionProvider"])
    runtime_info = model_stats(session)
    if len(session.get_inputs()) != 1 or len(session.get_outputs()) != 1:
        raise RuntimeError(f"unexpected ONNX IO: {runtime_info}")
    if session.get_inputs()[0].name != "input" or session.get_outputs()[0].name != "output":
        raise RuntimeError(f"unexpected ONNX names: {runtime_info}")

    validations: list[dict[str, Any]] = []
    with torch.inference_mode():
        for index, (height, width) in enumerate(sizes):
            torch_input = torch.rand(1, 3, height, width, dtype=torch.float32, generator=torch.Generator().manual_seed(1234 + index))
            official_output = official_model(torch_input.pow(gamma)).cpu().numpy()
            export_output = model(torch_input).cpu().numpy()
            ort_output = session.run(["output"], {"input": torch_input.numpy()})[0]
            if ort_output.dtype != np.float32:
                raise RuntimeError(f"ONNX output dtype is {ort_output.dtype}, expected float32")
            if ort_output.shape != (1, 3, height, width):
                raise RuntimeError(f"ONNX output shape is {ort_output.shape}, expected {(1, 3, height, width)}")
            if not np.isfinite(ort_output).all():
                raise RuntimeError(f"non-finite ONNX output at {height}x{width}")
            wrapper_delta = np.abs(export_output - official_output)
            ort_delta = np.abs(ort_output - export_output)
            validations.append(
                {
                    "size": [height, width],
                    "input_dtype": str(torch_input.numpy().dtype),
                    "pytorch_dtype": str(official_output.dtype),
                    "onnx_dtype": str(ort_output.dtype),
                    "pytorch_shape": list(official_output.shape),
                    "onnx_shape": list(ort_output.shape),
                    "pytorch_official_vs_export_wrapper": {
                        "max_abs": float(wrapper_delta.max()),
                        "mean_abs": float(wrapper_delta.mean()),
                        "allclose": bool(np.allclose(official_output, export_output, rtol=1e-4, atol=1e-5)),
                    },
                    "onnxruntime_vs_export_wrapper": {
                        "max_abs": float(ort_delta.max()),
                        "mean_abs": float(ort_delta.mean()),
                        "allclose": bool(np.allclose(ort_output, export_output, rtol=1e-4, atol=1e-5)),
                    },
                    "finite": True,
                }
            )
    return {
        "toolchain": {
            "python": platform.python_version(),
            "torch": torch.__version__,
            "onnx": onnx.__version__,
            "onnxruntime": ort.__version__,
        },
        "runtime": runtime_info,
        "sizes": validations,
    }


def resolve_git_checkout(
    repository: str, revision: str, source_dir: Path | None, work_dir: Path, name: str
) -> tuple[Path, str]:
    if source_dir is not None:
        checkout = source_dir.resolve()
    else:
        checkout = work_dir / name
        run_checked(["git", "clone", "--filter=blob:none", repository, str(checkout)])
    run_checked(["git", "checkout", "--quiet", revision], cwd=checkout)
    return checkout, run_checked(["git", "rev-parse", "HEAD"], cwd=checkout)


class NAFLayerNorm2d(nn.Module):
    """Forward-only form of the LayerNorm2d used by the pinned NAFNet source."""

    def __init__(self, channels: int, eps: float = 1e-6) -> None:
        super().__init__()
        self.weight = nn.Parameter(torch.ones(channels))
        self.bias = nn.Parameter(torch.zeros(channels))
        self.eps = eps

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        mean = x.mean(dim=1, keepdim=True)
        variance = (x - mean).pow(2).mean(dim=1, keepdim=True)
        normalized = (x - mean) / (variance + self.eps).sqrt()
        return self.weight.view(1, -1, 1, 1) * normalized + self.bias.view(1, -1, 1, 1)


class NAFSimpleGate(nn.Module):
    def forward(self, x: torch.Tensor) -> torch.Tensor:
        first, second = x.chunk(2, dim=1)
        return first * second


class NAFBlock(nn.Module):
    def __init__(self, channels: int, dw_expand: int = 2, ffn_expand: int = 2) -> None:
        super().__init__()
        dw_channels = channels * dw_expand
        self.conv1 = nn.Conv2d(channels, dw_channels, 1, 1, 0, bias=True)
        self.conv2 = nn.Conv2d(dw_channels, dw_channels, 3, 1, 1, groups=dw_channels, bias=True)
        self.conv3 = nn.Conv2d(dw_channels // 2, channels, 1, 1, 0, bias=True)
        self.sca = nn.Sequential(
            nn.AdaptiveAvgPool2d(1),
            nn.Conv2d(dw_channels // 2, dw_channels // 2, 1, 1, 0, bias=True),
        )
        self.sg = NAFSimpleGate()
        ffn_channels = ffn_expand * channels
        self.conv4 = nn.Conv2d(channels, ffn_channels, 1, 1, 0, bias=True)
        self.conv5 = nn.Conv2d(ffn_channels // 2, channels, 1, 1, 0, bias=True)
        self.norm1 = NAFLayerNorm2d(channels)
        self.norm2 = NAFLayerNorm2d(channels)
        self.beta = nn.Parameter(torch.zeros((1, channels, 1, 1)))
        self.gamma = nn.Parameter(torch.zeros((1, channels, 1, 1)))

    def forward(self, inp: torch.Tensor) -> torch.Tensor:
        x = self.norm1(inp)
        x = self.sg(self.conv2(self.conv1(x)))
        x = x * self.sca(x)
        x = self.conv3(x)
        y = inp + x * self.beta
        x = self.sg(self.conv4(self.norm2(y)))
        x = self.conv5(x)
        return y + x * self.gamma


class NAFNetSIDDWidth32(nn.Module):
    """The official width32 SIDD topology, kept local for export parity."""

    def __init__(self) -> None:
        super().__init__()
        width = 32
        enc_blk_nums = [2, 2, 4, 8]
        dec_blk_nums = [2, 2, 2, 2]
        self.intro = nn.Conv2d(3, width, 3, 1, 1, bias=True)
        self.ending = nn.Conv2d(width, 3, 3, 1, 1, bias=True)
        self.encoders = nn.ModuleList()
        self.decoders = nn.ModuleList()
        self.middle_blks = nn.Sequential(*[NAFBlock(width * 16) for _ in range(12)])
        self.ups = nn.ModuleList()
        self.downs = nn.ModuleList()

        channels = width
        for block_count in enc_blk_nums:
            self.encoders.append(nn.Sequential(*[NAFBlock(channels) for _ in range(block_count)]))
            self.downs.append(nn.Conv2d(channels, channels * 2, 2, 2))
            channels *= 2

        channels = width * 16
        for block_count in dec_blk_nums:
            self.ups.append(nn.Sequential(nn.Conv2d(channels, channels * 2, 1, bias=False), nn.PixelShuffle(2)))
            channels //= 2
            self.decoders.append(nn.Sequential(*[NAFBlock(channels) for _ in range(block_count)]))
        self.padder_size = 16

    def forward(self, inp: torch.Tensor) -> torch.Tensor:
        _, _, height, width = inp.shape
        pad_h = (self.padder_size - height % self.padder_size) % self.padder_size
        pad_w = (self.padder_size - width % self.padder_size) % self.padder_size
        padded = F.pad(inp, (0, pad_w, 0, pad_h))
        x = self.intro(padded)
        encs: list[torch.Tensor] = []
        for encoder, down in zip(self.encoders, self.downs):
            x = encoder(x)
            encs.append(x)
            x = down(x)
        x = self.middle_blks(x)
        for decoder, up, enc_skip in zip(self.decoders, self.ups, encs[::-1]):
            x = up(x) + enc_skip
            x = decoder(x)
        return (self.ending(x) + padded)[:, :, :height, :width]


def load_naf_checkpoint(checkpoint_path: Path) -> tuple[NAFNetSIDDWidth32, dict[str, Any]]:
    checkpoint = torch.load(str(checkpoint_path), map_location="cpu", weights_only=False)
    state_dict = checkpoint.get("params", checkpoint.get("state_dict", checkpoint))
    state_dict = {key.removeprefix("module."): value for key, value in state_dict.items()}
    model = NAFNetSIDDWidth32().cpu()
    missing, unexpected = model.load_state_dict(state_dict, strict=False)
    if missing or unexpected:
        raise RuntimeError(f"NAFNet checkpoint mismatch, missing={missing}, unexpected={unexpected}")
    model.eval()
    return model, {"missing": missing, "unexpected": unexpected, "state_dict_keys": len(state_dict)}


def download_naf_checkpoint(checkpoint_dir: Path) -> Path:
    checkpoint_dir.mkdir(parents=True, exist_ok=True)
    checkpoint_path = checkpoint_dir / NAF_CHECKPOINT_NAME
    if checkpoint_path.is_file():
        return checkpoint_path
    try:
        import gdown
    except ImportError as error:
        raise RuntimeError("install gdown in the export environment to fetch the official NAFNet checkpoint") from error
    downloaded = gdown.download(id=NAF_CHECKPOINT_ID, output=str(checkpoint_path), quiet=False)
    if not downloaded or not checkpoint_path.is_file():
        raise RuntimeError("Google Drive did not produce the official NAFNet checkpoint")
    return checkpoint_path


def validate_single_output(
    session: Any, model: nn.Module, sizes: list[tuple[int, int]], output_name: str
) -> list[dict[str, Any]]:
    validations: list[dict[str, Any]] = []
    with torch.inference_mode():
        for index, (height, width) in enumerate(sizes):
            generator = torch.Generator().manual_seed(9100 + index)
            torch_input = torch.rand((1, 3, height, width), generator=generator, dtype=torch.float32)
            pytorch_output = model(torch_input).cpu().numpy()
            ort_output = session.run([output_name], {"input": torch_input.numpy()})[0]
            delta = np.abs(ort_output - pytorch_output)
            validations.append(
                {
                    "size": [height, width],
                    "input_dtype": str(torch_input.numpy().dtype),
                    "pytorch_dtype": str(pytorch_output.dtype),
                    "onnx_dtype": str(ort_output.dtype),
                    "pytorch_shape": list(pytorch_output.shape),
                    "onnx_shape": list(ort_output.shape),
                    "pytorch_vs_onnxruntime": {
                        "max_abs": float(delta.max()),
                        "mean_abs": float(delta.mean()),
                        "allclose": bool(np.allclose(pytorch_output, ort_output, rtol=1e-4, atol=3e-5)),
                        "rtol": 1e-4,
                        "atol": 3e-5,
                    },
                    "finite": bool(np.isfinite(ort_output).all()),
                }
            )
    return validations


def export_nafnet(args: argparse.Namespace, output_dir: Path, work_dir: Path) -> dict[str, Any]:
    import onnx
    import onnxruntime as ort

    source, source_commit = resolve_git_checkout(
        NAF_SOURCE_REPOSITORY, args.naf_source_revision, args.naf_source_dir, work_dir, "NAFNet"
    )
    checkpoint = Path(args.naf_checkpoint) if args.naf_checkpoint else download_naf_checkpoint(work_dir / "naf-checkpoint")
    model, load_info = load_naf_checkpoint(checkpoint)
    sizes = parse_sizes(args.naf_sizes)
    output_path = output_dir / NAF_MODEL_FILENAME
    example = torch.rand((1, 3, sizes[0][0], sizes[0][1]), dtype=torch.float32)
    torch.onnx.export(
        model,
        (example,),
        str(output_path),
        input_names=["input"],
        output_names=["output"],
        dynamic_axes={"input": {0: "batch", 2: "height", 3: "width"}, "output": {0: "batch", 2: "height", 3: "width"}},
        opset_version=17,
        do_constant_folding=True,
        dynamo=False,
    )
    onnx.checker.check_model(onnx.load(str(output_path)))
    session = ort.InferenceSession(str(output_path), providers=["CPUExecutionProvider"])
    validations = validate_single_output(session, model, sizes, "output")
    metadata = {
        "model": "NAFNet-SIDD-width32",
        "format": "ONNX",
        "opset": 17,
        "input": {"name": "input", "dtype": "float32", "layout": "NCHW", "range": "[0, 1]", "shape": [1, 3, "height", "width"], "spatial_multiple": 16},
        "output": {"name": "output", "dtype": "float32", "layout": "NCHW", "shape": [1, 3, "height", "width"]},
        "architecture": {"width": 32, "enc_blk_nums": [2, 2, 4, 8], "middle_blk_num": 12, "dec_blk_nums": [2, 2, 2, 2], "source_file": "basicsr/models/archs/NAFNet_arch.py"},
        "source": {"url": NAF_SOURCE_REPOSITORY_URL, "revision_requested": args.naf_source_revision, "revision_resolved": source_commit, "code_license": "MIT", "code_license_url": f"{NAF_SOURCE_REPOSITORY_URL}/blob/{source_commit}/LICENSE"},
        "weights": {"source": "official README Google Drive checkpoint", "file": NAF_CHECKPOINT_NAME, "google_drive_id": NAF_CHECKPOINT_ID, "sha256": sha256_of_file(checkpoint), "size_bytes": checkpoint.stat().st_size, "license_status": "not separately stated by the authors; redistribution and commercial use require written permission", "redistribution": "blocked pending a written license and contract review", "training": "official SIDD denoising checkpoint; no retraining or fine-tuning performed by this exporter"},
        "artifact": {"file": NAF_MODEL_FILENAME, "size_bytes": output_path.stat().st_size, "sha256": sha256_of_file(output_path)},
        "checkpoint_load": load_info,
        "generated_at_utc": datetime.now(timezone.utc).isoformat(),
    }
    validation = {"toolchain": {"python": platform.python_version(), "torch": torch.__version__, "onnx": onnx.__version__, "onnxruntime": ort.__version__}, "runtime": model_stats(session), "sizes": validations}
    (output_dir / NAF_METADATA_FILENAME).write_text(json.dumps(metadata, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    (output_dir / NAF_VALIDATION_FILENAME).write_text(json.dumps(validation, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    return {"metadata": metadata, "validation": validation}


class FC4LinearInput(nn.Module):
    def __init__(self, model: nn.Module) -> None:
        super().__init__()
        self.model = model

    def forward(self, linear_rgb: torch.Tensor) -> torch.Tensor:
        srgb_like = torch.clamp(linear_rgb, 0.0, 1.0).pow(1.0 / 2.2)
        output = self.model(srgb_like)
        return output[0] if isinstance(output, tuple) else output


def export_fc4(args: argparse.Namespace, output_dir: Path, work_dir: Path) -> dict[str, Any]:
    import onnx
    import onnxruntime as ort

    source, source_commit = resolve_git_checkout(
        FC4_SOURCE_REPOSITORY, args.fc4_source_revision, args.fc4_source_dir, work_dir, "fc4-pytorch"
    )
    archive = source / FC4_WEIGHTS_ARCHIVE
    if not archive.is_file():
        raise FileNotFoundError(f"official FC4 pretrained archive not found: {archive}")
    fold_dir = work_dir / "fc4-weights"
    with zipfile.ZipFile(archive) as bundle:
        member = f"trained_models/fc4_cwp/fold_{args.fc4_fold}/model.pth"
        bundle.extract(member, fold_dir)
    checkpoint = fold_dir / member

    previous_cwd = Path.cwd()
    sys.path.insert(0, str(source))
    try:
        import os

        os.chdir(source)
        from classes.fc4.FC4 import FC4

        model = FC4().cpu()
    finally:
        os.chdir(previous_cwd)
        if str(source) in sys.path:
            sys.path.remove(str(source))
    state_dict = torch.load(str(checkpoint), map_location="cpu", weights_only=False)
    model.load_state_dict(state_dict, strict=True)
    model.eval()
    wrapped = FC4LinearInput(model).eval()
    output_path = output_dir / FC4_MODEL_FILENAME
    example = torch.rand((1, 3, 256, 256), dtype=torch.float32)
    torch.onnx.export(
        wrapped,
        (example,),
        str(output_path),
        input_names=["input"],
        output_names=["output"],
        dynamic_axes={"input": {0: "batch"}, "output": {0: "batch"}},
        opset_version=17,
        do_constant_folding=True,
        dynamo=False,
    )
    onnx.checker.check_model(onnx.load(str(output_path)))
    session = ort.InferenceSession(str(output_path), providers=["CPUExecutionProvider"])
    validations = validate_single_output(session, wrapped, [(256, 256), (256, 256)], "output")
    for item in validations:
        if item["onnx_shape"] != [1, 3]:
            raise RuntimeError(f"FC4 output shape mismatch: {item['onnx_shape']}")
    linear_samples = np.array([0.0, 0.25, 0.5, 1.0], dtype=np.float32)
    encoded_samples = np.power(linear_samples, 1.0 / 2.2)
    metadata = {
        "model": "FC4 confidence-weighted pooling",
        "format": "ONNX",
        "opset": 17,
        "input": {"name": "input", "dtype": "float32", "layout": "NCHW", "shape": [1, 3, 256, 256], "range": "[0, 1] linear RGB"},
        "output": {"name": "output", "dtype": "float32", "layout": "NC", "shape": [1, 3], "meaning": "unit-normalized RGB illuminant estimate"},
        "preprocessing": {"linear_input": "normalized sensor/RGB values in [0,1]", "official_reference": ["normalize uint16 by 65535", "BGR to RGB", "linear_to_nonlinear: x ** (1/2.2)"], "export_wrapper": "clamp(linear_rgb, 0, 1) ** (1/2.2)", "sample_linear": linear_samples.tolist(), "sample_encoded": encoded_samples.tolist()},
        "source": {"url": FC4_SOURCE_REPOSITORY_URL, "revision_requested": args.fc4_source_revision, "revision_resolved": source_commit, "code_license": "MIT", "code_license_url": f"{FC4_SOURCE_REPOSITORY_URL}/blob/{source_commit}/LICENSE"},
        "weights": {"archive": FC4_WEIGHTS_ARCHIVE, "archive_sha256": sha256_of_file(archive), "file": f"trained_models/fc4_cwp/fold_{args.fc4_fold}/model.pth", "fold": args.fc4_fold, "mode": "confidence-weighted pooling", "sha256": sha256_of_file(checkpoint), "size_bytes": checkpoint.stat().st_size, "license_status": "MIT applies to repository code; the archive does not state a separate pretrained-weight license", "redistribution": "validation-only here; do not bundle until checkpoint and dataset terms are confirmed", "training": "pretrained on the official Gehler/Shi color checker benchmark; no retraining or fine-tuning performed by this exporter"},
        "artifact": {"file": FC4_MODEL_FILENAME, "size_bytes": output_path.stat().st_size, "sha256": sha256_of_file(output_path)},
        "generated_at_utc": datetime.now(timezone.utc).isoformat(),
    }
    validation = {"toolchain": {"python": platform.python_version(), "torch": torch.__version__, "onnx": onnx.__version__, "onnxruntime": ort.__version__}, "runtime": model_stats(session), "sizes": validations}
    (output_dir / FC4_METADATA_FILENAME).write_text(json.dumps(metadata, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    (output_dir / FC4_VALIDATION_FILENAME).write_text(json.dumps(validation, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    return {"metadata": metadata, "validation": validation}


def write_night_manifest(output_dir: Path, results: list[dict[str, Any]]) -> None:
    metadata_by_file: dict[str, dict[str, Any]] = {}
    for path in (output_dir / NAF_METADATA_FILENAME, output_dir / FC4_METADATA_FILENAME):
        if path.is_file():
            item = json.loads(path.read_text(encoding="utf-8"))
            metadata_by_file[item["artifact"]["file"]] = item
    for result in results:
        item = result["metadata"]
        metadata_by_file[item["artifact"]["file"]] = item
    manifest = {
        "schema": "nous-camera.night-models.v1",
        "generated_at_utc": datetime.now(timezone.utc).isoformat(),
        "weights_policy": "checkpoints remain outside tools/output; artifacts with unresolved redistribution terms are validation-only and not Android catalog entries",
        "models": [metadata_by_file[key] for key in sorted(metadata_by_file)],
    }
    (output_dir / MANIFEST_FILENAME).write_text(json.dumps(manifest, indent=2, sort_keys=True) + "\n", encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", choices=["hvi", "nafnet_sidd_width32", "fc4_cwp_fold1"], default="hvi")
    parser.add_argument("--output-dir", type=Path, default=Path("tools/output"))
    parser.add_argument("--source-dir", type=Path, default=None)
    parser.add_argument("--source-revision", default="main")
    parser.add_argument("--weights-revision", default="main")
    parser.add_argument("--sizes", default="32x48,64x80")
    parser.add_argument("--gamma", type=float, default=1.0)
    parser.add_argument("--alpha-s", type=float, default=1.0)
    parser.add_argument("--alpha-i", type=float, default=1.0)
    parser.add_argument("--naf-source-dir", type=Path, default=None)
    parser.add_argument("--naf-source-revision", default=NAF_SOURCE_REVISION)
    parser.add_argument("--naf-checkpoint", type=Path, default=None)
    parser.add_argument("--naf-sizes", default="128x160,256x192,512x512")
    parser.add_argument("--fc4-source-dir", type=Path, default=None)
    parser.add_argument("--fc4-source-revision", default=FC4_SOURCE_REVISION)
    parser.add_argument("--fc4-fold", type=int, default=FC4_FOLD)
    args = parser.parse_args()

    if args.model != "hvi":
        torch.set_num_threads(1)
        torch.manual_seed(1234)
        args.output_dir.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix=f"{args.model}-export-") as temp_name:
            work_dir = Path(temp_name)
            if args.model == "nafnet_sidd_width32":
                result = export_nafnet(args, args.output_dir, work_dir)
            else:
                result = export_fc4(args, args.output_dir, work_dir)
            write_night_manifest(args.output_dir, [result])
            print(json.dumps({"model": args.model, "output_dir": str(args.output_dir), "metadata": result["metadata"], "validation": result["validation"]}, indent=2, sort_keys=True))
        return 0

    sizes = parse_sizes(args.sizes)
    if args.gamma <= 0 or args.alpha_s <= 0 or args.alpha_i <= 0:
        raise ValueError("gamma, alpha-s, and alpha-i must be positive")

    torch.set_num_threads(1)
    torch.manual_seed(1234)
    args.output_dir.mkdir(parents=True, exist_ok=True)

    with tempfile.TemporaryDirectory(prefix="hvi-cidnet-export-") as temp_name:
        temp_dir = Path(temp_name)
        source_dir, source_commit = resolve_source(args.source_dir, args.source_revision, temp_dir)
        weights = fetch_weights(args.weights_revision, temp_dir / "hf-cache")
        sys.path.insert(0, str(source_dir))
        from net.CIDNet import CIDNet
        from safetensors.torch import load_file

        config = weights["config"]
        official_model = CIDNet(**config).cpu()
        state_dict = load_file(str(weights["weights_path"]), device="cpu")
        missing, unexpected = official_model.load_state_dict(state_dict, strict=False)
        if missing or unexpected:
            raise RuntimeError(f"weight mismatch, missing={missing}, unexpected={unexpected}")
        official_model.trans.gated = True
        official_model.trans.gated2 = True
        official_model.trans.alpha_s = args.alpha_s
        official_model.trans.alpha = args.alpha_i
        official_model.eval()

        export_model = CIDNet(**config).cpu()
        export_model.load_state_dict(state_dict, strict=True)
        export_model.trans = ExportableRGBHVI(export_model.trans, args.alpha_s, args.alpha_i)
        export_model.eval()
        wrapped_model = ExportWrapper(export_model, args.gamma).cpu().eval()

        output_path = args.output_dir / MODEL_FILENAME
        validation = export_and_validate(wrapped_model, official_model, output_path, sizes, args.gamma)
        onnx_size = output_path.stat().st_size
        metadata = {
            "model": "HVI-CIDNet Generalization",
            "format": "ONNX",
            "opset": 17,
            "input": {"name": "input", "dtype": "float32", "layout": "NCHW", "range": "[0, 1]", "dynamic_axes": ["batch", "height", "width"]},
            "output": {"name": "output", "dtype": "float32", "layout": "NCHW", "dynamic_axes": ["batch", "height", "width"]},
            "hvi": {"gamma": args.gamma, "alpha_s": args.alpha_s, "alpha_i": args.alpha_i, "gated": True, "gated2": True},
            "source": {"url": SOURCE_REPOSITORY_URL, "clone_url": SOURCE_REPOSITORY, "revision_requested": args.source_revision, "revision_resolved": source_commit, "license": "MIT", "license_url": f"{SOURCE_REPOSITORY_URL}/blob/{source_commit}/LICENSE"},
            "weights": {"repo": f"https://huggingface.co/{WEIGHTS_REPOSITORY}", "revision_requested": weights["revision_requested"], "revision_resolved": weights["revision_resolved"], "file": WEIGHTS_FILE, "license": "MIT", "license_url": f"https://huggingface.co/{WEIGHTS_REPOSITORY}/blob/{weights['revision_resolved']}/README.md", "size_bytes": weights["weights_size_bytes"], "sha256": weights["weights_sha256"], "config": config},
            "artifact": {"file": MODEL_FILENAME, "size_bytes": onnx_size, "sha256": sha256_of_file(output_path)},
            "generated_at_utc": datetime.now(timezone.utc).isoformat(),
        }
        (args.output_dir / METADATA_FILENAME).write_text(json.dumps(metadata, indent=2, sort_keys=True) + "\n", encoding="utf-8")
        (args.output_dir / VALIDATION_FILENAME).write_text(json.dumps(validation, indent=2, sort_keys=True) + "\n", encoding="utf-8")
        print(json.dumps({"onnx": str(output_path), "metadata": str(args.output_dir / METADATA_FILENAME), "validation": str(args.output_dir / VALIDATION_FILENAME), "metadata_summary": metadata["artifact"], "validation": validation}, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
