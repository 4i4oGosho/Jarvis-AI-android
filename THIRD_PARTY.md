# Third-party parts

| Part | Used for | Licence |
|---|---|---|
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 1.13.8 | runs the voice on the phone | Apache-2.0 |
| [eSpeak NG](https://github.com/espeak-ng/espeak-ng) (inside sherpa-onnx) | English pronunciation; its English data is rebuilt here with the Bulgarian sounds added, see `ci/espeak/` | GPL-3.0 |
| Piper voice `en_GB-southern_english_male` | the bundled voices | trained on [OpenSLR 83](https://www.openslr.org/83/), CC BY-SA 4.0 |
| [Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M) | optional voice, downloaded on request | Apache-2.0 |
| [bgmtts](https://huggingface.co/monydochev/bgmtts) by Mony Dochev, through [bgmtts-tools](https://github.com/Bradara/bgmtts-tools) 0.4.9 | the Bulgarian voices, with their stress model and text part, see `ci/bulgarian/`; its author asks that they are not used to impersonate real people | MIT |
| [quickjs-kt wrapper](https://github.com/HarlonWang/quickjs-wrapper) with [QuickJS](https://bellard.org/quickjs/) | runs the text part of the Bulgarian voice | MIT |
| Speech embedding and mel models from [openWakeWord](https://github.com/dscripka/openWakeWord) (originally by Google) | hearing the name | Apache-2.0 |
| [Silero VAD](https://github.com/snakers4/silero-vad) | telling speech from noise | MIT |
| ERes2Net, trained on 200 000 speakers, from [3D-Speaker](https://github.com/modelscope/3D-Speaker) (`iic/speech_eres2net_base_200k_sv_zh-cn_16k-common`), as converted for sherpa-onnx | telling the owner's voice from others; stored here with 8-bit weights, see `ci/quarter.py` | Apache-2.0 |
| [Wake word benchmark](https://github.com/Picovoice/wake-word-benchmark) by Picovoice | its recordings of "Jarvis" and "computer" are what the average in `who_mean.bin` was measured on; the recordings themselves are not included | Apache-2.0 |
| [ESC-50](https://github.com/karolpiczak/ESC-50) by Karol J. Piczak | its recordings are what the sums in `assets/wake/hands.bin`, which tell hands from other knocks, were worked out from (`wakeword/claps.py`); the recordings themselves are not included. The claps in `ci/qa/claps.wav`, `claps_own.wav` and `claps_far.wav`, sent through computed rooms and microphones, are from [Clap.mp3](https://freesound.org/people/therabidfrog/sounds/76408/) by therabidfrog (CC0) | CC BY-NC 3.0, single recordings as listed there |
| [ONNX Runtime](https://github.com/microsoft/onnxruntime) 1.32 | runs the voices and the listening models | MIT |
| [ZXing](https://github.com/zxing/zxing) core | making and reading QR codes and barcodes | Apache-2.0 |
| [OkHttp](https://github.com/square/okhttp), [Apache Commons Compress](https://commons.apache.org/proper/commons-compress/), AndroidX, Kotlin | app plumbing | Apache-2.0 |
| [Exo 2](https://github.com/google/fonts/tree/main/ofl/exo2), [JetBrains Mono](https://github.com/google/fonts/tree/main/ofl/jetbrainsmono) | fonts | SIL OFL 1.1 |

Because eSpeak NG is part of the installed app, the app as a whole is distributed under the terms of the
[GNU GPL v3](https://www.gnu.org/licenses/gpl-3.0.html). The complete source is this repository.

The wake word classifier was trained by the scripts in `wakeword/` on synthetic speech from Piper and Coqui voices, with
[FLEURS](https://huggingface.co/datasets/google/fleurs) (CC BY 4.0), [LibriSpeech](https://www.openslr.org/12/) (CC BY 4.0),
[Speech Commands](https://arxiv.org/abs/1804.03209) (CC BY 4.0), [MUSAN](https://www.openslr.org/17/) and
[RIRS_NOISES](https://www.openslr.org/28/) (Apache-2.0) as everything that is *not* the name.

Online services: Google Gemini (with the owner's key), Open-Meteo, the [Norwegian Meteorological Institute](https://api.met.no/) when Open-Meteo refuses (its forecast is under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) and is only translated into other units and words here), radio-browser.info, Google News RSS, Wikipedia, DuckDuckGo, open.er-api.com, YouTube's own
search (only to find the recording that is then opened in the official app or, while the phone is locked, in
[YouTube's embedded player](https://developers.google.com/youtube/iframe_api_reference), whole and in plain view), [Photon](https://photon.komoot.io) and [OSRM](https://project-osrm.org)
with map data © OpenStreetMap contributors, ODbL.

This is a personal project. It is not made, endorsed by or connected to Marvel, Disney, Google or Samsung.
