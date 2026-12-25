import sys,numpy as np,onnxruntime as ort,time
v=np.fromfile('/tmp/voices.bin',np.float32).reshape(-1,511,1,256)
rng=np.random.default_rng(1)
tok=np.concatenate([[0],rng.integers(43,150,60),[0]])[None].astype(np.int64)
# "Right away, sir." as phonemes would be better, but any letters will do for comparing one model with another
def run(f,th=2):
    so=ort.SessionOptions(); so.intra_op_num_threads=th; so.log_severity_level=3
    s=ort.InferenceSession(f,so,providers=['CPUExecutionProvider']); n=[i.name for i in s.get_inputs()]
    feed={n[0]:tok,n[1]:v[9][60].astype(np.float32),n[2]:np.array([1.0],np.float32)}
    s.run(None,feed); t0=time.time(); y=s.run(None,feed)[0].ravel(); return y,time.time()-t0
a,_=run(sys.argv[1])
def spec(x):
    x=np.pad(x,(0,max(0,2048-len(x)))); fr=np.lib.stride_tricks.sliding_window_view(x,1024)[::256]*np.hanning(1024); return 20*np.log10(np.abs(np.fft.rfft(fr))+1e-4)
A=spec(a)
for f in sys.argv[2:]:
    y,t=run(f); n=min(len(a),len(y)); B=spec(y[:n]); m=min(len(A),len(B))
    print(f"{f:24s} length {len(y)/24000:.2f} of {len(a)/24000:.2f}  time {t:.2f}  finite {np.isfinite(y).all()}  spectrum differs by {np.abs(A[:m]-B[:m]).mean():.2f} dB  peak {np.abs(y).max():.2f}/{np.abs(a).max():.2f}",flush=True)
