"""Photonic P2 controlled screening, independent of the Android APK.

Uses real pinned upstream inference, exact JVM P1 PhotometricQuality, a NumPy
port of the guided gain renderer, experimental shadow denoise and a blind
selection policy. The full Android QualityValidator is NOT executed here.
No checkpoints are exported. Natural sources are public and hash-verified.
"""
import argparse
import csv
import json
import pathlib
import resource
import statistics
import struct
import subprocess
import tempfile
import time

import numpy as np
from PIL import Image, ImageOps
from scipy.ndimage import gaussian_filter
from skimage.metrics import structural_similarity, peak_signal_noise_ratio
import run_exposure_benchmark as base

MODELS = ["liteie", "sci_medium", "hvi_sice", "hvi_generalization", "darkir_m", "safe_tone"]
ALPHAS = [0.15, 0.25, 0.40, 0.60, 0.80, 1.0]
MODES = ["none", "pre", "post"]
SIDE = 384
LUMA = np.array([.2126, .7152, .0722], dtype=np.float32)
METRICS = ["structure", "edge_retention", "detail_ratio", "flat_noise_excess",
           "flat_corruption_fraction", "color_drift", "color_drift_fraction",
           "source_mean", "candidate_mean", "source_chroma", "candidate_chroma",
           "shadow_clip_delta", "channel_clip_delta"]

def luma(x):
    return np.sum(x * LUMA, axis=-1, dtype=np.float32)

def u8(x):
    return np.floor(np.clip(x, 0, 1) * 255 + .5).astype(np.uint8)

def q(x):
    return u8(x).astype(np.float32) / 255

def read_rgb(path):
    with Image.open(path) as im:
        return np.array(ImageOps.exif_transpose(im).convert("RGB"))

def proxy(x):
    im = Image.fromarray(x)
    im.thumbnail((SIDE, SIDE), Image.Resampling.LANCZOS)
    return np.asarray(im, dtype=np.float32) / 255

def save(x, path):
    a = x if x.dtype == np.uint8 else u8(x)
    Image.fromarray(a).save(path, quality=95, subsampling=0)

