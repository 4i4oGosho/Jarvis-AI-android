set -u
runb() { timeout 200 python3 bench.py "$@" 2>&1 | grep -vE "sherpa-onnx/csrc|OOV" | tail -3; }
R=https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models
lscpu | grep -E "Model name|^CPU\(s\)" | cut -c1-300
pip install -q --break-system-packages "sherpa-onnx==1.13.8" numpy onnx onnxruntime 2>&1 | tail -1; pip list 2>/dev/null | grep -i -E "sherpa|onnx"
find / -name "libonnxruntime*" -not -path "/proc/*" 2>/dev/null | head; for f in $(find / -name "libonnxruntime*.so*" -not -path "/proc/*" 2>/dev/null | head -3); do strings -n 5 $f | grep -E "^1\.[0-9]+\.[0-9]+$" | head -2; done
get() { [ -d "$1" ] || { curl -fsSL --retry 3 -o x.tar.bz2 "$R/$1.tar.bz2" && tar xjf x.tar.bz2 && rm x.tar.bz2; }; }
for m in kokoro-int8-en-v0_19 kokoro-en-v0_19; do get $m; done
D=kokoro-en-v0_19; cp $D/voices.bin /tmp/voices.bin
python3 conv16.py $D/model.onnx $D/model.hc.onnx Conv 2>&1 | tail -2
python3 conv16.py $D/model.onnx $D/model.hct.onnx Conv,ConvTranspose 2>&1 | tail -2
python3 conv16.py $D/model.onnx $D/model.h0.onnx None 2>&1 | tail -2
ls -la $D/*.onnx | awk '{print $5/1e6, $9}'
for t in 1 4; do for f in $D/model.onnx kokoro-int8-en-v0_19/model.int8.onnx $D/model.hc.onnx $D/model.hct.onnx; do timeout 200 python3 prof.py $f $t q 2>&1 | tail -1 | cut -c1-330; done; done
timeout 300 python3 cmp.py $D/model.onnx $D/model.h0.onnx $D/model.hc.onnx $D/model.hct.onnx 2>&1 | tail -3
mkdir -p wav
for v in fp32 h0 hc hct; do for t in 1 2 3 4; do runb kokoro-$v $D $t 9 $([ $t = 4 ] && echo wav/k19$v); done; done
