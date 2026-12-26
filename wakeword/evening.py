"""An evening of drama: real speech from a loudspeaker across the room, with the pauses of a film, and next to it the whole decision of the
app, frame by frame. Counts how often it would have answered an actor. evening.py --assets dir --ears v32=a.onnx,v33=b.onnx --sets ... """
import argparse
import sys
import numpy as np
import onnxruntime as ort
from common import SR
from neg import SETS, stream

HOP = 1280


def options(n=1):
    o = ort.SessionOptions()
    o.intra_op_num_threads = n
    return o


def db(f):
    return 20 * np.log10(np.sqrt(np.mean(f.astype(np.float64) ** 2)) / 32768 + 1e-6)


class Vad:
    s = None

    def __init__(self):
        self.h, self.c, self.b, self.p = np.zeros((2, 1, 64), np.float32), np.zeros((2, 1, 64), np.float32), np.zeros(0, np.float32), 0.0

    def feed(self, f):
        self.b, best = np.concatenate([self.b, f / 32768.0]), -1.0
        while len(self.b) >= 512:
            o = Vad.s.run(None, {"x": self.b[:512][None].astype(np.float32), "h": self.h, "c": self.c})
            self.b, self.h, self.c, best = self.b[512:], o[1], o[2], max(best, float(o[0].ravel()[0]))
        if best >= 0:
            self.p = best
        return self.p


class Ear:
    """WakeWord.kt: mel frames, a gate that sleeps in silence, embeddings; several classifiers may look at the same ones."""

    def __init__(self, assets, models):
        self.mel, self.emb = ort.InferenceSession(assets + "/melspectrogram.onnx", options()), ort.InferenceSession(assets + "/embedding_model.onnx", options())
        self.clf = {k: ort.InferenceSession(v, options()) for k, v in models.items()}
        self.mi, self.ei = self.mel.get_inputs()[0].name, self.emb.get_inputs()[0].name
        self.tail, self.frames, self.vecs = np.zeros(480, np.float32), np.zeros((196, 32), np.float32), np.zeros((16, 96), np.float32)
        self.seen, self.quiet, self.warm, self.floor = 0, 100, False, None

    def process(self, pcm):
        zero = {k: np.zeros(2) for k in self.clf}
        x = np.concatenate([self.tail, pcm.astype(np.float32)])
        self.tail = pcm[-480:].astype(np.float32)
        m = np.squeeze(self.mel.run(None, {self.mi: x[None]})[0]) / 10 + 2
        self.frames = np.concatenate([self.frames[8:], m])
        self.seen += 1
        e = max(m[f, 4:28].mean() for f in range(8))
        self.floor = e if self.floor is None else self.floor + (e - self.floor) * (.35 if e < self.floor else .004)
        self.quiet = 0 if e > self.floor + .42 else self.quiet + 1
        if self.seen < 25:
            return zero
        if self.quiet > 12:
            self.warm = False
            return zero
        need = 1 if self.warm else 16
        b = np.stack([self.frames[196 - n * 8 - 76:196 - n * 8] for n in range(need - 1, -1, -1)])[..., None].astype(np.float32)
        self.vecs = np.concatenate([self.vecs[need:], self.emb.run(None, {self.ei: b})[0].reshape(need, 96)])
        self.warm = True
        return {k: c.run(None, {"x": self.vecs[None]})[0].ravel() for k, c in self.clf.items()}


def two(a, b, x):
    return a >= x and b >= x * .7


def v25(p, q, out, t2, t30):
    return two(p[-1], q[-1], .68)


def v32(p, q, out, t2, t30):
    return (two(p[0], q[0], .8) and out >= 4 or two(p[0], q[0], .99) and out >= 0) if t2 > .2 else two(max(p), max(q), .68)


def v33(p, q, out, t2, t30):
    if t2 > .2 or t30 > .12:
        return out >= 10 and two(p[0], q[0], .68) or out >= 4 and two(p[0], q[0], .85) or out >= 1 and two(p[0], q[0], .99)
    return two(p[0], q[0], .68) or two(p[-1], q[-1], .85)


def v34(p, q, out, t2, t30):
    """As v33, but a word that could hardly be more like the name counts when it is as loud as the talk before it: he may be sitting among people."""
    if t2 > .2 or t30 > .12:
        return out >= 10 and two(p[0], q[0], .68) or out >= 4 and two(p[0], q[0], .85) or out >= -3 and two(p[0], q[0], .99)
    return two(p[0], q[0], .68) or two(p[-1], q[-1], .85)


