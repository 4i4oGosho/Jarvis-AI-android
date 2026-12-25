"""Shared helpers for training the on-device "Jarvis / Джарвис" wake word.

Feature extractor: Google's speech embedding network in the ONNX form published by
openWakeWord (Apache-2.0). Only the small classifier on top of it is trained here.
"""
import os, sys, tarfile, urllib.request, numpy as np

SR = 16000
OWW = "https://github.com/dscripka/openWakeWord/releases/download/v0.5.1/"
TTS = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/"
CACHE = os.environ.get("WW_CACHE", "cache")


def fetch(url, path):
    if os.path.exists(path) and os.path.getsize(path) > 0:
        return path
    os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    for attempt in range(4):
        try:
            urllib.request.urlretrieve(url, path + ".part")
            os.replace(path + ".part", path)
            return path
        except Exception as e:  # noqa: BLE001
            print("retry", url, e, file=sys.stderr)
    raise RuntimeError("download failed: " + url)


HOLD_MODELS = ("vits-piper-ru_RU-irina-medium-int8", "vits-coqui-bg-cv", "vits-piper-uk_UA-lada-x_low-int8",
               "vits-piper-cs_CZ-jirka-medium-int8", "vits-piper-pl_PL-gosia-medium-int8", "vits-piper-tr_TR-fettah-medium-int8",
               "vits-piper-en_GB-alan-medium-int8")


def held(model, sid):
    """Voices that are never trained on, only tried."""
    return str(model) in HOLD_MODELS or "libritts" in str(model) and int(sid) >= 820


class Embedder:
    """16 kHz int16-range audio -> one 96-d embedding every 80 ms."""

    def __init__(self, threads=1):
        import onnxruntime as ort
        so = ort.SessionOptions()
        so.intra_op_num_threads = threads
        so.inter_op_num_threads = 1
        self.mel = ort.InferenceSession(fetch(OWW + "melspectrogram.onnx", f"{CACHE}/melspectrogram.onnx"), so,
                                        providers=["CPUExecutionProvider"])
        self.emb = ort.InferenceSession(fetch(OWW + "embedding_model.onnx", f"{CACHE}/embedding_model.onnx"), so,
                                        providers=["CPUExecutionProvider"])
        self.mi = self.mel.get_inputs()[0].name
        self.ei = self.emb.get_inputs()[0].name

    def __call__(self, x):
        """x: float32 in int16 range. Returns [T, 96]; embedding t covers mel frames [8t, 8t+76)."""
        x = np.asarray(x, np.float32)
        if len(x) < 12640:
            x = np.pad(x, (12640 - len(x), 0))
        m = np.squeeze(self.mel.run(None, {self.mi: x[None]})[0]) / 10 + 2
        n = (m.shape[0] - 76) // 8 + 1
        idx = np.arange(76)[None] + 8 * np.arange(n)[:, None]
        w = m[idx][..., None].astype(np.float32)
        out = [np.squeeze(self.emb.run(None, {self.ei: w[i:i + 64]})[0], (1, 2)) for i in range(0, n, 64)]
        return np.concatenate(out)


def end_sample(t):
    """Last audio sample seen by embedding index t (mel frame f ends at f*160 + 512 roughly)."""
    return (8 * t + 75) * 160 + 512


def channel(x, rng):
    """From a mouth or a loudspeaker to the telephone: through a room, and often through a narrower band. Whoever hears this only
    behind the name and never behind other words will take the echo itself for the name."""
    import scipy.signal as ss
    if rng.random() < .85:
        n = int(SR * rng.uniform(.05, .5))
        h = rng.normal(0, 1, n) * np.exp(-np.arange(n) / (n / rng.uniform(4, 9)))
        h[0] = rng.uniform(2, 13)
        x = ss.fftconvolve(x, h / np.sqrt((h ** 2).sum()))[:len(x)]
    if rng.random() < .5:
        b, a = ss.butter(2, [rng.uniform(80, 260) / (SR / 2), rng.uniform(2800, 7600) / (SR / 2)], "band")
        x = ss.lfilter(b, a, x)
    return x.astype(np.float32)


def load_wav(path):
    import soundfile as sf
    x, sr = sf.read(path, dtype="float32", always_2d=False)
    if x.ndim > 1:
        x = x.mean(1)
    if sr != SR:
        import scipy.signal as ss
        from math import gcd
        g = gcd(sr, SR)
        x = ss.resample_poly(x, SR // g, sr // g).astype(np.float32)
    return x


def trim(x, db=-38.0, pad=0.02):
    if len(x) < 400:
        return x
    f = 160
    n = len(x) // f
    e = 20 * np.log10(np.sqrt((x[:n * f].reshape(n, f) ** 2).mean(1)) + 1e-7)
    k = np.where(e > e.max() + db)[0]
    if len(k) == 0:
        return x
    p = int(pad * SR)
    return x[max(0, k[0] * f - p):min(len(x), (k[-1] + 1) * f + p)]
