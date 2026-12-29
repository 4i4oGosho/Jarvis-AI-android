"""How the numbers behind "were those his hands?" were made and checked.

  claps.py learn <ESC-50> <hands.bin>        sums over the claps of thirteen people and over everything else that is loud and short, for assets/wake
  claps.py exam  <ESC-50>                    men who are not in there: how often each is heard, before a lesson and after it, and how often he comes for nothing

The recordings are not part of this repository: https://github.com/karolpiczak/ESC-50 (CC BY-NC). In the app the same is done by audio/Claps.kt
(finding the knocks and their pattern) and audio/Hands.kt (the forty-three figures, the judgement, the lesson); whatever is changed in one place
has to be changed in the other. Needs numpy, scipy and pyroomacoustics.

Every clap goes through a room, or through none at all: whoever claps close to the phone is heard without an echo, but with a push of air under it.
Then it goes through a microphone, and every third of these lets nothing through above some height. The ear before this one had only been to
rooms with an echo, and did not take a single pair of its owner's for claps."""
import csv, os, sys
from collections import Counter, defaultdict
from multiprocessing import Pool
import numpy as np, pyroomacoustics as pra, soundfile as sf
from scipy.signal import butter, fftconvolve, resample_poly, sosfilt

FS, BLOCK, NEAR = 16000, 64, 512
HIGH = butter(4, 450, "hp", fs=FS, output="sos")
EDGES = [400, 630, 1000, 1500, 2000, 2600, 3400, 4500, 6000, 8000]
TONES = np.arange(NEAR) * 15.625
PARTS = [np.where((TONES >= a) & (TONES < b))[0] for a, b in zip(EDGES, EDGES[1:])]
SOFT = np.where(np.arange(NEAR) < NEAR / 2, 1, .5 - .5 * np.cos(2 * np.pi * np.arange(NEAR) / (NEAR - 1)))
RIDGE = .02


# ---------------------------------------------------------------------- the ear, as in the app
def db(p): return 10 * np.log10(p + 1e-10)
def power(x): n = len(x) // BLOCK; return (x[:n * BLOCK].reshape(n, BLOCK) ** 2).mean(1)


class Ear:
    """What the app remembers of a sound: x in sixteen bits, or what is above 450 Hz already when it comes out of a computed room."""
    def __init__(s, x, high=None):
        s.x = np.asarray(x, float) / 32768 if high is None else high
        s.h = sosfilt(HIGH, s.x) if high is None else high
        s.whole, s.power, s.steps = power(s.x), power(s.h), power(np.diff(s.h, prepend=0))
        s.e = db(s.power)

    def knocks(s, floor=-48):
        e = s.e; n = len(e); c = np.zeros(n, bool); c[16:n - 28] = (e[16:n - 28] > floor) & (e[16:n - 28] - e[14:n - 30] > 8)
        out, free = [], 16
        for k in np.where(c)[0]:
            if k >= free and e[k] > e[k - 14:k - 2].max() + 11: out.append(int(k)); free = k + 16
        return out

    def knock(s, k):
        """how loud, by how much it has faded within a tenth of a second, and its figures"""
        peak = s.e[k:k + 6].max(); q = np.convolve(s.power[k + 10:k + 28], np.ones(4) / 4, "valid")[:15]
        return peak, min(0, float(db(q.min()) - peak)), s.figures(k)

    def parts(s, o):
        y = np.zeros(NEAR); a = max(0, o); q = s.h[a:o + NEAR]; y[a - o:a - o + len(q)] = q
        t = np.abs(np.fft.rfft(y * SOFT, 1024)[:NEAR]) ** 2; return np.array([10 * np.log10(1e-9 + t[i].sum()) for i in PARTS])

    def figures(s, k):
        f = (k - 1) * BLOCK; a, b, c = s.parts(f), s.parts(f + 640), s.parts(f + 1280); p = s.power[k - 1:k + 8]
        hiss = [db(s.steps[i:i + 3].sum()) - db(s.power[i:i + 3].sum()) for i in (k - 1, k + 2, k + 5)]
        return np.r_[np.maximum(a - 10 * np.log10((10 ** (a / 10)).sum()), -20), np.clip(b - a, -18, 3), np.clip(c - a, -18, 3), np.clip(db(p[:3].sum() / p.sum()), -15, 0),
                     np.clip(db(s.whole[k:k + 8].sum() / s.power[k:k + 8].sum()), 0, 14), np.maximum(s.e[k - 1:k + 10] - s.e[k:k + 6].max(), -24), np.clip(hiss, -20, 6)]


