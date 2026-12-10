"""CPU screening on exact public Poco corpus. No model weights enter artifacts.
Run one candidate per process to isolate memory and upstream module imports."""
import argparse
import csv
import hashlib
import json
import os
import pathlib
import resource
import subprocess
import sys
import tempfile
import time
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[1]
CORPUS = ROOT / "tools/exposure_benchmark_corpus.json"
SIDE = 384
MODELS = {
    "liteie": ("mubaisam/LiteIE", "67addb2f9e42db5de15eddb4783ab2a5e1b75b45", "snapshots/epoth_199.pth"),
    "sci_medium": ("vis-opt-group/SCI", "f6f88fd73cd614dbeee17d61a0dbde3678b7e183", "CVPR/weights/medium.pt"),
    "iat_lol_v2": ("eleasm/IAT-ONNX", "6a2bfefd823bbe167fbbfcba13296899ea398afc", "onnx/iat_lol_v2.onnx"),
    "iat_exposure": ("eleasm/IAT-ONNX", "6a2bfefd823bbe167fbbfcba13296899ea398afc", "onnx/iat_exposure.onnx"),
    "hvi_sice": ("Fediory/HVI-CIDNet-SICE", "dc35250dc973a8efff89ee43c96d791d369d6451", "model.safetensors"),
    "hvi_generalization": ("Fediory/HVI-CIDNet-Generalization", "51481ef2546f870060c43eb6d6525399f5b3d2d3", "model.safetensors"),
    "darkir_m": ("Cidaut/DarkIR", "8a73ebf271c513dfda9d1df444762d8aa0b42138", "DarkIR_384.pt"),
}

def sha(path):
    return hashlib.file_digest(path.open("rb"), "sha256").hexdigest()

def fetch(url, path, limit=256*1024*1024):
    path.parent.mkdir(parents=True, exist_ok=True)
    for attempt in range(3):
        try:
            request = urllib.request.Request(url, headers={"User-Agent": "Lens-by-NOUS-research-benchmark/1.0 (https://github.com/felipeolimadev/Lens-by-NOUS)"})
            with urllib.request.urlopen(request, timeout=60) as src, path.open("wb") as dst:
                count = 0
                while True:
                    data = src.read(65536)
                    if not data: break
                    count += len(data)
                    if count > limit: raise ValueError("download too large")
                    dst.write(data)
            return path
        except Exception:
            path.unlink(missing_ok=True)
            if attempt == 2: raise
            time.sleep(2**attempt)

def prepare(dst):
    from PIL import Image, ImageOps
    import numpy as np
    dst.mkdir(parents=True, exist_ok=True)
    rows = json.loads(CORPUS.read_text())
    status = []
    for row in rows:
        target = dst / (row["id"] + ".jpg")
        try:
            fetch(row["url"], target, 20*1024*1024)
            digest = sha(target)
            if digest != row["sha256"]:
                raise ValueError("original hash mismatch: " + digest)
            with Image.open(target) as im:
                if im.format != "JPEG" or im.width*im.height > 16_000_000:
                    raise ValueError("invalid JPEG or image too large")
                im.verify()
            status.append(dict(row, status="verified"))
        except Exception as e:
            target.unlink(missing_ok=True)
            status.append(dict(row, status="failed", error=str(e)))
        print(row["id"], status[-1]["status"], flush=True)
    # Additional paired, controlled synthetic tests. The originals are reference
    # targets only, not ground truth for the nine unpaired natural scenes.
    for name in ("daylight", "landscape_orientation"):
        target = dst / (name + ".jpg")
        if not target.exists(): continue
        with Image.open(target) as im:
            im = ImageOps.exif_transpose(im).convert("RGB")
            im.thumbnail((SIDE, SIDE), Image.Resampling.LANCZOS)
            ref = np.asarray(im, dtype=np.float32)/255
        ref_name = name + "_reference.png"
        Image.fromarray(np.uint8(np.round(ref*255))).save(dst / ref_name)
        rng = np.random.default_rng(20261210)
        for suffix, arr in (
            ("under", ref*.28),
            ("under_noise", ref*.28 + rng.normal(0, .018, ref.shape)),
            ("over", ref*1.65),
        ):
            ident = name + "_synthetic_" + suffix
            Image.fromarray(np.uint8(np.round(np.clip(arr,0,1)*255))).save(dst / (ident+".png"))
            original = next(r for r in rows if r["id"] == name)
            status.append(dict(original, id=ident, status="synthetic", reference=ref_name,
                input_file=ident+".png", parent_sha256=original["sha256"], sha256=sha(dst/(ident+".png")),
                changes="Deterministic synthetic exposure/noise degradation of source photo; derivatives follow source license"))
    (dst/"manifest.json").write_text(json.dumps(status, indent=2, ensure_ascii=False))
    if not any(x["status"] == "verified" for x in status): raise RuntimeError("No verified originals")

