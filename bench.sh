set -u
runb() { python3 bench.py "$@" 2>&1 | grep -vE "sherpa-onnx/csrc|OOV" | tail -3; }
R=https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models
lscpu | grep -E "Model name|^CPU\(s\)" | cut -c1-300
pip install -q --break-system-packages "sherpa-onnx==1.13.8" numpy onnx onnxruntime onnxconverter-common 2>&1 | tail -1; pip list 2>/dev/null | grep -i -E "sherpa|onnx"
get() { [ -d "$1" ] || { curl -fsSL --retry 3 -o x.tar.bz2 "$R/$1.tar.bz2" && tar xjf x.tar.bz2 && rm x.tar.bz2; }; }
for m in kokoro-int8-en-v0_19 kokoro-en-v0_19; do get $m; done
D=kokoro-en-v0_19; cp $D/voices.bin /tmp/voices.bin
python3 slim.py $D/model.onnx $D/model.slim.onnx
python3 - <<'PY'
import onnx, collections
m=onnx.load('kokoro-en-v0_19/model.onnx',load_external_data=False)
c=collections.Counter(n.op_type for n in m.graph.node); print(len(m.graph.node), dict(c)); print('opset',m.opset_import[0].version,[ (p.key,p.value[:40]) for p in m.metadata_props])
open('ops.txt','w').write(','.join(c))
PY
ALL=$(cat ops.txt)
but() { python3 - "$@" <<'PY'
import sys
a=open('ops.txt').read().split(','); print(','.join(x for x in a if x not in sys.argv[1:]))
PY
}
python3 half.py $D/model.onnx $D/model.h1.onnx "LSTM" 2>&1 | tail -2
python3 half.py $D/model.onnx $D/model.h2.onnx "$(but Conv)" 2>&1 | tail -2
python3 half.py $D/model.onnx $D/model.h3.onnx "$(but Conv MatMul Gemm)" 2>&1 | tail -2
python3 half.py $D/model.onnx $D/model.h4.onnx "$(but Conv MatMul Gemm LeakyRelu Add Mul)" 2>&1 | tail -2
ls -la $D/*.onnx | awk '{print $5/1e6, $9}'
python3 prof.py $D/model.onnx 4 2>&1 | tail -3
for t in 1 4; do for f in $D/model.onnx kokoro-int8-en-v0_19/model.int8.onnx $D/model.h1.onnx $D/model.h2.onnx $D/model.h3.onnx $D/model.h4.onnx; do python3 prof.py $f $t q 2>&1 | tail -1 | cut -c1-330; done; done
mkdir -p wav
for v in fp32 slim h1 h2 h3 h4; do for t in 1 4; do runb kokoro-$v $D $t 9 $([ $t = 4 ] && echo wav/k19$v); done; done