def computed_rooms(n=29 * BLOCK):
    x, out = 9, []
    for hang, over in ((.35, 3), (.5, -2), (.7, -6)):
        h = np.zeros(n)
        for i in range(n): x = (x * 1664525 + 1013904223) % 2 ** 32; h[i] = ((x >> 8) / 2 ** 24 * 2 - 1) * np.exp(-6.9 * i / FS / hang) * min(1, i / FS / .004)
        h *= np.sqrt(10 ** (-over / 10) / (h ** 2).sum()); h[0] = 1; out.append(h)
    return out


ROOMS = computed_rooms()


def far(ear, k):
    """the same clap from across the room, as the app works it out from a lesson next to the phone"""
    z = np.zeros(560); q = ear.h[(k - 1) * BLOCK:][:560]; z[:len(q)] = q; z[:32] *= np.arange(32) / 32; z[320:] *= .5 + .5 * np.cos(np.pi * np.arange(240) / 240); out = []
    for h in ROOMS: y = np.zeros(46 * BLOCK); y[17 * BLOCK:] = fftconvolve(z, h)[:29 * BLOCK]; out.append(Ear(None, y).figures(18))
    return out


def pairs(ear):
    """every two knocks that keep the time of two claps, with quiet around them"""
    e = ear.e; on = []; out = []; i = 0; loud = lambda k: e[k:k + 6].max()
    for k in ear.knocks():
        if not on or k - on[-1] >= 179 or loud(k) >= loud(on[-1]) - 14: on.append(k)                                                      # his sleeves, his arms coming down
    while i < len(on):
        j = i
        while j + 1 < len(on) and on[j + 1] - on[j] < 179: j += 1
        if j > i:
            a, b = on[j - 1], on[j]; before = on[j - 2] if j >= 2 else None; pa, pb = loud(a), loud(b)
            at = lambda v, q, p: v[int((len(v) - 1) * q)] - p if len(v) else -99
            if 33 <= b - a <= 175 and (before is None or a - before >= 250 or loud(before) < pa - 14) and abs(pa - pb) <= 16 and at(np.sort(e[max(0, a - 150):a - 2]), .9, pa) <= -16 \
                    and at(np.sort(e[a + 30:b - 2]), .5, pa) <= -8 and at(np.sort(e[b + 45:b + 150]), .8, pb) <= -11: out.append((a, b))
        i = j + 1
    return out


# ---------------------------------------------------------------------- the sounds
def load(root, f):
    x, sr = sf.read(os.path.join(root, "audio", f)); return resample_poly((x if x.ndim == 1 else x.mean(1)) * 32768, 160, 441)


def single_claps(root, rows):
    by = defaultdict(list)
    for r in rows:
        if r["category"] != "clapping": continue
        x = load(root, r["filename"]); s = Ear(x); on = s.knocks(-45)
        for i, k in enumerate(on):
            free = (on[i + 1] if i + 1 < len(on) else 10 ** 9) - k; peak = s.e[k:k + 6].max()
            if free < 30 or s.e[max(0, k - 20):k - 2].max() > peak - 16 or s.e[k + 10:k + 25].min() > peak - 12: continue
            z = x[k * 64 - 96:k * 64 + min(free - 4, 110) * 64].copy(); f = np.ones(len(z)); f[:48] = np.linspace(0, 1, 48); f[-400:] = np.linspace(1, 0, 400); by[r["src_file"]].append(z * f)
    return by


def room(rng, dists=(.5, 1, 1.5, 2, 3, 4, 5, 6)):
    while True:
        dim = rng.uniform(2.6, 7.5), rng.uniform(3, 9), rng.uniform(2.4, 3.2)
        try: absorb, order = pra.inverse_sabine(rng.uniform(.2, .9), dim)
        except Exception: absorb, order = .45, 17
        r = pra.ShoeBox(dim, fs=FS, materials=pra.Material(min(absorb, .95)), max_order=min(order, 30)); d = rng.choice(dists)
        for _ in range(300):
            m = np.array([rng.uniform(.4, dim[0] - .4), rng.uniform(.4, dim[1] - .4), rng.uniform(.4, 1.2)]); a = rng.uniform(0, 2 * np.pi); s = m + [np.cos(a) * d, np.sin(a) * d, rng.uniform(.1, .8)]
            if all(.2 < q < w - .2 for q, w in zip(s, dim)): r.add_source(s); r.add_microphone(m); r.compute_rir(); h = r.rir[0][0]; return h / np.abs(h).max()