def checkout(repo, revision, dst):
    subprocess.run(["git","init","-q",str(dst)],check=True)
    subprocess.run(["git","-C",str(dst),"fetch","--depth","1","https://github.com/"+repo+".git",revision],check=True)
    subprocess.run(["git","-C",str(dst),"checkout","--detach","FETCH_HEAD"],check=True)
    assert subprocess.check_output(["git","-C",str(dst),"rev-parse","HEAD"],text=True).strip() == revision
    return dst

def load_model(name, work):
    import torch
    import numpy as np
    repo, rev, checkpoint = MODELS[name]
    meta = {"model":name,"repository":repo,"revision":rev,"checkpoint":checkpoint,
            "backend":"PyTorch CPU","threads":2,"research_only":True}
    if name.startswith("iat_"):
        import onnxruntime as ort
        base = f"https://huggingface.co/{repo}/resolve/{rev}/"
        path = fetch(base+checkpoint,work/checkpoint)
        external = fetch(base+checkpoint+".data",work/(checkpoint+".data"))
        meta["checkpoint_sha256"] = sha(path)
        meta["external_data_sha256"] = sha(external)
        meta["license_declared"] = "Apache-2.0 by converter; upstream checkpoint rights pending review"
        opts=ort.SessionOptions()
        opts.intra_op_num_threads=2
        opts.inter_op_num_threads=1
        session=ort.InferenceSession(str(path),opts,providers=["CPUExecutionProvider"])
        assert len(session.get_inputs()) == 1 and any(o.name=="enhanced" for o in session.get_outputs())
        meta["backend"]="ONNX Runtime CPU"
        return lambda x: session.run(["enhanced"],{session.get_inputs()[0].name:x})[0], meta
    if name=="liteie":
        src=checkout(repo,rev,work/"source")
        sys.path.insert(0,str(src))
        from model import LiteIE
        model=LiteIE()
        path=src/checkpoint
        model.load_state_dict(torch.load(path,map_location="cpu",weights_only=True),strict=True)
        meta["license_declared"]="Research evaluation only; original checkpoint commercial grant unverified"
    elif name=="sci_medium":
        src=checkout(repo,rev,work/"source")
        sys.path.insert(0,str(src/"CVPR"))
        from model import EnhanceNetwork
        model=EnhanceNetwork(layers=1,channels=3)
        path=src/checkpoint
        state=torch.load(path,map_location="cpu",weights_only=True)
        prefix="enhance."
        selected={k[len(prefix):]:v for k,v in state.items() if k.startswith(prefix)}
        model.load_state_dict(selected,strict=True)
        meta["license_declared"]="MIT in official CVPR source"
    elif name.startswith("hvi_"):
        source_rev="1a695d659ddaed807edb80c1bd435055d444b0ac"
        src=checkout("Fediory/HVI-CIDNet",source_rev,work/"source")
        sys.path.insert(0,str(src))
        from net.CIDNet import CIDNet
        from safetensors.torch import load_file
        base=f"https://huggingface.co/{repo}/resolve/{rev}/"
        config=json.loads(fetch(base+"config.json",work/"config.json").read_text())
        path=fetch(base+checkpoint,work/checkpoint)
        model=CIDNet(**config)
        model.load_state_dict(load_file(str(path),device="cpu"),strict=True)
        # Match existing Lens Generalization export configuration for both variants.
        model.trans.gated=True
        model.trans.gated2=True
        model.trans.alpha_s=1.0
        model.trans.alpha=1.0
        meta.update(source_revision=source_rev,license_declared="MIT in official model card",
                    gamma=1.0,alpha_s=1.0,alpha_i=1.0)
    elif name=="darkir_m":
        source_rev="0910291157ad04f210481a002cf6bb480f6a7f18"
        src=checkout("cidautai/DarkIR",source_rev,work/"source")
        sys.path.insert(0,str(src/"archs"))
        from DarkIR import DarkIR
        path=fetch(f"https://huggingface.co/{repo}/resolve/{rev}/{checkpoint}",work/checkpoint)
        state=torch.load(path,map_location="cpu",weights_only=True)
        model=DarkIR(width=32)
        model.load_state_dict(state["params"],strict=True)
        meta.update(source_revision=source_rev,license_declared="CC-BY-4.0 official weights; MIT code",width=32)
    else: raise ValueError(name)
    meta["checkpoint_sha256"]=sha(path)
    meta["parameters"]=sum(p.numel() for p in model.parameters())
    model.eval()
    def infer(x):
        with torch.inference_mode():
            inp=torch.from_numpy(x)
            out=(inp/model(inp)).clamp(0,1) if name=="sci_medium" else model(inp)
            return out.detach().cpu().numpy()
    return infer,meta

