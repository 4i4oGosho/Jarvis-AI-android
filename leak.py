import sys,gc,numpy as np,onnxruntime as ort,time
f,n=sys.argv[1],int(sys.argv[2])
so=ort.SessionOptions(); so.intra_op_num_threads=4; so.log_severity_level=3
s=ort.InferenceSession(f,so,providers=['CPUExecutionProvider']); names=[i.name for i in s.get_inputs()]
v=np.fromfile('/tmp/voices.bin',np.float32).reshape(-1,511,1,256); rng=np.random.default_rng(3)
rss=lambda: int(open('/proc/self/statm').read().split()[1])*4096//2**20
out=[rss()]
for i in range(n):
    k=int(rng.integers(8,140)); tok=np.concatenate([[0],rng.integers(43,150,k),[0]])[None].astype(np.int64)
    s.run(None,{names[0]:tok,names[1]:v[9][k].astype(np.float32),names[2]:np.array([1.0],np.float32)})
    if i%20==19: out.append(rss())
print(ort.__version__,f.split('/')[-1],'memory in MB after every 20 sentences:',out,flush=True)
