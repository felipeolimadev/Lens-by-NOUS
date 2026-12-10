"""Summarize real exported benchmark data, never simulate the Android pipeline."""
import csv
import hashlib
import json
import os
from pathlib import Path
from zipfile import ZipFile

out = Path("photo-benchmark-results")
archive = out / "Lens_Test_Session.zip"
if not archive.is_file():
    raise SystemExit("No complete benchmark ZIP; inspect partial artifacts and instrumentation log.")

with ZipFile(archive) as z:
    manifest = json.loads(z.read("manifest.json"))
    rows = []
    for scenario in manifest["scenarios"]:
        prefix = f"scenarios/{scenario}/"
        d = json.loads(z.read(prefix + "capture.json"))
        provenance = d["benchmark_source"]
        assert hashlib.sha256(z.read(prefix + "original.jpg")).hexdigest() == provenance["sha256"], scenario
        ops = d.get("operations", [])
        rows.append({
            "scenario": scenario,
            "scene": d.get("scene"),
            "processing_ms": d.get("processing_ms"),
            "passed": d.get("quality_passed"),
            "safety_alpha": d.get("safety_alpha"),
            "ssim": d.get("ssim"),
            "rgb_delta": d.get("output_mean_rgb_delta"),
            "accelerator": d.get("accelerator"),
            "operations": "; ".join(f"{op['operation']}:{op.get('outcome')}" for op in ops),
            "original_sha256": provenance["sha256"],
        })
    assert len(rows) == 9, "Incomplete corpus"
    with (out / "results.csv").open("w", newline="", encoding="utf-8") as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    lines = ["## Lens photo benchmark (Android emulator)", "",
             f"Pipeline: `{manifest.get('pipeline_revision', 'unknown')}`",
             "", "| Scene | Time (ms) | Gate | Alpha | RGB delta | Accelerator |",
             "|---|---:|---|---:|---:|---|"]
    for r in rows:
        lines.append(f"| {r['scenario']} | {r['processing_ms']} | {r['passed']} | {r['safety_alpha']} | {r['rgb_delta']} | {r['accelerator']} |")
    lines += ["", "Emulator results do not validate Poco GPU speed, camera capture or RAW.",
              "Gate acceptance is not evidence of perceptual improvement. Inspect original, unchecked candidate and final output."]
    report = "\n".join(lines) + "\n"
    (out / "summary.md").write_text(report, encoding="utf-8")
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as f:
            f.write(report)
    # A visual contact sheet is optional; full JPEGs remain in the ZIP.
    try:
        from PIL import Image, ImageOps, ImageDraw
        from io import BytesIO
    except ImportError:
        print("Pillow unavailable; CSV and ZIP are complete.")
    else:
        canvas = Image.new("RGB", (1110, 50 + 9 * 280), "#171717")
        draw = ImageDraw.Draw(canvas)
        for i, label in enumerate(("Original", "Candidate before gate", "Final")):
            draw.text((i * 370 + 10, 15), label, fill="white")
        for row, r in enumerate(rows):
            y = 50 + row * 280
            draw.text((10, y), r["scenario"], fill="white")
            prefix = f"scenarios/{r['scenario']}/"
            for col, name in enumerate(("original.jpg", "candidate-before-gate.jpg", "processed.jpg")):
                if prefix + name not in z.namelist():
                    draw.text((col * 370 + 10, y + 40), "Not exported", fill="white")
                    continue
                with Image.open(BytesIO(z.read(prefix + name))) as im:
                    thumb = ImageOps.contain(ImageOps.exif_transpose(im).convert("RGB"), (350, 250))
                    canvas.paste(thumb, (col * 370 + (370 - thumb.width) // 2, y + 22 + (250 - thumb.height) // 2))
        canvas.save(out / "comparison.jpg", quality=91)
