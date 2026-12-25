"""Hours of a television talking in the next corner: speech in several languages, now and then with music under it.

`train` and `test` hold different people, so that the held-out voices are also tried in front of programmes never heard before."""
import sys
import numpy as np
import scipy.signal as ss
from common import SR
from neg import SETS, stream

out, noise = sys.argv[1], sys.argv[2]
rng = np.random.default_rng(5)
music = np.load(noise)["audio"][-24 * 60 * SR:].astype(np.float32) / 32768        # the music is at the end of that file
WANT = {"train": [("fleurs_en_us_train", .9), ("libri_dev-clean", .5), ("fleurs_bg_bg_train", .5), ("fleurs_ru_ru_train", .25), ("fleurs_de_de_train", .2)],
        "test": [("fleurs_en_us_dev", .3), ("fleurs_bg_bg_dev", .15), ("fleurs_hr_hr_dev", .1)]}


def room(n, rng):
    h = rng.normal(0, 1, n) * np.exp(-np.arange(n) / (n / rng.uniform(4, 9)))
    h[0] = rng.uniform(2, 8)
    return h / np.sqrt((h ** 2).sum())


def programme(x, rng):
    """Forty seconds as they arrive from a loudspeaker across the room."""
    x = x / (np.sqrt((x ** 2).mean()) + 1e-6)
    if rng.random() < .35:
        s = rng.integers(0, len(music) - len(x))
        m = music[s:s + len(x)]
        x = x + m / (np.sqrt((m ** 2).mean()) + 1e-6) * 10 ** (rng.uniform(-22, 0) / 20)
    b, a = ss.butter(2, [rng.uniform(90, 260) / (SR / 2), rng.uniform(3800, 7600) / (SR / 2)], "band")
    x = ss.lfilter(b, a, x)
    x = ss.fftconvolve(x, room(int(SR * rng.uniform(.12, .5)), rng))[:len(x)]
    return x / (np.sqrt((x ** 2).mean()) + 1e-6)


res = {}
for part, sets in WANT.items():
    done, n = [], 0
    for name, hours in sets:
        buf, m, got = [], 0, 0
        try:
            for x in stream(SETS[name], name, hours):
                x = x / (np.abs(x).max() + 1e-6) * 10 ** (rng.uniform(-7, 0) / 20)
                buf.append(np.concatenate([x, np.zeros(int(SR * rng.uniform(0, .5)), np.float32)]))
                m += len(buf[-1])
                if m > 40 * SR:
                    y = programme(np.concatenate(buf), rng)
                    done.append(np.clip(y * 2300, -32768, 32767).astype(np.int16))
                    got += len(y)
                    buf, m = [], 0
        except Exception as e:  # noqa: BLE001
            print("FAILED", name, repr(e), flush=True)
        print(part, name, round(got / SR / 60, 1), "min", flush=True)
    order = rng.permutation(len(done))
    res[part] = np.concatenate([done[i] for i in order])
np.savez(out, **res)
print({k: round(len(v) / SR / 60, 1) for k, v in res.items()}, "minutes")
