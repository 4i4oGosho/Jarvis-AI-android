import os, resource, subprocess, sys, time, json, glob
import sherpa_onnx, numpy as np, wave
S=["Playing, sir.","Back in Black by AC/DC. A fine choice, sir.","It is six degrees with light rain in Plovdiv, sir. The high today is nine, with an eighty percent chance of rain.",
   "Several contacts match, sir. Which one shall I call: Maria Ivanova or Maria Petrova?","All systems are operational."]
def conf(name,d,th):
    m=sherpa_onnx.OfflineTtsModelConfig
    if name.startswith('kokoro'):
        f=[x for x in ('model.int8.onnx','model.slim.onnx','model.onnx') if os.path.exists(f'{d}/{x}')]
        f = 'model.slim.onnx' if name.endswith('slim') else f'model.{name[7:]}.onnx' if name.startswith("kokoro-h") else f[-1] if 'int8' not in name else 'model.int8.onnx'
        lex=','.join(sorted(glob.glob(f'{d}/lexicon-gb-en.txt')))
        k=sherpa_onnx.OfflineTtsKokoroModelConfig(model=f'{d}/{f}',voices=f'{d}/voices.bin',tokens=f'{d}/tokens.txt',data_dir=f'{d}/espeak-ng-data',lexicon=lex)
        return m(kokoro=k,num_threads=th,provider='cpu')
    if name.startswith('kitten'):
        f=[os.path.basename(x) for x in glob.glob(f'{d}/*.onnx')][0]
        return m(kitten=sherpa_onnx.OfflineTtsKittenModelConfig(model=f'{d}/{f}',voices=f'{d}/voices.bin',tokens=f'{d}/tokens.txt',data_dir=f'{d}/espeak-ng-data'),num_threads=th)
    if name.startswith('supertonic'):
        g=lambda p: glob.glob(f'{d}/{p}*')[0]
        return m(supertonic=sherpa_onnx.OfflineTtsSupertonicModelConfig(duration_predictor=g('duration_predictor'),text_encoder=g('text_encoder'),vector_estimator=g('vector_estimator'),vocoder=g('vocoder'),tts_json=g('tts.json'),unicode_indexer=g('unicode_indexer'),voice_style=(glob.glob(f'{d}/voice*')+[''])[0]),num_threads=th)
    if name.startswith('piper'):
        f=[x for x in glob.glob(f'{d}/*.onnx')][0]
        return m(vits=sherpa_onnx.OfflineTtsVitsModelConfig(model=f,tokens=f'{d}/tokens.txt',data_dir=f'{d}/espeak-ng-data'),num_threads=th)
def run(name,d,th,sid,save=None):
    t0=time.time(); t=sherpa_onnx.OfflineTts(sherpa_onnx.OfflineTtsConfig(model=conf(name,d,th),max_num_sentences=1)); load=time.time()-t0
    t.generate(S[0],sid=sid,speed=1.0)
    rows=[]; tot=0; dur=0
    for i,s in enumerate(S):
        t0=time.time(); a=t.generate(s,sid=sid,speed=1.0); w=time.time()-t0; l=len(a.samples)/a.sample_rate
        rows.append((round(w,2),round(l,2))); tot+=w; dur+=l
        if save:
            x=(np.clip(np.array(a.samples),-1,1)*32767).astype(np.int16)
            with wave.open(f'{save}_{i}.wav','wb') as f: f.setnchannels(1); f.setsampwidth(2); f.setframerate(a.sample_rate); f.writeframes(x.tobytes())
    rss=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss/1024
    now=int(open('/proc/self/statm').read().split()[1])*4096/2**20
    print(f'{name:28s} threads {th}  rtf {tot/dur:.3f}  load {load:.1f}s  peak {rss:.0f} now {now:.0f} MB  first {rows[0]}  {rows[1:]}',flush=True)
if __name__=='__main__':
    name,d,th,sid=sys.argv[1],sys.argv[2],int(sys.argv[3]),int(sys.argv[4])
    run(name,d,th,sid,sys.argv[5] if len(sys.argv)>5 else None)
