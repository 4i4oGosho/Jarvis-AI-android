#!/usr/bin/env bash
# Makes en_dict, phontab, phonindex and phondata again: build.sh [work folder]
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd); W=${1:-$(mktemp -d)}
git clone -q https://github.com/csukuangfj/espeak-ng "$W/src"
cd "$W/src" && git checkout -q ed530aa113046142eb5115cf2fc9157854d0ffe1
python3 "$HERE/sounds.py"
cmake -S . -B "$W/build" -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DUSE_ASYNC=OFF -DUSE_MBROLA=OFF -DUSE_LIBSONIC=OFF -DUSE_LIBPCAUDIO=OFF -DUSE_KLATT=OFF -DUSE_SPEECHPLAYER=OFF -DEXTRA_cmn=OFF -DEXTRA_ru=OFF -DBUILD_ESPEAK_NG_EXE=ON -DBUILD_ESPEAK_NG_TESTS=OFF > /dev/null
make -C "$W/build" -j"$(nproc)" > "$W/make.log" 2>&1 || { tail -20 "$W/make.log"; exit 1; }
cp "$W"/build/espeak-ng-data/{en_dict,phontab,phonindex,phondata} "$HERE/"
ESPEAK_DATA_PATH="$W/build" "$W/build/src/espeak-ng-bin" -v en-us --ipa -q "Calling řħēňĭ, sir."