class Gate:
    def __init__(self, jar):
        self.p = subprocess.Popen(["java", "-Xmx256m", "-jar", str(jar)],
                                  stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    def close(self):
        self.p.stdin.close()
        if self.p.wait(timeout=30): raise RuntimeError("P1 JVM harness failed")
        self.p.stdout.close()
    def measure(self, a, b):
        h,w,_ = a.shape
        assert a.shape == b.shape and max(h,w) <= 512
        self.p.stdin.write(struct.pack(">ii", w,h) + u8(a).tobytes() + u8(b).tobytes())
        self.p.stdin.flush()
        buf = self.p.stdout.read(55)
        if len(buf) != 55: raise RuntimeError("Incomplete JVM metric reply")
        vals = struct.unpack(">13f???", buf)
        return dict(zip(METRICS + ["structure_ok","texture_ok","color_ok"], vals))

def direction(a, scenario, synthetic):
    # Frozen replay policy based on original P1 routing for natural corpus.
    # Paired synthetic samples are diagnosed from the input alone, not the
    # reference image or degradation name.
    if not synthetic:
        return "brighten" if scenario in ("night","indoor") else "preserve"
    y = luma(a)
    mean = float(y.mean())
    p05,p95 = np.quantile(y,[.05,.95])
    if (mean > .74 and p05 > .30) or (mean > .66 and (y > 247/255).mean() > .08 and p05 > .20):
        return "darken"
    if mean < .36 and (p95 < .82 or (p05 > .018 and (y <= .012).mean() < .25)):
        return "brighten"
    return "preserve"

def safe_tone(a, alpha, bright):
    # Equivalent pixel formula from SafeTonalCurve.kt, including headroom.
    y = luma(a)
    peak = a.max(axis=2)*255
    gain = 1 + 2.4*alpha*(1-y)**2 if bright else 1-.24*alpha*y*y
    if bright:
        headroom = np.where(peak>=249, 1, 1+.8*(249-peak)/np.maximum(peak,1))
        gain = np.minimum(gain, headroom)
    return q(a*gain[...,None])

def denoise(x, source=None):
    # Experimental local filter, NOT a port of NAFNet. Prefer chroma denoise,
    # weak luma smoothing only in locally flat shadows; preserve edges.
    y=luma(x)
    src_y=y if source is None else luma(source)
    smooth=gaussian_filter(y,1,mode="nearest")
    grad=np.hypot(*np.gradient(gaussian_filter(y,1.2,mode="nearest")))
    flat=np.clip(1-grad/.035,0,1)
    shadow=np.clip((.48-src_y)/.30,0,1)
    mask=flat*shadow
    chroma=x-y[...,None]
    smooth_c=gaussian_filter(chroma,(1,1,0),mode="nearest")
    return np.clip(x+(smooth-y)[...,None]*(.30*mask[...,None])+
                   (smooth_c-chroma)*(.70*mask[...,None]),0,1)

def denoise_native(a, source=None):
    h,w,_=a.shape
    dst=np.empty_like(a)
    for top in range(0,h,128):
        end=min(top+128,h)
        lo=max(0,top-8); hi=min(h,end+8)
        x=a[lo:hi].astype(np.float32)/255
        s=None if source is None else source[lo:hi].astype(np.float32)/255
        dst[top:end]=u8(denoise(x,s)[top-lo:end-lo])
    return dst

def model_output(infer,a):
    h,w,_=a.shape
    padded=np.pad(a,((0,(-h)%16),(0,(-w)%16),(0,0)),mode="edge")
    x=np.ascontiguousarray(padded.transpose(2,0,1)[None],dtype=np.float32)
    t=time.perf_counter()
    y=infer(x)
    elapsed=(time.perf_counter()-t)*1000
    if y.shape!=x.shape or not np.isfinite(y).all(): raise ValueError("bad model output")
    return np.clip(y[0].transpose(1,2,0)[:h,:w],0,1), elapsed

def render_native(a,p,b,alpha,post=False):
    """Port NativeResolutionProcessor guided RGB gain upsampling.
    Each stripe uses original per-pixel luma, four proxy neighbors,
    RGB gain bounds and existing shoulder. Blend alpha before P1 roll-off.
    """
    h,w,_=a.shape
    ph,pw,_=p.shape
    gain=np.clip(b/np.maximum(p,.015),.45,3.8).astype(np.float32)
    py=luma(p)
    dest=np.empty_like(a)
    xx=np.linspace(0,pw-1,w,dtype=np.float32)
    x0=xx.astype(np.int32); x1=np.minimum(pw-1,x0+1); wx=xx-x0
    for start in range(0,h,128):
        end=min(h,start+128)
        src=a[start:end].astype(np.float32)/255
        yy=np.arange(start,end,dtype=np.float32)*((ph-1)/max(h-1,1))
        y0=yy.astype(np.int32); y1=np.minimum(ph-1,y0+1); wy=yy-y0
        sy=luma(src)
        numerator=np.zeros_like(src); denominator=np.zeros(src.shape[:2],dtype=np.float32)
        for yi,yweight in ((y0,1-wy),(y1,wy)):
            for xi,xweight in ((x0,1-wx),(x1,wx)):
                weight=(yweight[:,None]*xweight[None,:])/(1+18*np.abs(sy-py[yi[:,None],xi[None,:]]))
                numerator += gain[yi[:,None],xi[None,:]]*weight[...,None]
                denominator += weight
        raw=src*(numerator/np.maximum(denominator[...,None],1e-6))
        ceiling=np.maximum(src,.85)
        excess=np.maximum(raw-ceiling,0)
        headroom=np.maximum(1-ceiling,.01)
        shoulder=ceiling+headroom*excess/(excess+headroom)
        dest[start:end]=u8(np.where(raw>ceiling,shoulder,raw))
    if post:
        dest=denoise_native(dest,a)
    return dest

def blend_and_guard(original, rendered, alpha):
    dest=np.empty_like(original)
    for top in range(0,len(original),128):
        src=original[top:top+128].astype(np.float32)/255
        cand=rendered[top:top+128].astype(np.float32)/255
        x=q(src+(cand-src)*alpha)
        yl=luma(x)
        pull=np.where(yl>luma(src),.85*np.clip((yl-.78)/.22,0,1)**2,0)
        dest[top:top+128]=u8(x+(src-x)*pull[...,None])
    return dest

def native_noise_tiles(a):
    # Select fixed tiles by source only. This is a high-frequency residual
    # proxy, not a calibrated sensor-noise estimator.
    h,w,_=a.shape
    side=min(64,h,w)
    if side<16:return []
    boxes=[]
    for y in np.linspace(0,h-side,min(12,max(1,h//side)),dtype=int):
        for x in np.linspace(0,w-side,min(12,max(1,w//side)),dtype=int):
            tile=a[y:y+side,x:x+side].astype(np.float32)/255
            lum=luma(tile)
            low=gaussian_filter(lum,2)
            if .025<float(lum.mean())<.42 and float(low.std())<.035:
                boxes.append((float(low.std()),int(y),int(x),side))
    boxes.sort()
    return [b[1:] for b in boxes[:16]]

def residual(a):
    y=luma(a)
    hp=y-gaussian_filter(y,1,mode="nearest")
    chroma=a-y[...,None]
    c=chroma-gaussian_filter(chroma,(1,1,0),mode="nearest")
    def mad(x):return float(1.4826*np.median(np.abs(x-np.median(x))))
    return mad(hp),mad(c)

def noise_stats(a,b,boxes):
    rows=[]
    for y,x,s in boxes:
        av=a[y:y+s,x:x+s].astype(np.float32)/255
        bv=b[y:y+s,x:x+s].astype(np.float32)/255
        l0,c0=residual(av); l1,c1=residual(bv)
        rows.append(dict(y=y,x=x,size=s,luma_before=l0,luma_after=l1,
                         chroma_before=c0,chroma_after=c1,
                         luma_ratio=l1/max(l0,.002),chroma_ratio=c1/max(c0,.002)))
    if not rows:return dict(tile_count=0,noise_status="insufficient_tiles",noise_ok=None,tiles=[])
    lr=float(np.quantile([r["luma_ratio"] for r in rows],.90))
    cr=float(np.quantile([r["chroma_ratio"] for r in rows],.90))
    le=float(np.quantile([max(0,r["luma_after"]-r["luma_before"]) for r in rows],.90))
    ce=float(np.quantile([max(0,r["chroma_after"]-r["chroma_before"]) for r in rows],.90))
    # Experimental P2 gate: relative AND absolute excess, to avoid failing
    # tiny residuals from near-zero sources. Requires native confirmation.
    ok=not ((lr>2 and le>.006) or (cr>2 and ce>.006))
    return dict(tile_count=len(rows),noise_status="measured",noise_ok=ok,luma_ratio_p90=lr,
                chroma_ratio_p90=cr,luma_excess_p90=le,chroma_excess_p90=ce,tiles=rows)

def assess(gate,a,b,direction):
    m=gate.measure(a,b)
    diff=m["candidate_mean"]-m["source_mean"]
    clip=float((luma(b)>247/255).mean()-(luma(a)>247/255).mean())
    if direction=="brighten":
        directed=diff>=min(.004,max(.001,m["source_mean"]*.12)) and m["candidate_mean"]<=.57 and diff<=.26
    elif direction=="darken":
        directed=diff<=-.003 and m["candidate_mean"]>=.46
    else:directed=False
    reasons=[]
    for key in ["structure_ok","texture_ok","color_ok"]:
        if not m[key]:reasons.append(key)
    if clip>.015 or m["channel_clip_delta"]>.025 or m["shadow_clip_delta"]>.025:
        reasons.append("clipping")
    if not directed:reasons.append("direction_or_preserve")
    return dict(m,highlight_clip_delta=clip,mean_delta=diff,photometric_pass=not reasons,reasons=reasons)

def reference_metrics(ref,b):
    if ref is None:return {}
    psnr=peak_signal_noise_ratio(ref,b,data_range=1)
    return dict(reference_psnr_db=float(psnr) if np.isfinite(psnr) else None,
                reference_ssim=float(structural_similarity(ref,b,data_range=1,channel_axis=2)))

def objective(m,direction):
    # Reference-free score, target is a conservative scene-dependent mean.
    src=m["source_mean"]
    target=min(.42,src+.16) if direction=="brighten" else max(.52,src-.13)
    return abs(m["candidate_mean"]-target)+.10*max(0,1-m["structure"])+.08*m["color_drift"]

def baseline(corpus, out, session):
    """Optional local-only historical Zero-DCE comparison, never upload ZIP."""
    import zipfile
    rows=[]
    with zipfile.ZipFile(session) as z:
        manifest=json.loads(z.read("manifest.json"))
        for s in manifest["scenarios"]:
            import hashlib,io
            p=f"scenarios/{s}/"
            original=z.read(p+"original.jpg")
            entry=json.loads(z.read(p+"capture.json"))
            with Image.open(io.BytesIO(original)) as im:
                a=np.array(ImageOps.exif_transpose(im).convert("RGB"))
            with Image.open(io.BytesIO(z.read(p+"processed.jpg"))) as im:
                b=np.array(ImageOps.exif_transpose(im).convert("RGB"))
            assert a.shape==b.shape
            rows.append(dict(scenario=s,source_sha256=hashlib.sha256(original).hexdigest(),
                processed_sha256=hashlib.sha256(z.read(p+"processed.jpg")).hexdigest(),
                scene=entry["scene"],accelerator=entry["accelerator"],processing_ms=entry["processing_ms"],
                source_mean=float(luma(proxy(a)).mean()),candidate_mean=float(luma(proxy(b)).mean()),
                noise=noise_stats(a,b,native_noise_tiles(a))))
    out.parent.mkdir(parents=True,exist_ok=True)
    out.write_text(json.dumps(dict(pipeline_revision=manifest["pipeline_revision"],
        protocol="Historical JPEG output, native flat-shadow tiles; JPEG compression confounds comparisons",
        rows=rows),indent=2))

def evaluate(name,corpus,out,jar):
    import torch
    torch.set_num_threads(2);torch.set_num_interop_threads(1)
    out.mkdir(parents=True,exist_ok=True)
    rows=json.loads((corpus/"manifest.json").read_text())
    assert len(rows)==15 and sum(r["status"]=="verified" for r in rows)==9 and sum(r["status"]=="synthetic" for r in rows)==6
    (out/"corpus-attribution.json").write_text(json.dumps(rows,indent=2,ensure_ascii=False))
    reports=[]; meta={"model":name,"status":"initializing"}
    def persist():
        (out/"report.json").write_text(json.dumps(dict(model=meta,scenes=reports),indent=2,allow_nan=False))
    gate=Gate(jar)
    try:
        with tempfile.TemporaryDirectory(prefix="lens-p2-") as work:
            if name=="safe_tone":
                infer=None;meta=dict(model=name,backend="NumPy port of SafeTonalCurve.kt",license="NOUS code")
            else:
                infer,meta=base.load_model(name,pathlib.Path(work))
            meta.update(status="ready",protocol="exact P1 pure Kotlin metrics on 384px proxy; approximate native renderer; no Android face/identity checks; experimental P2 noise thresholds")
            persist()
            for row in rows:
                ident=row["id"]
                entry={"scenario":ident,"source_sha256":row["sha256"]}
                try:
                    a=read_rgb(corpus/row.get("input_file",ident+".jpg"))
                    assert base.sha(corpus/row.get("input_file",ident+".jpg"))==row["sha256"]
                    pa=proxy(a)
                    d=direction(pa,ident,row["status"]=="synthetic")
                    ref=proxy(read_rgb(corpus/row["reference"])) if row.get("reference") else None
                    boxes=native_noise_tiles(a)
                    folder=out/ident;folder.mkdir(exist_ok=True)
                    save(pa,folder/"input.png")
                    if ref is not None:save(ref,folder/"reference.png")
                    entry.update(direction=d,shape=list(a.shape[:2]),trials=[],native_trials=[],
                                 no_op=reference_metrics(ref,pa))
                    selected=[]
                    for mode in MODES:
                        start=time.perf_counter()
                        prep=denoise_native(a) if mode=="pre" else a
                        p=proxy(prep)
                        if name=="safe_tone":
                            outp=safe_tone(p,1.,d!="darken");infer_ms=0.
                        else:
                            # First call and two warmed calls, same model session.
                            times=[]
                            for _ in range(3):
                                outp,elapsed=model_output(infer,p);times.append(elapsed)
                            infer_ms=statistics.median(times[1:])
                        if mode=="none":save(outp,folder/"model-proxy.png")
                        # Proxy render uses the same guided renderer, including shoulder.
                        if name=="safe_tone":raw=u8(outp)
                        else:raw=render_native(u8(p),p,outp,1.)
                        if mode=="post":raw=denoise_native(raw,u8(pa))
                        options=[]
                        for alpha in ALPHAS:
                            if name=="safe_tone":
                                # Vary the curve strength itself rather than blend a
                                # pre-clipped full-strength output.
                                result=u8(safe_tone(p,alpha,d!="darken"))
                                if mode=="post":result=denoise_native(result,u8(pa))
                                result=blend_and_guard(u8(pa),result,1.)
                            else:result=blend_and_guard(u8(pa),raw,alpha)
                            pb=result.astype(np.float32)/255
                            m=assess(gate,pa,pb,d)
                            trial=dict(mode=mode,alpha=alpha,inference_ms=infer_ms,**m,**reference_metrics(ref,pb))
                            trial["blind_score"]=objective(m,d)
                            entry["trials"].append(trial)
                            if trial["photometric_pass"]:options.append(trial)
                            save(result,folder/f"{mode}-{int(alpha*100):03d}.png")
                        # Native render for the two best proxy-passing strengths
                        # in each mode. Reference scores never select candidates.
                        for trial in sorted(options,key=lambda x:x["blind_score"])[:2]:
                            alpha=trial["alpha"]
                            t=time.perf_counter()
                            if name=="safe_tone":
                                native=np.empty_like(a)
                                for top in range(0,len(a),128):
                                    native[top:top+128]=u8(safe_tone(prep[top:top+128].astype(np.float32)/255,alpha,d!="darken"))
                                if mode=="post":native=denoise_native(native,a)
                                final=blend_and_guard(a,native,1.)
                            else:
                                native=render_native(prep,p,outp,1.,post=(mode=="post"))
                                final=blend_and_guard(a,native,alpha)
                            nmetrics=assess(gate,pa,proxy(final),d)
                            noise=noise_stats(a,final,boxes)
                            # Check native clipping directly in stripes, not just proxy.
                            delta=0;channel_delta=0
                            for top in range(0,len(a),128):
                                av=a[top:top+128].astype(np.float32)/255
                                bv=final[top:top+128].astype(np.float32)/255
                                delta+=int((luma(bv)>247/255).sum())-int((luma(av)>247/255).sum())
                                channel_delta+=int((bv.max(axis=2)>=250/255).sum())-int((av.max(axis=2)>=250/255).sum())
                            native_clip=delta/(a.shape[0]*a.shape[1])
                            native_channel=channel_delta/(a.shape[0]*a.shape[1])
                            accepted=nmetrics["photometric_pass"] and noise["noise_ok"] is not False and native_clip<=.015 and native_channel<=.025
                            filename=f"native-{mode}-{int(alpha*100):03d}.jpg"
                            save(final,folder/filename)
                            item=dict(mode=mode,alpha=alpha,filename=filename,accepted=accepted,
                                native_render_ms=(time.perf_counter()-t)*1000,
                                native_highlight_clip_delta=native_clip,native_channel_clip_delta=native_channel,
                                **nmetrics,noise=noise,**reference_metrics(ref,proxy(final)))
                            item["blind_score"]=objective(nmetrics,d)
                            entry["native_trials"].append(item)
                            if accepted:selected.append(item)
                            del native,final
                        del prep
                    winner=min(selected,key=lambda x:x["blind_score"]) if selected else None
                    entry["selected"]=winner if winner is not None else dict(mode="original",alpha=0,accepted=True,**entry["no_op"])
                    entry["status"]="ok"
                    entry["process_peak_rss_kib"]=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
                    print(name,ident,d,"winner",entry["selected"]["mode"],entry["selected"]["alpha"],flush=True)
                except Exception as e:
                    entry.update(status="failed",error=repr(e))
                    print(name,ident,repr(e),flush=True)
                reports.append(entry);persist()
            meta["status"]="complete" if all(r["status"]=="ok" for r in reports) else "partial"
    except Exception as e:
        meta.update(status="failed",error=repr(e));raise
    finally:
        try:gate.close()
        finally:persist()
    if not all(r["status"]=="ok" for r in reports):raise SystemExit("Incomplete P2 benchmark")

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--model",choices=MODELS)
    p.add_argument("--corpus",type=pathlib.Path,default=pathlib.Path("corpus"))
    p.add_argument("--out",type=pathlib.Path,required=True)
    p.add_argument("--jar",type=pathlib.Path)
    p.add_argument("--baseline-session",type=pathlib.Path)
    a=p.parse_args()
    if a.baseline_session:baseline(a.corpus,a.out,a.baseline_session)
    else:
        if not a.model or not a.jar:p.error("--model and --jar required")
        evaluate(a.model,a.corpus,a.out,a.jar)

if __name__=="__main__":main()
