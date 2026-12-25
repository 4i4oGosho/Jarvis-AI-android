set -u
R=https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models
lscpu | grep -E "Model name|^CPU\(s\)|MHz|Flags" | cut -c1-300
pip install -q --break-system-packages sherpa-onnx numpy onnx onnxconverter-common 2>&1 | tail -1; pip list 2>/dev/null | grep -i -E "sherpa|onnx"
get() { [ -d "$1" ] || { curl -fsSL --retry 3 -o x.tar.bz2 "$R/$1.tar.bz2" && ls -la x.tar.bz2 | awk '{print $5/1e6 " MB '$1'"}' && tar xjf x.tar.bz2 && rm x.tar.bz2; }; }
for m in kokoro-int8-en-v0_19 kokoro-en-v0_19 kokoro-multi-lang-v1_0 kokoro-int8-multi-lang-v1_0 vits-piper-en_GB-southern_english_male-medium; do get $m; done
ls -la kokoro-en-v0_19 kokoro-multi-lang-v1_0 | head -30
python3 slim.py kokoro-en-v0_19/model.onnx kokoro-en-v0_19/model.slim.onnx && ls -la kokoro-en-v0_19/model.slim.onnx
mkdir -p wav
for t in 1 2 3 4; do python3 bench.py kokoro-int8 kokoro-int8-en-v0_19 $t 9; done
for t in 1 2 3 4; do python3 bench.py kokoro-fp32 kokoro-en-v0_19 $t 9; done
for t in 2 3 4; do python3 bench.py kokoro-slim kokoro-en-v0_19 $t 9; done
python3 bench.py kokoro-int8 kokoro-int8-en-v0_19 4 9 wav/k19int8
python3 bench.py kokoro-fp32 kokoro-en-v0_19 4 9 wav/k19fp32
python3 bench.py kokoro-slim kokoro-en-v0_19 4 9 wav/k19slim
for t in 2 4; do python3 bench.py kokoro-v1 kokoro-multi-lang-v1_0 $t 26; done
python3 bench.py kokoro-v1 kokoro-multi-lang-v1_0 4 26 wav/k10
for t in 1 2 3 4; do python3 bench.py piper vits-piper-en_GB-southern_english_male-medium $t 7; done
