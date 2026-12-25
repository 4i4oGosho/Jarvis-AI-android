#!/usr/bin/env bash
# Brings the big files the app is built from. They are pinned by checksum and never committed.
set -euo pipefail
cd "$(dirname "$0")/.."
R=https://github.com/k2-fsa/sherpa-onnx/releases/download
get() { # url file sha256
  mkdir -p "$(dirname "$2")"
  if [ -f "$2" ] && echo "$3  $2" | sha256sum -c --status; then return; fi
  curl -fsSL --retry 5 --retry-all-errors -o "$2" "$1"
  echo "$3  $2" | sha256sum -c
}
# 1.13.8 is the last version that still pronounces English by itself (eSpeak NG built in). The static build carries
# its own ONNX Runtime inside, so it cannot clash with the one the wake word uses.
get $R/v1.13.8/sherpa-onnx-static-link-onnxruntime-1.13.8.aar build-cache/sherpa.aar b22c3fc1b6a45666d28892bb2f7694beeb77a8362d7ebd77c1a5431ec9435471
# The full-precision voice, not the quantised one: that file is smaller, but on a phone it needs two to four times as
# long for the same sentence. ci/slim.py halves this one without changing what it computes.
get $R/tts-models/vits-piper-en_GB-southern_english_male-medium.tar.bz2 build-cache/voice-full.tar.bz2 f5525a6fd9a2fc0ab930ea70da6e3bcf207922a9f701acb0324ba2f59e4ca9ba

mkdir -p app/libs
cp build-cache/sherpa.aar app/libs/sherpa-onnx.aar
zip -q -d app/libs/sherpa-onnx.aar 'jni/x86/*' 'jni/armeabi-v7a/*'      # phones are arm64, the test emulator is x86_64

V=app/src/main/assets/voice
if [ ! -f $V/en_GB.onnx ]; then
  T=$(mktemp -d)
  tar xjf build-cache/voice-full.tar.bz2 -C "$T"
  S=$T/vits-piper-en_GB-southern_english_male-medium
  mkdir -p $V/espeak-ng-data/lang/gmw
  python3 -c 'import onnx, numpy' 2>/dev/null || pip install -q --break-system-packages onnx==1.17.0 numpy || pip install -q onnx==1.17.0 numpy
  python3 ci/slim.py "$S"/en_GB-southern_english_male-medium.onnx $V/en_GB.onnx
  cp "$S"/tokens.txt $V/
  for f in phondata phonindex phontab intonations en_dict; do cp "$S/espeak-ng-data/$f" $V/espeak-ng-data/; done
  cp "$S"/espeak-ng-data/lang/gmw/en* $V/espeak-ng-data/lang/gmw/
  rm -rf "$T"
fi
du -sh $V app/libs