class Microphone:
    def __init__(s, rng):
        s.tilt = rng.uniform(-2.5, 2.5); s.bumps = [(rng.uniform(-8, 8), rng.uniform(np.log2(700), np.log2(7000)), rng.uniform(.3, .8)) for _ in range(2)]; s.low = rng.uniform(40, 200)
        s.end = np.exp(rng.uniform(np.log(3300), np.log(7600))) if rng.random() < .35 else None; s.deep = rng.uniform(25, 60)

    def __call__(s, x):
        f = np.maximum(np.fft.rfftfreq(len(x), 1 / FS), 20); o = np.log2(f); g = s.tilt * (o - np.log2(1500)) + sum(a * np.exp(-.5 * ((o - c) / w) ** 2) for a, c, w in s.bumps)
        g = np.clip(g, -16, 16) - 10 * np.log10(1 + (s.low / f) ** 4) - (s.deep * np.clip((f - s.end) / (s.end * .15), 0, 1) if s.end else 0)
        return np.fft.irfft(np.fft.rfft(x) * 10 ** (g / 20), len(x))


def loudest(x, n=2400): return np.sqrt(max((x[i:i + BLOCK] ** 2).mean() for i in range(0, min(len(x), n) - BLOCK, 32)) + 1e-12)


def thump(rng, n):
    """the push of air, or the weight of the arms"""
    t = np.arange(n) / FS - .006 - rng.uniform(-.006, .03); f = np.exp(rng.uniform(np.log(30), np.log(320))); course = np.where(t > 0, np.minimum(1, t / rng.uniform(.0008, .006)) * np.exp(-t / rng.uniform(.004, .045)), 0)
    y = (np.sin(2 * np.pi * f * (1 - 3 * np.clip(t, 0, .1)) * t) if rng.random() < .5 else sosfilt(butter(2, min(400, f * 2), "lp", fs=FS, output="sos"), rng.normal(0, 1, n))) * course
    return y / loudest(y)


def another(rng, z):
    """no two claps of the same hands are alike"""
    o = np.log2(np.maximum(np.fft.rfftfreq(len(z), 1 / FS), 60)); g = rng.normal(0, 1) * (o - 10.5) + rng.normal(0, 2.5) * np.exp(-.5 * ((o - rng.uniform(9.5, 12.5)) / .5) ** 2)
    y = np.fft.irfft(np.fft.rfft(z) * 10 ** (np.clip(g, -10, 10) / 20), len(z)); return y / loudest(y)


class Place:
    """how he sits, where the phone lies, and whose it is"""
    def __init__(s, rng, rooms, mic=None, near=None):
        s.mic = mic or Microphone(rng); s.near = rng.random() < .5 if near is None else near; s.room = None if s.near else rooms[rng.integers(len(rooms))]
        s.dry = np.exp(rng.uniform(np.log(.04), np.log(.4))) if s.near else rng.uniform(.05, .14)                                     # far away the room it was recorded in must not add to this one
        s.thump = rng.uniform(-12, 12) if s.near and rng.random() < .75 else rng.uniform(-15, 0) if rng.random() < .2 else None
        s.loud = rng.uniform(-34, -7) if s.near else rng.uniform(-36, -12); s.hiss = min(rng.uniform(-76, -52), s.loud - 24); s.limited = rng.random() < .3

    def two(s, rng, claps, n=int(3.6 * FS)):
        y = np.zeros(n); at = 1.3; gap = rng.uniform(.18, .45) if rng.random() < .7 else rng.uniform(.15, .66)
        for i in range(2):
            z = another(rng, claps[rng.integers(len(claps))]); t = np.arange(len(z)) / FS - .006; z = z * np.where(t > .004, np.exp(-6.9 * (t - .004) / s.dry), 1)
            if s.thump is not None: z = z + thump(rng, len(z)) * 10 ** ((s.thump + rng.normal(0, 5)) / 20)
            if not s.near: z = fftconvolve(z, s.room)
            p = int((at + i * gap) * FS); y[p:p + len(z)] += (z * 10 ** (rng.normal(0, 2.2) / 20))[:n - p]
        y = s.mic(y); a = int(at * FS) - 200; y *= 10 ** (s.loud / 20) / loudest(y[a:], int(gap * FS) + 2500)
        if s.limited: c = 10 ** ((s.loud - 4) / 20) * 1.414; y = np.where(np.abs(y) > c, np.sign(y) * (c + (1 - np.exp(-(np.abs(y) - c) / c / 1.5)) * c * 1.5), y)
        w = sosfilt(butter(1, rng.uniform(100, 3000), "lp", fs=FS, output="sos"), rng.normal(0, 1, n)) * rng.uniform(1.2, 2.3) + rng.normal(0, .3, n)
        y = y + s.mic(w * 10 ** (s.hiss / 20) / np.sqrt((w ** 2).mean())) + rng.normal(0, 10 ** (-84 / 20), n)
        return np.clip(np.round(y * 32767), -32768, 32767), [at * FS / BLOCK, (at + gap) * FS / BLOCK]

    def heard(s, rng, claps):
        """both of them as the ear finds them, or nothing"""
        x, times = s.two(rng, claps); ear = Ear(x); on = ear.knocks(); k = [next((k for k in on if abs(k - t) < 14), None) for t in times]
        return None if None in k else (ear, k, [ear.knock(q) for q in k])


