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
# 1.13.8 is the last version that still pronounces English by itself (eSpeak NG built in). It comes with ONNX Runtime 1.28;
# its own copy is left out and it is joined to the 1.32 that the wake word uses. For a second of the natural voice an ARM
# processor without SVE, like the ones in phones, works 0.73 s with the old one and 0.14 s with the new one (four threads).
get $R/v1.13.8/sherpa-onnx-1.13.8.aar build-cache/sherpa.aar 633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96
# The full-precision voice, not the quantised one: that file is smaller, but on a phone it needs two to four times as
# long for the same sentence. ci/slim.py halves this one without changing what it computes.
get $R/tts-models/vits-piper-en_GB-southern_english_male-medium.tar.bz2 build-cache/voice-full.tar.bz2 f5525a6fd9a2fc0ab930ea70da6e3bcf207922a9f701acb0324ba2f59e4ca9ba

# The voice for Bulgarian: bgmtts2 0.4.9 by Mony Dochev (MIT), with the dictionaries it needs; see ci/bulgarian
get https://github.com/Bradara/bgmtts-tools/releases/download/v0.4.9/bgmtts-chrome-0.4.9.zip build-cache/bulgarian.zip 2818b8da0d07b761d74af9c035e5faee63cb8c7f11aa3f85469d94cde3581d68

# Whose voice it is: ERes2Net, trained on two hundred thousand speakers by the 3D-Speaker project (Apache 2.0). What all voices have in common
# when they say "Jarvis" and when they talk stands in assets/wake/who_mean.bin; it was measured on the recordings of Picovoice's wake word benchmark (Apache 2.0).
get $R/speaker-recongition-models/3dspeaker_speech_eres2net_base_200k_sv_zh-cn_16k-common.onnx build-cache/who.onnx 78d4730ad5a6dc1ed86914e2d76c796c6bfc6852f558dd1cbb9b16abd3c3f672
W=app/src/main/assets/wake/who.onnx
if [ ! -f $W ]; then
  python3 -c 'import onnx, numpy' 2>/dev/null || pip install -q --break-system-packages onnx numpy || pip install -q onnx numpy
  python3 ci/quarter.py build-cache/who.onnx $W
fi

mkdir -p app/libs
cp build-cache/sherpa.aar app/libs/sherpa-onnx.aar
zip -q -d app/libs/sherpa-onnx.aar 'jni/x86/*' 'jni/armeabi-v7a/*' '*/libonnxruntime.so' '*/libsherpa-onnx-c*-api.so'      # phones are arm64, the test emulator is x86_64
( cd app/libs && unzip -qo sherpa-onnx.aar 'jni/*/libsherpa-onnx-jni.so' && python3 ../../ci/engine.py jni/*/libsherpa-onnx-jni.so && zip -q sherpa-onnx.aar jni/*/libsherpa-onnx-jni.so && rm -rf jni )

V=app/src/main/assets/voice
if [ ! -f $V/en_GB.onnx ]; then
  T=$(mktemp -d)
  tar xjf build-cache/voice-full.tar.bz2 -C "$T"
  S=$T/vits-piper-en_GB-southern_english_male-medium
  mkdir -p $V/espeak-ng-data/lang/gmw
  python3 -c 'import onnx, numpy' 2>/dev/null || pip install -q --break-system-packages onnx numpy || pip install -q onnx numpy
  python3 ci/slim.py "$S"/en_GB-southern_english_male-medium.onnx $V/en_GB.onnx
  cp "$S"/tokens.txt $V/
  for f in phondata phonindex phontab intonations en_dict; do cp "$S/espeak-ng-data/$f" $V/espeak-ng-data/; done
  cp "$S"/espeak-ng-data/lang/gmw/en* $V/espeak-ng-data/lang/gmw/
  rm -rf "$T"
fi
# eSpeak NG's own data with a few more sounds in it, so that Bulgarian names can be said the Bulgarian way; see ci/espeak
cp ci/espeak/{en_dict,phontab,phonindex,phondata} $V/espeak-ng-data/
if [ ! -f $V/bulgarian/en_bg.tsv ]; then
  mkdir -p $V/bulgarian
  unzip -qoj build-cache/bulgarian.zip assets/{text.fp16.onnx,decoder.mix.onnx,stress_small.onnx,voices.json,symbols.json,vocab.txt,num_stress.json,acronyms.json,en_bg.tsv.gz} -d $V/bulgarian
  gunzip -f $V/bulgarian/en_bg.tsv.gz
fi
cp ci/bulgarian/{frontend.js,LICENSE} $V/bulgarian/
du -sh $V app/libs
