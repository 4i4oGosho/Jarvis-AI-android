"""How the numbers behind "is it his voice?" were made and checked.

  who.py mean <who.onnx> <wake-word-benchmark/audio>            writes who_mean.bin: what everybody sounds like when he says "Jarvis", and when he talks
  who.py test <who.onnx> <who_mean.bin> <AudioMNIST/data>       fifty people who are not in there: how often the owner is turned away, how often a stranger gets in

The recordings are not part of this repository: https://github.com/Picovoice/wake-word-benchmark (Apache-2.0) and https://github.com/soerenab/AudioMNIST (MIT).
In the app the same is done by audio/Timbre.kt (cutting out the word, taking off what is common) and audio/Who.kt (where the line is drawn)."""
import glob, os, sys
import numpy as np, sherpa_onnx, soundfile as sf
from scipy.signal import fftconvolve, resample_poly

rng = np.random.default_rng(5)
rms = lambda x: np.sqrt((x ** 2).mean() + 1e-12)
unit = lambda v: v / np.linalg.norm(v, axis=-1, keepdims=True)
# how a voice reaches the phone: echo in seconds, how much stronger the direct sound is, how much louder than the hiss
ROOMS = {"near": (.2, 14, 30), "1 m": (.3, 6, 22), "2 m": (.4, 2, 17), "4 m": (.5, -2, 12)}


def load(f):
    x, sr = sf.read(f, dtype="float32")
    return resample_poly(x, 16000, sr).astype("float32") if sr != 16000 else x


def word(x, edge=80):
    e = np.array([rms(x[i:i + 160]) for i in range(0, len(x) - 160, 160)])
    i = np.where(e > e.max() * .06)[0]
    return x[max(0, i[0] * 160 - edge * 16):i[-1] * 160 + 160 + edge * 16]


def room(x, where):
    rt, direct, snr = ROOMS[where]
    n = int(rt * 16000)
    r = rng.standard_normal(n) * np.exp(-6.9 * np.arange(n) / 16000 / rt)
    r[:int(rng.uniform(16, 60))] = 0
    r *= 10 ** (-(direct + rng.uniform(-2, 2)) / 20) / np.sqrt((r ** 2).sum())
    r[0] = 1
    y = fftconvolve(np.pad(x, (0, 1200)), r)[:len(x) + 1200]
    f = np.fft.rfft(y)
    y = np.fft.irfft(f * 10 ** (np.interp(np.linspace(0, 1, len(f)), np.linspace(0, 1, 7), rng.uniform(-4, 4, 7)) / 20), len(y))          # no two microphones are the same
    return (y + rng.standard_normal(len(y)) * rms(x) * 10 ** (-snr / 20)).astype("float32")


class Ear:
    def __init__(self, model):
        self.net = sherpa_onnx.SpeakerEmbeddingExtractor(sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=model, num_threads=2))

    def __call__(self, x):
        s = self.net.create_stream()
        s.accept_waveform(16000, x / max(1e-4, np.abs(x).max()) * .5)
        s.input_finished()
        return unit(np.array(self.net.compute(s)))


def mean(model, audio):
    ear, places = Ear(model), list(ROOMS)[1:]
    names, other = [[word(load(f)) for f in sorted(glob.glob(f"{audio}/{w}/*.wav"))] for w in ("jarvis", "computer")]
    names, other = [[x for x in l if 4000 < len(x) < 20000] for l in (names, other)]
    said, talk = [], []
    for i, x in enumerate(names):
        said += [ear(room(x, "near")), ear(room(x, places[i % 3]))]
        y = np.concatenate([np.pad(w, (0, 2000)) for w in (other[i % len(other)], other[(i * 7 + 3) % len(other)], x)])
        talk += [ear(room(y, "near")), ear(room(y, places[i % 3]))]
    np.concatenate([np.mean(said, 0), np.mean(talk, 0)]).astype("<f4").tofile("who_mean.bin")
    print(len(names), "people's recordings,", len(said), "and", len(talk), "pieces")


def test(model, means, data):
    ear, (word_mean, talk_mean) = Ear(model), np.fromfile(means, "<f4").reshape(2, -1)
    people = {}
    for f in sorted(glob.glob(f"{data}/*/7_*_*.wav")):
        try:
            people.setdefault(os.path.basename(f).split("_")[1], []).append(word(load(f)))
        except Exception:
            pass
    people = {k: v for k, v in people.items() if len(v) >= 20}
    own = lambda x: unit(ear(x) - word_mean)
    known, calls = {}, {}
    for k, l in people.items():
        known[k] = np.array([unit(np.mean([own(room(x, "near")) for x in l[:5]], 0)), unit(np.mean([own(room(x, w)) for x in l[:5] for w in list(ROOMS)[1:]], 0))])
        calls[k] = {w: np.array([own(room(x, w)) for x in l[8:20]]) for w in ROOMS}
    print(len(people), "people, one short word, the line at 0.30")
    for w in ROOMS:
        he = np.concatenate([(calls[k][w] @ known[k].T).max(1) for k in people])
        others = np.concatenate([(calls[o][w] @ known[k].T).max(1) for k in people for o in people if o != k])
        print(f"  {w:5s} owner turned away {100 * (he < .30).mean():4.1f}%   stranger let in {100 * (others >= .30).mean():4.1f}%   taken for the owner beyond doubt {100 * (others >= .46).mean():4.1f}%")


if __name__ == "__main__":
    {"mean": mean, "test": test}[sys.argv[1]](*sys.argv[2:])
