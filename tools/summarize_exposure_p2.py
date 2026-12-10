"""Aggregate completed P2 model reports; refuse to silently rank missing cases."""
import csv
import json
import os
import pathlib
import statistics

root=pathlib.Path("artifacts")
baseline=json.loads(pathlib.Path("tools/exposure_p1_baseline.json").read_text())
models=["liteie","sci_medium","hvi_sice","hvi_generalization","darkir_m","safe_tone"]
reports={}
for path in root.glob("*/report.json"):
    r=json.loads(path.read_text())
    reports[r["model"]["model"]]=r
out=pathlib.Path("combined");out.mkdir(exist_ok=True)
rows=[]
lines=["# Photonic P2 — adaptive exposure screening","",
    "Exact production P1 photometric metrics via JVM; Python port of native gain/guard; experimental native noise gate. No Android facial validation or GPU timing.",
    "Reference metrics are retrospective: selection never uses ground truth. No-op is included. Native noise is high-frequency residual, not sensor-noise ground truth.","",
    "| Model | Completed scenes | Selected corrections | P1+P2 accepted native trials | Synthetic PSNR dB (selected) | Synthetic SSIM (selected) |",
    "|---|---:|---:|---:|---:|---:|"]
for model in models:
    report=reports.get(model,{})
    scenes=[s for s in report.get("scenes",[]) if s["status"]=="ok"]
    synthetic=[s["selected"] for s in scenes if "_synthetic_" in s["scenario"]]
    def avg(key):
        values=[r[key] for r in synthetic if r.get(key) is not None]
        return f"{statistics.mean(values):.3f}" if len(values)==6 else "incomplete"
    selected=sum(s["selected"]["alpha"]>0 for s in scenes)
    accepted=sum(t["accepted"] for s in scenes for t in s["native_trials"])
    lines.append(f"| {model} | {len(scenes)}/15 | {selected} | {accepted} | {avg('reference_psnr_db')} | {avg('reference_ssim')} |")
    for scene in scenes:
        t=scene["selected"]
        old=next((b for b in baseline["rows"] if b["scenario"]==scene["scenario"] and b["source_sha256"]==scene["source_sha256"]),None)
        rows.append(dict(model=model,scenario=scene["scenario"],source_sha256=scene["source_sha256"],
            direction=scene["direction"],mode=t["mode"],alpha=t["alpha"],reference_psnr_db=t.get("reference_psnr_db"),
            reference_ssim=t.get("reference_ssim"),source_mean=t.get("source_mean"),candidate_mean=t.get("candidate_mean"),
            structure=t.get("structure"),edge_retention=t.get("edge_retention"),luma_ratio_p90=t.get("noise",{}).get("luma_ratio_p90"),
            chroma_ratio_p90=t.get("noise",{}).get("chroma_ratio_p90"),noise_status=t.get("noise",{}).get("noise_status"),
            historical_p1_mean=old["candidate_mean"] if old else None,historical_p1_luma_ratio_p90=old["luma_ratio_p90"] if old else None))
lines+=["","## Natural scenes previously processed by Zero-DCE","",
        "| Model | Scenario | Mode | Alpha | Output mean | P90 luma residual ratio | P1 historical ratio |",
        "|---|---|---|---:|---:|---:|---:|"]
def fmt(v):return f"{v:.3f}" if isinstance(v,(float,int)) else "n/a"
for row in rows:
    if row["scenario"] in ("night","indoor"):
        lines.append(f"| {row['model']} | {row['scenario']} | {row['mode']} | {row['alpha']} | {fmt(row['candidate_mean'])} | {fmt(row['luma_ratio_p90'])} | {fmt(row['historical_p1_luma_ratio_p90'])} |")
lines+=["","Historical P1 is decoded JPEG; P2 noise is measured before export JPEG. Compare direction and magnitude cautiously. Seven natural no-op controls are frozen to the previous routing; synthetic routing is input-only.","",
        "Inspect per-model images, all 18 proxy trials per scene, shortlisted native trials, and licensing before production selection."]
(out/"summary.md").write_text("\n".join(lines)+"\n")
(out/"combined.json").write_text(json.dumps(dict(reports=reports,historical_p1=baseline),indent=2))
if rows:
    with (out/"selected.csv").open("w",newline="") as f:
        w=csv.DictWriter(f,fieldnames=list(rows[0]));w.writeheader();w.writerows(rows)
if os.environ.get("GITHUB_STEP_SUMMARY"):
    with open(os.environ["GITHUB_STEP_SUMMARY"],"a") as f:f.write("\n".join(lines)+"\n")
if any(reports.get(m,{}).get("model",{}).get("status")!="complete" or len(reports[m]["scenes"])!=15 for m in models):
    raise SystemExit("Incomplete P2 results; partial reports retained.")
