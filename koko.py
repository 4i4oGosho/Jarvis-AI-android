import glob,time,os,sys,sherpa_onnx as so
line=["Yes, sir?","It is four degrees and overcast in Plovdiv, sir."]
def mk(m,d,th): return so.OfflineTts(so.OfflineTtsConfig(model=so.OfflineTtsModelConfig(kokoro=so.OfflineTtsKokoroModelConfig(model=m,voices=d+"/voices.bin",tokens=d+"/tokens.txt",data_dir=d+"/espeak-ng-data"),num_threads=th,provider="cpu")))
for th in (2,4):
    for m,d in [x.split("=") for x in sys.argv[1:]]:
        t0=time.time(); t=mk(m,d,th); lo=time.time()-t0; t.generate(line[0],sid=9)
        r=[]
        for s in line:
            b=9e9
            for _ in range(3): t0=time.time(); a=t.generate(s,sid=9); b=min(b,time.time()-t0)
            r.append("%4dms/%4.1fs"%(b*1000,len(a.samples)/a.sample_rate))
        print("threads",th,os.path.basename(m).ljust(18),"%dMB"%(os.path.getsize(m)>>20),"load %.2fs"%lo," | ".join(r),flush=True)
