"""Model technical smoke check on synthetic fixtures only.
Weights downloaded by dedicated CI setup, not published or uploaded.
No user media, app DSP, training, or accuracy claims.
"""
import hashlib, json, sys, time, platform
from pathlib import Path
import numpy as np
import onnxruntime as ort
import essentia
import essentia.standard as es
from frontend import PATCH_N, PATCH, MELS, FRAME, HOP, patch

def sha(p): return hashlib.sha256(p.read_bytes()).hexdigest()
def main():
    model,meta,result=map(Path,sys.argv[1:])
    labels=json.loads(meta.read_text())["classes"]
    assert len(labels)==400 and len(set(labels))==400
    assert model.stat().st_size==18027718
    assert sha(model)=="a280825b334797cf677939db8cd5762c0392aedd0ca6415dbc1cd083f045e43c"
    assert sha(meta)=="1e140159496f7f932e4267b478e246bd60fbd526a7a67d3e12684a2978916420"
    rng=np.random.default_rng(7834)
    t=np.arange(PATCH_N)/16000
    fixtures={
        "silence":np.zeros_like(t), "noise":rng.normal(0,.04,PATCH_N),
        "tone":.15*np.sin(2*np.pi*440*t), "chirp":.1*np.sin(2*np.pi*(100*t+1200*t*t)),
        "chord":.035*sum(np.sin(2*np.pi*f*t) for f in [110,164.81,220,261.63,329.63,440,523.25]),
        "impulses":np.where(np.arange(PATCH_N)%1237==0,0.5,0),
        "quiet":.001*np.sin(2*np.pi*220*t), "modulated":.15*np.sin(2*np.pi*550*t)*(.5+.5*np.cos(2*np.pi*3*t)),
        "near_nyquist":.1*np.sin(2*np.pi*7600*t),
    }
    raw=np.array(list(fixtures.values()),dtype=np.float32)
    before=hashlib.sha256(raw.tobytes()).hexdigest()
    ref=es.TensorflowInputMusiCNN()
    refs=np.asarray([[ref(x[k*HOP:k*HOP+FRAME].copy()) for k in range(PATCH)] for x in raw],dtype=np.float32)
    est=np.asarray([patch(x) for x in raw],dtype=np.float32)
    diff=np.abs(refs-est)
    opts=ort.SessionOptions();opts.intra_op_num_threads=2;opts.inter_op_num_threads=1
    opts.execution_mode=ort.ExecutionMode.ORT_SEQUENTIAL
    start=time.perf_counter();sess=ort.InferenceSession(str(model),sess_options=opts,providers=["CPUExecutionProvider"]);load=time.perf_counter()-start
    inp=sess.get_inputs()[0];outs=sess.get_outputs()
    print("Actual ONNX tensor schema:",[(x.name,x.shape,x.type) for x in sess.get_inputs()+outs],flush=True)
    p=[x for x in outs if len(x.shape)==2 and x.shape[-1]==400]
    e=[x for x in outs if len(x.shape)==2 and x.shape[-1]==1280]
    assert len(p)==len(e)==1
    pred,embed=p[0],e[0]
    assert list(inp.shape[-2:])==[128,96] and pred.shape[-1]==400 and embed.shape[-1]==1280
    assert inp.type=="tensor(float)"
    baseline=sess.run([pred.name,embed.name],{inp.name:refs})
    assert baseline[0].shape==(9,400) and baseline[1].shape==(9,1280)
    assert np.isfinite(baseline[0]).all() and np.isfinite(baseline[1]).all()
    assert np.min(baseline[0])>=0 and np.max(baseline[0])<=1
    candidate=sess.run([pred.name],{inp.name:est})[0]
    solo=np.concatenate([sess.run([pred.name],{inp.name:r[None]})[0] for r in refs])
    repeat=sess.run([pred.name],{inp.name:refs})[0]
    batcherr=float(np.max(abs(solo-baseline[0])))
    repeaterr=float(np.max(abs(repeat-baseline[0])))
    pred_err=float(np.max(abs(candidate-baseline[0])))
    timings=[]
    for n in (1,4,9,18):
        arr=np.resize(refs,(n,128,96))
        sess.run([pred.name],{inp.name:arr})
        samples=[]
        for i in range(3):
            now=time.perf_counter();sess.run([pred.name],{inp.name:arr});samples.append((time.perf_counter()-now)*1000)
        timings.append({"patches":n,"median_ms":float(np.median(samples)),"all_ms":samples})
    summary={"scope":"Synthetic CPU technical smoke only; not genre accuracy or Android speed",
       "model_sha256":sha(model),"metadata_sha256":sha(meta),"model_bytes":model.stat().st_size,
       "python":platform.python_version(),"essentia":essentia.__version__,"onnxruntime":ort.__version__,
       "input_name":inp.name,"input_shape":inp.shape,"output_names":[o.name for o in outs],"output_shapes":[o.shape for o in outs],
       "feature_max_abs":float(diff.max()),"feature_rms":float(np.sqrt(np.mean(diff**2))),
       "feature_max_by_fixture":dict(zip(fixtures,map(float,np.max(diff,axis=(1,2))))),
       "prediction_max_abs":pred_err,"batch_max_abs":batcherr,"repeat_max_abs":repeaterr,"model_load_ms":load*1000,
       "timings":timings,"source_pcm_unchanged":before==hashlib.sha256(raw.tobytes()).hexdigest(),
       "feature_gate":bool(diff.max()<=1e-3 and pred_err<=1e-3),"runtime_gate":bool(batcherr<=1e-4 and repeaterr<=1e-6)}
    raw.astype("<f4").tofile(result.parent/"synthetic.f32")
    baseline[0].astype("<f4").tofile(result.parent/"reference_activations.f32")
    result.write_text(json.dumps(summary,indent=2));print(json.dumps(summary,indent=2))
    if not (summary["source_pcm_unchanged"] and summary["runtime_gate"] and summary["feature_gate"]):raise SystemExit(2)
if __name__=="__main__":main()
