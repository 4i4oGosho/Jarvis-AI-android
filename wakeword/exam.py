"""Hours of television with the finished ear next to it. Every time it believes it has heard the name is printed with its score and
with how loud the "name" was against the last half minute, because that is how the app tells a voice in the room from one on the screen."""
import argparse, sys
import numpy as np
import onnxruntime as ort
from common import Embedder, SR, end_sample
from neg import SETS, stream


def level(x):
    n = len(x) // 1280
    return 20 * np.log10(np.sqrt((x[:n * 1280].reshape(n, 1280).astype(np.float32) ** 2).mean(1)) / 32768 + 1e-6)


def loudness(lv, i, back=375, name=17):
    """[i] is the frame at which the name ended: its loudest frame against the 95th percentile of the half minute before it."""
    a = lv[max(0, i - name - back):max(1, i - name)]
    return float(lv[max(0, i - name):i + 1].max() - np.percentile(a, 95)), float(np.percentile(a, 95))


def main():
    a = argparse.ArgumentParser()
    a.add_argument("--model", required=True)
    a.add_argument("--noise", required=True)
    a.add_argument("--sets", default="fleurs_en_us_test,fleurs_en_us_dev,fleurs_bg_bg_test,fleurs_bg_bg_dev,fleurs_de_de_test,fleurs_ru_ru_test,fleurs_hr_hr_test")
    a.add_argument("--hours", type=float, default=1.6)
    o = a.parse_args()
    sys.argv = ["tv.py", "/tmp/unused.npz", o.noise]
    import importlib.util
    src = open(__file__.replace("exam.py", "tv.py")).read().split("res = {}")[0]
    tv = {}
    exec(compile(src, "tv.py", "exec"), tv)                       # only its loudspeaker across the room
    emb, clf = Embedder(4), ort.InferenceSession(o.model)
    rng = np.random.default_rng(21)
    total, n = 0.0, 0
    for name in o.sets.split(","):
        buf, m = [], 0
        try:
            for x in stream(SETS[name], name, o.hours):
                x = x / (np.abs(x).max() + 1e-6) * 10 ** (rng.uniform(-7, 0) / 20)
                buf.append(np.concatenate([x, np.zeros(int(SR * rng.uniform(0, .5)), np.float32)]))
                m += len(buf[-1])
                if m < 240 * SR:
                    continue
                y = np.concatenate([tv["programme"](c, rng) for c in np.array_split(np.concatenate(buf), 6)]) * 10 ** (rng.uniform(-38, -18) / 20)
                y = np.clip(y * 32768 + rng.normal(0, 12, len(y)), -32768, 32767)
                buf, m = [], 0
                e = emb(y)
                w = np.lib.stride_tricks.sliding_window_view(e, 16, 0).transpose(0, 2, 1)
                p = np.concatenate([clf.run(None, {"x": w[i:i + 1].astype(np.float32)})[0].ravel() for i in range(len(w))])
                lv = level(y)
                total += len(y) / SR / 3600
                last = -99
                for i in np.where((p[1:] > .5) & (p[:-1] > .35))[0] + 1:
                    if i - last > 18:
                        j = i + int(np.argmax(p[i:i + 6]))
                        k = min(len(lv) - 1, end_sample(j + 15) // 1280)
                        d, bed = loudness(lv, k)
                        print("HIT", name, round(float(p[j]), 3), round(float(p[j - 1]), 3), round(d, 1), round(bed, 1), flush=True)
                        n += 1
                    last = i
        except Exception as ex:  # noqa: BLE001
            print("FAILED", name, repr(ex), flush=True)
        print("SO FAR", name, round(total, 2), "hours", n, "hits", flush=True)


if __name__ == "__main__":
    main()
