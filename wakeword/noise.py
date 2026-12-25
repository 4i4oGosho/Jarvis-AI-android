"""Collect ~70 minutes of real background noise and music (MUSAN) for augmentation."""
import io, sys, tarfile, urllib.request, numpy as np, soundfile as sf
out = sys.argv[1]
want = {"noise": 45 * 60, "music": 25 * 60}
got = {k: 0 for k in want}
buf = []
r = urllib.request.urlopen("https://www.openslr.org/resources/17/musan.tar.gz")
with tarfile.open(fileobj=r, mode="r|gz") as t:
    for m in t:
        k = next((k for k in want if f"/{k}/" in m.name), None)
        if k is None or not m.name.endswith(".wav") or got[k] >= want[k]:
            if all(got[k] >= want[k] for k in want):
                break
            continue
        x, sr = sf.read(io.BytesIO(t.extractfile(m).read()), dtype="float32")
        x = x[:sr * 40]
        if np.abs(x).max() < 1e-3:
            continue
        buf.append((x / np.abs(x).max() * 0.6 * 32767).astype(np.int16))
        got[k] += len(x) / sr
a = np.concatenate(buf)
np.savez(out, audio=a)
print(got, "minutes", len(a) / 16000 / 60)
