set -u
R=https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models
pip install -q --break-system-packages numpy onnx onnxruntime 2>&1 | tail -1; pip list 2>/dev/null | grep -i -E "sherpa|onnx"
gcc -shared -fPIC -O2 -o mask.so mask.c -ldl
get() { [ -d "$1" ] || { curl -fsSL --retry 3 -o x.tar.bz2 "$R/$1.tar.bz2" && tar xjf x.tar.bz2 && rm x.tar.bz2; }; }
for m in kokoro-int8-en-v0_19 kokoro-en-v0_19; do get $m; done
D=kokoro-en-v0_19; cp $D/voices.bin /tmp/voices.bin
python3 conv16.py $D/model.onnx $D/model.hc.onnx Conv 2>&1 | tail -2
python3 conv16.py $D/model.onnx $D/model.hct.onnx Conv,ConvTranspose 2>&1 | tail -2
go() { for t in 1 2 3 4; do for f in $D/model.onnx kokoro-int8-en-v0_19/model.int8.onnx $D/model.hc.onnx $D/model.hct.onnx; do timeout 200 python3 prof.py $f $t q 2>&1 | tail -1 | cut -c1-230; done; done; }
for v in 1.32.0 1.31.1 1.30.0 1.29.1 1.28.2; do
  pip install -q --break-system-packages onnxruntime==$v 2>&1 | tail -1
  echo "== engine $v, with SVE"; [ $v = 1.32.0 ] && go
  echo "== engine $v, without SVE, as on his phone"; LD_PRELOAD=$PWD/mask.so python3 -c "import ctypes; g=ctypes.CDLL(None).getauxval; g.restype=ctypes.c_ulong; print(hex(g(16)),hex(g(26)))"; export LD_PRELOAD=$PWD/mask.so; go; unset LD_PRELOAD
done
