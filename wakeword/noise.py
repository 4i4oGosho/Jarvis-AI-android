"""Collect background sound for augmentation: point noises (openslr 28, Apache-2.0) and music (MUSAN)."""
import io, os, sys, tarfile, tempfile, urllib.request, zipfile
import numpy as np, soundfile as sf

out = sys.argv[1]
buf, sec = [], {"noise": 0.0, "music": 0.0}


def add(k, x, sr):
    if x.ndim > 1:
        x = x.mean(1)
    if sr != 16000 or np.abs(x).max() < 1e-3:
        return
    x = x[:sr * 40]
    buf.append((x / np.abs(x).max() * 0.6 * 32767).astype(np.int16))
    sec[k] += len(x) / sr


f = os.path.join(tempfile.gettempdir(), "rirs.zip")
urllib.request.urlretrieve("https://www.openslr.org/resources/28/rirs_noises.zip", f)
with zipfile.ZipFile(f) as z:
    for n in sorted(z.namelist()):
        if "pointsource_noises" in n and n.endswith(".wav") and sec["noise"] < 60 * 60:
            add("noise", *sf.read(io.BytesIO(z.read(n)), dtype="float32"))
r = urllib.request.urlopen("https://www.openslr.org/resources/17/musan.tar.gz")
with tarfile.open(fileobj=r, mode="r|gz") as t:
    for m in t:
        if "/music/" in m.name and m.name.endswith(".wav"):
            add("music", *sf.read(io.BytesIO(t.extractfile(m).read()), dtype="float32"))
        if sec["music"] > 25 * 60:
            break
a = np.concatenate(buf)
np.random.default_rng(0)
np.savez(out, audio=a)
print(sec, "minutes", len(a) / 16000 / 60)