def v34_loud(p, q, out, t2, t30):
    """The worst case: a television exactly as loud as he usually is."""
    return v34(p, q, out, t2, t30) or out >= -3 and two(p[0], q[0], .95)


class Twice:
    """Whoever is not heard says it once more: the second time within twelve seconds counts, however soft it is. [near]: what counts at once
    because both ears agree; that much is asked in a car, and at home of a voice as loud as his."""
    now = 0

    def __init__(self, base, near=None):
        self.base, self.near, self.missed, self.before = base, near, -10 ** 9, -10 ** 9

    def __call__(self, p, q, out, t2, t30):
        if max(p) < .68 or max(q) < .476:
            return False
        if Twice.now - self.missed > 11:
            self.before = self.missed
        ok = self.base(p, q, out, t2, t30)
        if not ok and (t2 > .2 or t30 > .12):
            agree = self.near is not None and min(p) >= self.near[0] and max(p) >= self.near[1] and max(q) >= .6
            ok = agree or Twice.now - self.before < 150 and (two(p[0], q[0], .85) or two(p[-1], q[-1], .9))
        if ok:
            self.missed = -10 ** 9
        elif max(p) >= .85:
            self.missed = Twice.now
        return ok


RULES = {"v25": ("v32", v25), "v34": ("v33", v34), "v34_loud": ("v33", v34_loud), "v48": ("v33", Twice(v34)), "v48_loud": ("v33", Twice(v34_loud, (.95, .95))), "v48_car": ("v33", Twice(v34, (.85, .93)))}


def main():
    a = argparse.ArgumentParser()
    a.add_argument("--assets", required=True)
    a.add_argument("--ears", required=True)
    a.add_argument("--noise", required=True)
    a.add_argument("--sets", required=True)
    a.add_argument("--hours", type=float, default=1.0)
    o = a.parse_args()
    Vad.s = ort.InferenceSession(o.assets + "/silero_vad.onnx", options())
    sys.argv = ["tv.py", "/tmp/unused.npz", o.noise]
    tv = {}
    exec(compile(open(__file__.replace("evening.py", "tv.py")).read().split("res = {}")[0], "tv.py", "exec"), tv)     # only its loudspeaker across the room
    rng = np.random.default_rng(31)
    ear, vad, was = Ear(o.assets, dict(x.split("=") for x in o.ears.split(","))), Vad(), False
    lv, sp, last, cool, n = [], [], {k: np.zeros(2) for k in ear.clf}, {k: 0 for k in RULES}, {k: 0 for k in RULES}
    total = 0.0
    for name in o.sets.split(","):
        done, buf, m = 0.0, [], 0
        for x in stream(SETS[name], name, 9):
            x = x / (np.abs(x).max() + 1e-6) * 10 ** (rng.uniform(-9, 0) / 20)
            gap = rng.uniform(.1, .7) if rng.random() < .65 else rng.uniform(1.5, 9)             # a line, and sometimes nobody speaks for a while
            buf.append(np.concatenate([x, np.zeros(int(SR * gap), np.float32)]))
            m += len(buf[-1])
            if m < 40 * SR:
                continue
            y = tv["programme"](np.concatenate(buf), rng) * 1100 + rng.normal(0, 12, m)
            buf, m = [], 0
            y = np.clip(y, -32768, 32767).astype(np.int16)
            for i in range(len(y) // HOP):
                f = y[i * HOP:(i + 1) * HOP]
                p = ear.process(f)
                Twice.now += 1
                lv = (lv + [db(f)])[-393:]
                if ear.quiet <= 12:
                    t = vad.feed(f) > .5
                else:
                    if was:
                        vad = Vad()
                    t = False
                was = t
                sp = (sp + [t])[-393:]
                out = None
                for k, (which, rule) in RULES.items():
                    cool[k] = max(0, cool[k] - 1)
                    if cool[k] or max(p[which]) < .6:
                        continue
                    if out is None:
                        out = max(lv[-18:]) - np.percentile(lv[:-18], 95) if len(lv) > 58 else 99
                    if rule(p[which], last[which], out, np.mean(sp[-50:-18]) if len(sp) > 50 else 0, np.mean(sp[:-18]) if len(sp) > 58 else 0):
                        cool[k] = 18
                        n[k] += 1
                        print("CALL", k, name, [round(float(v), 2) for v in p[which]], round(float(out), 1), round(float(np.mean(sp[-50:-18])), 2), round(float(np.mean(sp[:-18])), 2), flush=True)
                last = p
            done += len(y) / SR / 3600
            total += len(y) / SR / 3600
            if done >= o.hours:
                break
        print("SO FAR", name, round(total, 2), "hours", n, flush=True)


if __name__ == "__main__":
    main()
