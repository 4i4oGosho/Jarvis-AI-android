set -u
lscpu | grep "Model name"; gcc -shared -fPIC -O2 -o mask.so mask.c -ldl
R=https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models
curl -fsSL --retry 3 -o x.tar.bz2 "$R/kokoro-int8-en-v0_19.tar.bz2" && tar xjf x.tar.bz2; cp kokoro-int8-en-v0_19/voices.bin /tmp/voices.bin
pip install -q --break-system-packages numpy onnxruntime==1.32.0 2>&1 | tail -1
export LD_PRELOAD=$PWD/mask.so; python3 leak.py kokoro-int8-en-v0_19/model.int8.onnx 200