def evaluate(name, corpus, out):
    import torch
    import numpy as np
    from PIL import Image, ImageOps
    from scipy.ndimage import gaussian_filter
    from skimage.metrics import structural_similarity, peak_signal_noise_ratio
    torch.set_num_threads(2)
    torch.set_num_interop_threads(1)
    out.mkdir(parents=True,exist_ok=True)
    rows=json.loads((corpus/"manifest.json").read_text())
    (out/"corpus-attribution.json").write_text(json.dumps(rows,indent=2,ensure_ascii=False))
    results=[]
    meta={"model":name,"status":"initializing"}
    def persist():
        (out/"report.json").write_text(json.dumps({"model":meta,"results":results},indent=2,allow_nan=False))
    def rgb(path):
        with Image.open(path) as im:
            im=ImageOps.exif_transpose(im).convert("RGB")
            im.thumbnail((SIDE,SIDE),Image.Resampling.LANCZOS)
            return np.asarray(im,dtype=np.float32)/255
    def save(a,path):
        Image.fromarray(np.uint8(np.round(np.clip(a,0,1)*255))).save(path)
    def luma(a): return a @ np.array([.2126,.7152,.0722],dtype=np.float32)
    def highfreq(a):
        y=luma(a)
        d=y-gaussian_filter(y,1.0)
        return float(np.median(np.abs(d-np.median(d)))*1.4826)
    try:
        with tempfile.TemporaryDirectory(prefix="lens-exposure-") as temp:
            t=time.perf_counter()
            infer,meta=load_model(name,pathlib.Path(temp))
            meta.update(status="ready",setup_ms=round((time.perf_counter()-t)*1000,2),
                protocol="CPU model-native proxy, longest edge <=384, edge padding to multiples of 16, no P1 gate",
                torch_version=torch.__version__)
            persist()
            for row in rows:
                entry={"scenario":row["id"],"source_sha256":row["sha256"]}
                if row["status"]=="failed":
                    results.append(dict(entry,status="source_unavailable",error=row["error"]))
                    continue
                try:
                    a=rgb(corpus/row.get("input_file",row["id"]+".jpg"))
                    h,w=a.shape[:2]
                    padded=np.pad(a,((0,(-h)%16),(0,(-w)%16),(0,0)),mode="edge")
                    x=np.ascontiguousarray(padded.transpose(2,0,1)[None],dtype=np.float32)
                    times=[]
                    for i in range(3):
                        start=time.perf_counter()
                        y=infer(x.copy())
                        times.append(round((time.perf_counter()-start)*1000,2))
                        assert y.shape==x.shape and np.isfinite(y).all(),"invalid output contract"
                    raw=y[0].transpose(1,2,0)[:h,:w]
                    b=np.clip(raw,0,1)
                    folder=out/row["id"];folder.mkdir(exist_ok=True)
                    save(a,folder/"input.png");save(b,folder/"output.png")
                    entry.update(status="ok",shape=[h,w],inference_ms=times,
                        warm_median_ms=float(np.median(times[1:])),
                        input_mean=float(luma(a).mean()),output_mean=float(luma(b).mean()),
                        input_clip=float((a.max(axis=2)>=.98).mean()),
                        output_clip=float((b.max(axis=2)>=.98).mean()),
                        out_of_range_fraction=float(((raw<0)|(raw>1)).mean()),
                        input_highfreq_mad=highfreq(a),output_highfreq_mad=highfreq(b),
                        source_ssim=float(structural_similarity(a,b,data_range=1,channel_axis=2)),
                        mean_abs_change=float(np.abs(a-b).mean()),
                        process_peak_rss_kib=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss)
                    if row.get("reference"):
                        ref=rgb(corpus/row["reference"])
                        save(ref,folder/"reference.png")
                        entry["reference_ssim"]=float(structural_similarity(ref,b,data_range=1,channel_axis=2))
                        psnr=peak_signal_noise_ratio(ref,b,data_range=1)
                        entry["reference_psnr_db"]=float(psnr) if np.isfinite(psnr) else None
                    print(name,row["id"],entry["status"],entry["warm_median_ms"],flush=True)
                except Exception as e:
                    entry.update(status="failed",error=repr(e))
                    print(name,row["id"],repr(e),flush=True)
                results.append(entry)
                persist()
            meta["status"]="complete" if all(r["status"]=="ok" for r in results) else "partial"
    except Exception as e:
        meta.update(status="failed",error=repr(e))
        raise
    finally:
        persist()
        if results:
            keys=sorted({k for row in results for k in row})
            with (out/"results.csv").open("w",newline="") as f:
                writer=csv.DictWriter(f,fieldnames=keys);writer.writeheader();writer.writerows(results)
    if not results or any(r["status"]!="ok" for r in results):
        raise SystemExit("Incomplete benchmark; see report.json")

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--prepare",action="store_true")
    p.add_argument("--model",choices=MODELS)
    p.add_argument("--corpus",type=pathlib.Path,default=pathlib.Path("corpus"))
    p.add_argument("--out",type=pathlib.Path,default=pathlib.Path("results"))
    args=p.parse_args()
    if args.prepare: prepare(args.corpus)
    elif args.model: evaluate(args.model,args.corpus,args.out)
    else: p.error("choose --prepare or --model")

if __name__=="__main__": main()
