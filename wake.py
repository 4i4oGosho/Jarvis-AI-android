import sys; pass
import onnxruntime as ort, numpy as np, wave, time
A='wake/'
so=ort.SessionOptions(); so.intra_op_num_threads=1; so.inter_op_num_threads=1
S=lambda f: ort.InferenceSession(A+f,so,providers=['CPUExecutionProvider'])
mel,emb,clf=S('melspectrogram.onnx'),S('embedding_model.onnx'),S('jarvis_ww.onnx')
w=wave.open('wake/television.wav'); x=np.frombuffer(w.readframes(w.getnframes()),np.int16).astype(np.float32)
out=[]; frames=np.zeros((0,32),np.float32); vecs=[]; tm=te=tc=0; n=0
for i in range(0,len(x)-1280-480,1280):
    t=time.perf_counter(); m=mel.run(None,{mel.get_inputs()[0].name:x[None,i:i+1760]})[0].reshape(-1,32)/10+2; tm+=time.perf_counter()-t
    frames=np.concatenate([frames,m[-8:]])[-76:]
    if len(frames)<76: continue
    t=time.perf_counter(); v=emb.run(None,{emb.get_inputs()[0].name:frames[None,:,:,None]})[0].reshape(96); te+=time.perf_counter()-t
    vecs=(vecs+[v])[-16:]
    if len(vecs)<16: continue
    t=time.perf_counter(); c=clf.run(None,{clf.get_inputs()[0].name:np.stack(vecs)[None].astype(np.float32)}); tc+=time.perf_counter()-t
    out.append(np.concatenate([np.ravel(k) for k in c])); n+=1
np.save(sys.argv[2],np.array(out)); print(ort.__version__,'frames',n,'mel %.2f ms, embedding %.2f ms, classifier %.2f ms'%(tm/n*1e3,te/n*1e3,tc/n*1e3),'peak',np.array(out).max(0))
