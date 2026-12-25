"""How often would the name be 'heard' in hours of speech, music and noise that never contain it, for several trigger rules."""
import glob, os, numpy as np, onnxruntime as ort
so = ort.SessionOptions(); so.intra_op_num_threads = 4
S = ort.InferenceSession("jarvis_ww.onnx", so)
print([(i.name, i.shape) for i in S.get_inputs()])
W = 16
files = sorted(glob.glob("neg/*.npz"))
te = [f for f in files if "_test" in f or "_dev" in f and "fleurs" in f]
print(len(files), "files,", [os.path.basename(f) for f in te])


def scores(f):
    d = np.load(f); x, seg = d["emb"].astype(np.float32), d["seg"]
    p = np.zeros(len(x), np.float32); a = 0
    for b in seg:
        for i in range(a + W - 1, b):
            pass
        idx = np.arange(a + W - 1, b)
        for k in range(0, len(idx), 1):
            pass
        a = b
    return x, seg


def run_file(f):
    d = np.load(f); x, seg = d["emb"], d["seg"]
    p = np.zeros(len(x), np.float32); a = 0
    batch_ok = S.get_inputs()[0].shape[0] in (None, "batch") or isinstance(S.get_inputs()[0].shape[0], str)
    for b in seg:
        for i in range(a + W - 1, b):
            p[i] = -1
        a = b
    todo = np.where(p < 0)[0]
    return x, todo, p


# the model was exported for one window at a time: rebuild the same arithmetic for big batches
import onnx
m = onnx.load("jarvis_ww.onnx")
m.graph.input[0].type.tensor_type.shape.dim[0].dim_param = "n"
for o in m.graph.output:
    for d in o.type.tensor_type.shape.dim: d.dim_param = "n"
del m.graph.value_info[:]
onnx.save(m, "batch.onnx")
B = ort.InferenceSession("batch.onnx", so)
rng = np.random.default_rng(0); z = rng.normal(0, 1, (5, W, 96)).astype(np.float32)
one = np.array([S.run(None, {"x": z[i:i + 1]})[0].ravel()[0] for i in range(5)])
try:
    many = B.run(None, {"x": z})[0].ravel(); print("batch check", np.abs(one - many).max())
    ok = many.shape == one.shape and np.abs(one - many).max() < 1e-4
except Exception as e:  # noqa: BLE001
    print("no batch:", str(e)[:200]); ok = False
off = np.arange(-W + 1, 1)
P, H = {}, 0
for f in te:
    x, todo, p = run_file(f)
    p[todo] = 0
    for k in range(0, len(todo), 4096):
        t = todo[k:k + 4096]; w = x[t[:, None] + off].astype(np.float32)
        p[t] = B.run(None, {"x": w})[0].ravel() if ok else [S.run(None, {"x": w[j:j + 1]})[0].ravel()[0] for j in range(len(w))]
    P[os.path.basename(f)[:-4]] = p; h = len(p) * .08 / 3600; H += h
    print(os.path.basename(f), round(h, 2), "h, frames over .5:", int((p > .5).sum()), flush=True)
np.savez_compressed("scores.npz", **P)


def count(p, rule):
    n = 0; cool = 0
    for i in np.where(p > .2)[0]:
        if i < cool or i < 3: continue
        if rule(p, i): n += 1; cool = i + 18
    return n


R = {
    "now": lambda t: lambda p, i: p[i] >= t or (p[i] >= t * .82 and p[i - 1] >= t * .82 and p[i - 2] >= t * .4),
    "two": lambda t: lambda p, i: p[i] >= t and p[i - 1] >= t * .7,
    "two strict": lambda t: lambda p, i: p[i] >= t and p[i - 1] >= t,
    "three": lambda t: lambda p, i: p[i] >= t and p[i - 1] >= t * .8 and p[i - 2] >= t * .5,
    "mean3": lambda t: lambda p, i: (p[i] + p[i - 1] + p[i - 2]) / 3 >= t,
}
print("hours", round(H, 2))
for n, mk in R.items():
    print(n, {t: round(sum(count(p, mk(t)) for p in P.values()) / H, 3) for t in (.4, .5, .6, .7, .75, .8, .85, .9, .95)}, flush=True)
bg = {k: v for k, v in P.items() if "bg" in k or "mk" in k or "ru" in k}
hb = sum(len(v) for v in bg.values()) * .08 / 3600
for n, mk in R.items():
    print("bg/ru", round(hb, 1), "h", n, {t: round(sum(count(p, mk(t)) for p in bg.values()) / hb, 3) for t in (.5, .6, .7, .75, .8, .85, .9)}, flush=True)
