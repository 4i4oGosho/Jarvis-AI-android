import sys, time, glob, collections, onnx, sherpa_onnx as so
line=["Yes, sir?","It is four degrees and overcast in Plovdiv, sir.","It is currently four degrees and overcast in Plovdiv, sir, with a high of nine this afternoon and no rain expected before tomorrow evening."]
def mk(d,th):
    m=glob.glob(d+"/*.onnx")[0]
    return so.OfflineTts(so.OfflineTtsConfig(model=so.OfflineTtsModelConfig(vits=so.OfflineTtsVitsModelConfig(model=m,tokens=d+"/tokens.txt",data_dir=d+"/espeak-ng-data",noise_scale=.5,noise_scale_w=.6,length_scale=1.0),num_threads=th,provider="cpu")))
if __name__=="__main__":
    dirs=sorted([d for d in glob.glob("dl-*/*") if "fp16" not in d])
    for d in dirs:
        g=onnx.load(glob.glob(d+"/*.onnx")[0]).graph
        c=collections.Counter(n.op_type for n in g.node)
        print(d.split("/")[1], {k:c[k] for k in ("Conv","ConvInteger","ConvTranspose","MatMul","MatMulInteger","DynamicQuantizeLinear","Cast")})
    for th in [int(x) for x in sys.argv[1].split(",")]:
        for d in dirs:
            t0=time.time(); t=mk(d,th); lo=time.time()-t0
            t.generate(line[0],sid=7,speed=.93)
            r=[]
            for s in line:
                b=9;
                for _ in range(4):
                    t0=time.time(); a=t.generate(s,sid=7,speed=.93); b=min(b,time.time()-t0)
                r.append("%4dms/%4.1fs"%(b*1000,len(a.samples)/a.sample_rate))
            print("threads",th,d.split("male-")[-1].ljust(12),"load %.2fs"%lo," | ".join(r),flush=True)
