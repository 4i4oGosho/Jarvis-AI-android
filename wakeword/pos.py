"""Place every synthetic clip in realistic audio (room, noise, speech around it) and embed it."""
import argparse, glob, multiprocessing as mp, os
import numpy as np
from common import Embedder, SR, end_sample, held

W = 16                       # classifier window: 16 embeddings (1.28 s hop span, ~2 s of audio)
_E = _A = None
_T = {}


def rir(rng):
    n = int(SR * rng.uniform(0.05, 0.45))
    h = rng.normal(0, 1, n) * np.exp(-np.arange(n) / (n / rng.uniform(4, 9)))
    h[0] = rng.uniform(4, 14)
    return h / np.sqrt((h ** 2).sum())


def init(noise_file, tv_file):
    global _E, _A, _T
    _E = Embedder(1)
    _A = np.load(noise_file)["audio"] if noise_file and os.path.exists(noise_file) else None
    if tv_file and os.path.exists(tv_file):
        d = np.load(tv_file)
        _T = {k: d[k] for k in d.files}


def warp(x, rng):
    import scipy.signal as ss
    r = rng.choice([1.0, 0.86, 0.9, 0.94, 1.06, 1.12, 1.18])
    if r != 1.0:                                   # shifts pitch and formants: a "new" speaker
        x = ss.resample_poly(x, int(round(100 * r)), 100)
    return x


def one(job):
    import scipy.signal as ss
    clip, lab, seed, k, follow, hold = job
    rng = np.random.default_rng(seed)
    out, pl, sn = [], [], []
    for kk in range(k):
        x = warp(clip.astype(np.float32) / 32768, rng)
        pre = int(SR * rng.uniform(1.3, 2.4))
        post = int(SR * rng.uniform(0.45, 0.9))
        y = np.zeros(pre + len(x) + post, np.float32)
        y[pre:pre + len(x)] += x
        end = pre + len(x)
        if follow is not None and rng.random() < 0.45:     # "Jarvis, open the camera" in one breath
            f = warp(follow.astype(np.float32) / 32768, rng)
            s = end + int(SR * rng.uniform(0.02, 0.3))
            m = min(len(f), len(y) - s)
            if m > 0:
                y[s:s + m] += f[:m] * rng.uniform(0.5, 1.1)
        if follow is not None and rng.random() < 0.2:      # someone talking right before it
            f = warp(follow.astype(np.float32) / 32768, rng)
            m = min(len(f), pre - 1600)
            y[pre - 1600 - m:pre - 1600] += f[-m:] * rng.uniform(0.3, 0.9)
        if rng.random() < 0.5:
            y = np.convolve(y, rir(rng))[:len(y)]
        if rng.random() < 0.2:                              # muffled: phone in a pocket
            b, a = ss.butter(2, rng.uniform(1200, 3500) / (SR / 2))
            y = ss.lfilter(b, a, y)
        p = np.sqrt((y[pre:end] ** 2).mean()) + 1e-9
        snr = 99.0
        if _T and rng.random() < 0.5:                       # a television goes on talking before, during and after it
            bank = _T["test" if hold else "train"]
            s = rng.integers(0, len(bank) - len(y) - 1)
            n = bank[s:s + len(y)].astype(np.float32) / 32768
            snr = float(rng.uniform(1, 28))
            y = y + n / (np.sqrt((n ** 2).mean()) + 1e-6) * p / 10 ** (snr / 20)
            y = y + rng.normal(0, p / 10 ** (rng.uniform(20, 50) / 20), len(y))
        elif _A is not None and rng.random() < 0.75:
            s = rng.integers(0, len(_A) - len(y) - 1)
            n = _A[s:s + len(y)].astype(np.float32) / 32768
            y = y + n / (np.sqrt((n ** 2).mean()) + 1e-6) * p / 10 ** (rng.uniform(-1, 25) / 20)
        else:
            y = y + rng.normal(0, p / 10 ** (rng.uniform(8, 45) / 20), len(y))
        y = y / (np.abs(y).max() + 1e-9) * 10 ** (rng.uniform(-30, -1) / 20)
        e = _E(np.clip(y * 32767, -32768, 32767))
        ends = np.array([end_sample(t) for t in range(len(e))])
        lo, hi = (end - 800, end + 3200) if lab else (end - 1600, end + 5600)
        for t in np.where((ends >= lo) & (ends <= hi))[0]:
            if t >= W - 1:
                out.append(e[t - W + 1:t + 1].astype(np.float16))
                pl.append(kk)
                sn.append(snr)
    return lab, (np.stack(out) if out else np.zeros((0, W, 96), np.float16)), pl, sn


def main():
    a = argparse.ArgumentParser()
    a.add_argument("--tts", required=True)
    a.add_argument("--noise", default="")
    a.add_argument("--tv", default="")
    a.add_argument("--out", required=True)
    a.add_argument("--k", type=int, default=4)
    o = a.parse_args()
    d = np.load(o.tts, allow_pickle=False)
    au, off, lab, model, sid = d["audio"], d["off"], d["lab"], d["model"], d["sid"]
    negs = np.where(lab == 0)[0]
    rng = np.random.default_rng(7)

    def jobs():
        for i in range(len(lab)):
            j = int(rng.choice(negs)) if len(negs) else None
            f = au[off[j]:off[j + 1]] if j is not None else None
            yield au[off[i]:off[i + 1]], int(lab[i]), int(rng.integers(1 << 31)), o.k if lab[i] else max(1, o.k // 2), f, held(model[i], sid[i])

    Embedder(1)
    X, y, g, q, z = [], [], [], [], []
    with mp.Pool(os.cpu_count(), initializer=init, initargs=(o.noise, o.tv)) as pool:
        for i, (l, w, pl, sn) in enumerate(pool.imap(one, jobs(), chunksize=8)):
            X.append(w)
            y += [l] * len(w)
            g += [i] * len(w)
            q += [i * 16 + v for v in pl]
            z += sn
    X = np.concatenate(X)
    np.savez(o.out, x=X, y=np.array(y, np.int8), clip=np.array(g, np.int32), place=np.array(q, np.int32),
             model=model, sid=sid, snr=np.array(z, np.float32))
    print(o.tts, X.shape, "positive windows", int(sum(y)))


if __name__ == "__main__":
    main()
