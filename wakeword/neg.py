"""Turn hours of real speech, music and noise into embedding streams (negative data)."""
import argparse, io, os, subprocess, sys, tarfile, zipfile, multiprocessing as mp, urllib.request
import numpy as np
from common import Embedder, SR, channel

HF = "https://huggingface.co/datasets/google/fleurs/resolve/main/data/{l}/audio/{s}.tar.gz"
LS = "https://www.openslr.org/resources/12/{}.tar.gz"
SETS = {}
for _l in ("bg_bg", "ru_ru", "sr_rs", "mk_mk", "uk_ua", "pl_pl", "hr_hr", "en_us", "de_de", "tr_tr", "el_gr", "ro_ro"):
    SETS[f"fleurs_{_l}_train"] = HF.format(l=_l, s="train")
    SETS[f"fleurs_{_l}_dev"] = HF.format(l=_l, s="dev")
    SETS[f"fleurs_{_l}_test"] = HF.format(l=_l, s="test")
for _s in ("dev-clean", "test-clean", "dev-other", "test-other"):
    SETS[f"libri_{_s}"] = LS.format(_s)
SETS["musan"] = "https://www.openslr.org/resources/17/musan.tar.gz"
SETS["commands"] = "http://download.tensorflow.org/data/speech_commands_v0.02.tar.gz"

for _k in list(SETS):                       # the same speech in a room, and in a room with a television behind it
    SETS["rev_" + _k] = SETS["mix_" + _k] = SETS[_k]

_E = None
TV = {}


def init():
    global _E
    _E = Embedder(1)


def work(x):
    return _E(x.astype(np.float32)).astype(np.float16)


def stream(url, name, max_h):
    import soundfile as sf
    total = 0
    r = urllib.request.urlopen(url)
    with tarfile.open(fileobj=r, mode="r|gz") as t:
        for m in t:
            if not m.isfile() or not m.name.lower().endswith((".wav", ".flac")):
                continue
            if name.endswith("musan") and "/speech/" in m.name:
                continue
            d = t.extractfile(m).read()
            try:
                x, sr = sf.read(io.BytesIO(d), dtype="float32")
            except Exception:  # noqa: BLE001
                continue
            if x.ndim > 1:
                x = x.mean(1)
            if sr != SR:
                continue
            total += len(x) / SR / 3600
            yield x
            if total > max_h:
                return


def segments(url, name, max_h, seed=0):
    rng = np.random.default_rng(seed)
    buf, n = [], 0
    bank = TV["test" if "_test" in name else "train"] if name.startswith("mix_") else None
    for x in stream(url, name, max_h):
        if name.startswith(("rev_", "mix_")) and rng.random() < .85:
            x = channel(x, rng)
        p = np.abs(x).max() + 1e-6
        g = 10 ** (rng.uniform(-32, -1) / 20) / p          # random loudness, like a phone mic at any distance
        x = x * g
        if bank is not None:
            s = rng.integers(0, len(bank) - len(x) - 1)
            t = bank[s:s + len(x)].astype(np.float32) / 32768
            x = x + t / (np.sqrt((t ** 2).mean()) + 1e-6) * (np.sqrt((x ** 2).mean()) + 1e-7) / 10 ** (rng.uniform(-3, 25) / 20)
            x = x / max(1.0, np.abs(x).max())
        x = x + rng.normal(0, 10 ** (rng.uniform(-80, -55) / 20), len(x))
        buf.append(np.clip(x * 32767, -32768, 32767).astype(np.int16))
        n += len(x)
        if n > 40 * SR:
            yield np.concatenate(buf)
            buf, n = [], 0
    if n > 2 * SR:
        yield np.concatenate(buf)


def main():
    a = argparse.ArgumentParser()
    a.add_argument("--sets", required=True)
    a.add_argument("--out", required=True)
    a.add_argument("--max-hours", type=float, default=12)
    a.add_argument("--tv", default="")
    o = a.parse_args()
    if o.tv:
        d = np.load(o.tv)
        TV.update({k: d[k] for k in d.files})
    os.makedirs(o.out, exist_ok=True)
    Embedder(1)
    with mp.Pool(os.cpu_count(), initializer=init) as pool:
        for s in o.sets.split(","):
            try:
                res = list(pool.imap(work, segments(SETS[s], s, o.max_hours), chunksize=1))
            except Exception as e:  # noqa: BLE001
                print("FAILED", s, repr(e), flush=True)
                continue
            if not res:
                print("EMPTY", s)
                continue
            e = np.concatenate(res)
            np.savez(f"{o.out}/{s}.npz", emb=e, seg=np.cumsum([len(r) for r in res]))
            print(s, "hours", round(len(e) * 0.08 / 3600, 2), flush=True)


if __name__ == "__main__":
    main()
