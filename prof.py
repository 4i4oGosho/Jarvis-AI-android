import sys,json,time,collections,numpy as np,onnxruntime as ort
f,th=sys.argv[1],int(sys.argv[2])
so=ort.SessionOptions(); so.intra_op_num_threads=th; so.inter_op_num_threads=1; so.enable_profiling=True; so.log_severity_level=3
t0=time.time(); s=ort.InferenceSession(f,so,providers=['CPUExecutionProvider']); load=time.time()-t0
rng=np.random.default_rng(1)
names=[i.name for i in s.get_inputs()]
if len(sys.argv)<4: print('inputs',[(i.name,i.type,i.shape) for i in s.get_inputs()],ort.__version__)
tok=np.concatenate([[0],rng.integers(43,150,60),[0]])[None].astype(np.int64)
v=np.fromfile('/tmp/voices.bin',np.float32).reshape(-1,511,1,256)
feed={names[0]:tok,names[1]:v[9][60].astype(np.float32),names[2]:np.array([1.0],np.float32)}
s.run(None,feed)
t=[]
for _ in range(3):
    t0=time.time(); y=s.run(None,feed)[0]; t.append(time.time()-t0)
dur=y.size/24000
p=s.end_profiling(); d=collections.Counter(); n=collections.Counter()
for e in json.load(open(p)):
    if e.get('cat')=='Node' and e['name'].endswith('_kernel_time'): d[e['args']['op_name']]+=e['dur']; n[e['args']['op_name']]+=1
tot=sum(d.values())
print(f'{f.split("/")[-1]:22s} threads {th} rtf {min(t)/dur:.3f} load {load:.1f}  '+' '.join(f'{k} {100*x/tot:.0f}%' for k,x in d.most_common(12)),flush=True)