def others(job):
    """everything that is not a clap: as it is, in a room, and through other microphones"""
    root, name, seed, mics, ways = job; rng = np.random.default_rng(seed); x = load(root, name); quiet = np.zeros(FS); out = []
    if power(x).max() < 32768 ** 2 * 10 ** -4.5: return name, 0, []
    rooms = [None, room(rng)]
    for w in range(ways if mics is None else len(mics) * 2):
        h = rooms[w % 2]; y = x if h is None else fftconvolve(x, h)[:len(x)]
        if mics is not None: y = mics[w // 2](y)
        elif w >= 2: y = Microphone(rng)(y)
        if w or mics is not None: y = y / (np.abs(y).max() + 1) * 32767 * 10 ** (rng.uniform(-22, 0) / 20)
        y = np.r_[quiet, y, quiet]; ear = Ear(np.clip(np.round(y + rng.normal(0, rng.uniform(2, 18), len(y))), -32768, 32767)); two = pairs(ear); k = ear.knocks()
        if mics is None: out += [ear.knock(q)[2] for q in (k if len(k) < 60 else rng.choice(k, 60, replace=False))]
        else: out.append((w // 2, [((b - a) * 4, *(ear.knock(q) for q in (a, b))) for a, b in two]))
    return name, len(x) / FS / 3600, out


# ---------------------------------------------------------------------- the judgement
def raw(v): v = np.atleast_2d(v); return np.c_[v, v * v / 20]


class Sums:
    def __init__(s, claps, other):
        """claps: the figures of every man, all of them weighing the same; other: everything else"""
        a = raw(np.concatenate([*claps.values(), other])); s.mid, s.wide = a.mean(0), a.std(0) + 1e-6; s.a = np.zeros((87, 87)); s.b = np.zeros(87)
        for v in claps.values(): s.add(s.z(v), 1 / len(v) / len(claps), 1)
        s.add(s.z(other), 1 / len(other), -1)
    def z(s, v): r = raw(v); return np.c_[(r - s.mid) / s.wide, np.ones(len(r))]
    def add(s, z, w, y): s.a += w * z.T @ z; s.b += w * y * z.sum(0)
    def judge(s, *his):
        a, b = s.a.copy(), s.b.copy()
        for v in his: z = s.z(np.array(v)); a += z.T @ z / len(z); b += z.sum(0) / len(z)
        return np.linalg.solve(a + RIDGE * np.eye(87), b)


def both(a, b, gap, tempo=None): return a + b + np.minimum(0, np.minimum(a, b)) - (0 if tempo is None else .8 * np.maximum(0, np.abs(np.log2(gap / tempo)) - .5))


def his_claps(job):
    who, claps, seed, n = job; rng = np.random.default_rng(seed); rooms = [room(rng) for _ in range(12)]; out = []
    for _ in range(n):
        h = Place(rng, rooms).heard(rng, claps)
        if h: out += [k[2] for k in h[2]]
    return who, out


def session(job):
    """one man, one phone: a lesson next to it, then another day close by, then from across the room"""
    who, claps, seed, mics = job; rng = np.random.default_rng(seed); c = seed % len(mics); rooms = [room(rng) for _ in range(6)]; sits = Place(rng, rooms, mics[c], True)
    def take(p, lesson=False):
        h = p.heard(rng, claps)
        if h is None or abs(h[2][0][0] - h[2][1][0]) > 16 or max(k[1] for k in h[2]) >= -4: return None
        return (h[1][1] - h[1][0]) * 4, [k[2] for k in h[2]], [v for k in h[1] for v in far(h[0], k)] if lesson else None
    return who, c, [take(sits, True) for _ in range(10)], [take(Place(rng, rooms, mics[c], True)) for _ in range(14)], [take(Place(rng, rooms, mics[c], False)) for _ in range(14)]


def main():
    what, root = sys.argv[1:3]; rows = list(csv.DictReader(open(os.path.join(root, "meta", "esc50.csv")))); by = single_claps(root, rows); print(sum(map(len, by.values())), "claps of", len(by), "people")
    names = [r["filename"] for r in rows if r["category"] != "clapping"]; kind = {r["filename"]: r["category"] for r in rows}
    with Pool() as pool:
        his = dict(pool.imap(his_claps, [(g, c, 100 + i, 360) for i, (g, c) in enumerate(sorted(by.items()))]))
        rest = {n: v for n, _, v in pool.imap(others, [(root, n, 10_000 + i, None, 6) for i, n in enumerate(names)], chunksize=16) if v}
        print(sum(map(len, his.values())), "claps,", sum(map(len, rest.values())), "other knocks")
        rng = np.random.default_rng(900); mics = [Microphone(rng) for _ in range(12)]
        for i, e in {2: 3600, 4: 4400, 7: 5200, 9: 4000, 11: 6800}.items(): mics[i].end = e
        for i in (0, 1, 3, 5, 6, 8, 10): mics[i].end = None
        days = pool.map(session, [(g, c, 1200 * i + j, mics) for i, (g, c) in enumerate(sorted(by.items())) if len(c) > 1 for j in range(24)], chunksize=2)
        if what == "learn":
            s = Sums({g: np.array(v) for g, v in his.items()}, np.array([v for l in rest.values() for v in l]))
            alike = [np.array([v for t in d[2] if t for v in t[1]]) for d in days]; usual = np.sqrt(np.concatenate([(v - v.mean(0)) ** 2 for v in alike if len(v) > 7]).mean(0)) + .5
            np.r_[s.mid, s.wide, usual, s.b, s.a[np.triu_indices(87)]].astype("<f4").tofile(sys.argv[3]); return print("written", sys.argv[3])
        heard = pool.map(others, [(root, n, 50_000 + i, mics, 0) for i, n in enumerate(names)], chunksize=16)
    half = lambda n: int(n.split("-")[1]) * 2654435761 % 2 ** 32 % 2                                                                # what he is examined on he has not learnt from
    hours = Counter(); wrong = defaultdict(list)
    for n, h, l in heard:
        hours[half(n)] += h * 2
        for c, p in l: wrong[(c, half(n))] += [(kind[n], g, a[2], b[2]) for g, a, b in p if max(a[1], b[1]) < -4]
    known = {(g, f): Sums({q: np.array(v) for q, v in his.items() if q != g}, np.array([v for n, l in rest.items() if half(n) != f for v in l])) for g in by for f in (0, 1)}
    grid = np.arange(-1, 2, .05); hit = {k: np.zeros(len(grid)) for k in ("before", "close by", "afar, before", "afar")}; count = Counter(); false = {k: np.zeros(len(grid)) for k in ("before", "after")}; total = 0
    for who, c, lesson, near, away in days:
        l = [t for t in lesson if t][:3]
        if len(l) < 3: continue
        for f in (0, 1):
            s = known[(who, f)]; plain = s.judge(); own = s.judge([v for t in l for v in t[1]], [v for t in l for v in t[2]]); tempo = np.median([t[0] for t in l]); total += hours[f]
            for name, w, t0, tests in (("before", plain, None, lesson[4:] + near), ("close by", own, tempo, lesson[4:] + near), ("afar, before", plain, None, away), ("afar", own, tempo, away)):
                count[name] += len(tests)
                for t in tests:
                    if t: a, b = s.z(np.array(t[1])) @ w; hit[name] += both(a, b, t[0], t0 and max(t[0] / 1.41, min(t0, t[0] * 1.41))) > grid            # he keeps his own time, the made-up ones do not
            for name, w, t0 in (("before", plain, None), ("after", own, tempo)):
                for _, g, a, b in wrong[(c, f)]: p, q = s.z(np.array([a, b])) @ w; false[name] += both(p, q, g, t0) > grid
    print("sure from | heard close by, from afar, and an hour of nothing but other noises: how often he comes")
    for i in range(0, len(grid), 3): print(f"  {grid[i]:5.2f} | before a lesson {hit['before'][i] / count['before']:4.0%} {hit['afar, before'][i] / count['afar, before']:4.0%} {false['before'][i] / total:5.2f}"
                                          f" | after it {hit['close by'][i] / count['close by']:4.0%} {hit['afar'][i] / count['afar']:4.0%} {false['after'][i] / total:5.2f}")


if __name__ == "__main__": main()
