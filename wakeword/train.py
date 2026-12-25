"""Train the small classifier (one network per --seed), or try the finished ones together and export them (--merge)."""
import argparse, glob, json, os, time
import numpy as np, torch, torch.nn as nn
from common import HOLD_MODELS

W = 16
WIDE = 88


class Net(nn.Module):
    def __init__(self, d=WIDE):
        super().__init__()
        self.inp = nn.Sequential(nn.Conv1d(96, d, 1), nn.BatchNorm1d(d), nn.ReLU())
        self.c1 = nn.Sequential(nn.Conv1d(d, d, 3, padding=1), nn.BatchNorm1d(d), nn.ReLU(), nn.Dropout(0.15))
        self.c2 = nn.Sequential(nn.Conv1d(d, d, 3, padding=1), nn.BatchNorm1d(d), nn.ReLU(), nn.Dropout(0.15))
        self.fc = nn.Sequential(nn.Flatten(), nn.Linear(d * W, 64), nn.ReLU(), nn.Dropout(0.3), nn.Linear(64, 1))

    def forward(self, x):                      # x: [B, 16, 96]
        x = self.inp(x.transpose(1, 2))
        x = x + self.c1(x)
        x = x + self.c2(x)
        return self.fc(x)[:, 0]


class Export(nn.Module):
    def __init__(self, nets, mu, sd):
        super().__init__()
        self.nets = nn.ModuleList(nets)
        self.register_buffer("mu", mu)
        self.register_buffer("sd", sd)

    def forward(self, x):
        x = (x - self.mu) / self.sd
        return torch.sigmoid(sum(n(x) for n in self.nets) / len(self.nets))


CONDITIONS = {"no television": (90, 100), "television 15-28 dB lower": (15, 28), "8-15 dB": (8, 15), "3-8 dB": (3, 8), "1-3 dB": (1, 3)}


class Streams:
    def __init__(self, files):
        e, ok, base = [], [], 0
        self.hours = {}
        for f in files:
            d = np.load(f)
            x, seg = d["emb"], d["seg"]
            e.append(x)
            starts = np.concatenate([[0], seg[:-1]])
            for a, b in zip(starts, seg):
                if b - a > W:
                    ok.append(np.arange(base + a + W - 1, base + b))
            base += len(x)
            self.hours[os.path.basename(f)[:-4]] = len(x) * 0.08 / 3600
        self.e = torch.from_numpy(np.concatenate(e))
        self.ok = torch.from_numpy(np.concatenate(ok))
        self.off = torch.arange(-W + 1, 1)

    def get(self, ends):
        return self.e[ends[:, None] + self.off].float()


class Data:
    def __init__(self, o):
        Xp, Xn, Vp, Vn, vinfo = [], [], [], [], []
        for f in sorted(glob.glob(f"{o.pos}/*.npz")):
            d = np.load(f)
            x, y, clip, place = d["x"], d["y"], d["clip"], d["place"]
            model, sid = d["model"][clip], d["sid"][clip]
            hold = np.isin(model, HOLD_MODELS) | (np.char.find(model.astype(str), "libritts") >= 0) & (sid >= 820)
            if not o.merge:
                Xp.append(x[(y == 1) & ~hold])
                Xn.append(x[(y == 0) & ~hold])
            Vp.append(x[(y == 1) & hold])
            Vn.append(x[(y == 0) & hold])
            k = (y == 1) & hold
            vinfo += [(m, os.path.basename(f), int(p), float(z)) for m, p, z in zip(model[k], place[k], d["snr"][k])]
        cat = lambda v: torch.from_numpy(np.concatenate(v)) if v else torch.zeros(0, W, 96)
        self.Xp, self.Xn, self.Vp, self.Vn = map(cat, (Xp, Xn, Vp, Vn))
        files = sorted(glob.glob(f"{o.neg}/*.npz"))
        te = [f for f in files if "_test" in f and "fleurs" in f or "_dev" in f and "fleurs" in f]
        self.T = None if o.merge else Streams([f for f in files if f not in te])
        self.V = {}
        for tag, own in (("plain", lambda f: "mix_" not in f and "rev_" not in f), ("in a room", lambda f: "rev_" in f), ("over a television", lambda f: "mix_" in f)):
            if any(own(f) for f in te):
                self.V[tag] = Streams([f for f in te if own(f)])
        self.places = {}
        for i, v in enumerate(vinfo):
            self.places.setdefault(v, []).append(i)
        print("pos", len(self.Xp), "hard neg", len(self.Xn), "val pos", len(self.Vp), "train h", round(sum(self.T.hours.values()), 1) if self.T else 0,
              "test h", {k: round(sum(v.hours.values()), 1) for k, v in self.V.items()}, flush=True)


@torch.no_grad()
def score(net, mu, sd, get, n, bs=8192):
    net.eval()
    return torch.cat([net((get(i, min(n, i + bs)) - mu) / sd) for i in range(0, n, bs)])


def evaluate(d, fs, mu, sd, tag):
    many = lambda get, n: torch.stack([score(f, mu, sd, get, n) for f in fs]).mean(0).sigmoid().numpy()
    sp = many(lambda i, j: d.Vp[i:j].float(), len(d.Vp))
    sh = many(lambda i, j: d.Vn[i:j].float(), len(d.Vn))
    sn = {k: many(lambda i, j: v.get(v.ok[i:j]), len(v.ok)) for k, v in d.V.items()}
    best = np.array([sp[v].max() for v in d.places.values()])
    mods, snr = np.array([k[0] for k in d.places]), np.array([k[3] for k in d.places])
    rep = {}
    for th in (0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9, 0.95, 0.98):
        fp = {}
        for k, v in sn.items():
            hit, ev, last = np.where((v[1:] > th) & (v[:-1] > th * .7))[0], 0, -10 ** 9        # two in a row, as in the app
            for h in hit:
                ev += h - last > 25
                last = h
            fp[k] = round(int(ev) / sum(d.V[k].hours.values()), 3)
        rep[th] = dict(recall={k: round(float((best[(snr >= a) & (snr < b)] > th).mean()), 3) for k, (a, b) in CONDITIONS.items() if ((snr >= a) & (snr < b)).any()},
                       fp_per_h=fp, confusable=round(float((sh > th).mean()), 4),
                       by={m.replace("vits-", "").replace("-int8", ""): [round(float((best[(mods == m) & (snr >= a) & (snr < b)] > th).mean()), 3) for a, b in ((90, 100), (8, 28))] for m in sorted(set(mods))})
    print(tag)
    for th, r in rep.items():
        print(" ", th, "heard", r["recall"], "false per hour", r["fp_per_h"], "confusable", r["confusable"], r["by"] if th in (0.5, 0.7) else "", flush=True)
    return rep


def train(o, d):
    torch.manual_seed(3)
    T, Xp, Xn = d.T, d.Xp, d.Xn
    samp = T.get(T.ok[torch.randint(len(T.ok), (60000,))]).reshape(-1, 96)
    mu, sd = samp.mean(0), samp.std(0) + 1e-3
    torch.manual_seed(10 + o.seed)
    net = Net()
    opt = torch.optim.AdamW(net.parameters(), 2e-3, weight_decay=1e-2)
    B = 1024
    steps = min(1300, len(Xp) // (B // 4))
    sch = torch.optim.lr_scheduler.OneCycleLR(opt, 4e-3, total_steps=steps * o.epochs)
    hard = torch.zeros(0, dtype=torch.long)
    for ep in range(o.epochs):
        net.train()
        t0, tot = time.time(), 0.0
        for _ in range(steps):
            ip = torch.randint(len(Xp), (B // 4,))
            ih = torch.randint(len(Xn), (B // 8,))
            nh = B // 4 if len(hard) else 0
            parts = [Xp[ip].float(), Xn[ih].float(), T.get(T.ok[torch.randint(len(T.ok), (B * 5 // 8 - nh,))])]
            if nh:
                parts.append(T.get(hard[torch.randint(len(hard), (nh,))]))
            x = (torch.cat(parts) - mu) / sd
            x = x + torch.randn_like(x) * 0.05
            y = torch.zeros(len(x))
            y[:len(ip)] = 1
            w = torch.ones(len(x))
            w[len(ip):] = 1.0 + 3.0 * ep / o.epochs          # grows stricter against false alarms
            l = nn.functional.binary_cross_entropy_with_logits(net(x), y * 0.98 + 0.005, weight=w)
            opt.zero_grad()
            l.backward()
            nn.utils.clip_grad_norm_(net.parameters(), 2.0)
            opt.step()
            sch.step()
            tot += float(l)
        if ep % 3 == 2 and ep < o.epochs - 1:                   # look for what still fools it
            some = T.ok[torch.randperm(len(T.ok))[:int(len(T.ok) * o.look)]]
            s = score(net, mu, sd, lambda i, j: T.get(some[i:j]), len(some))
            hard = some[torch.topk(s, min(50000, len(s) // 20)).indices]
        print("net", o.seed, "epoch", ep, "loss", round(tot / steps, 4), "s", round(time.time() - t0), flush=True)
    torch.save(dict(net=net.state_dict(), mu=mu, sd=sd), f"{o.out}/net_{o.seed}.pt")
    evaluate(d, [net], mu, sd, f"net {o.seed}")


def merge(o, d):
    nets = []
    for f in sorted(glob.glob(f"{o.merge}/net_*.pt")):
        s = torch.load(f)
        n = Net()
        n.load_state_dict(s["net"])
        nets.append(n.eval())
        mu, sd = s["mu"], s["sd"]                               # the same for all, they start from one seed
    rep = evaluate(d, nets, mu, sd, f"{len(nets)} together")
    torch.onnx.export(Export(nets, mu, sd).eval(), torch.zeros(1, W, 96), f"{o.out}/jarvis_ww.onnx", input_names=["x"], output_names=["p"], opset_version=13, dynamo=False)
    json.dump({str(k): v for k, v in rep.items()}, open(f"{o.out}/report.json", "w"), indent=1)


def main():
    a = argparse.ArgumentParser()
    a.add_argument("--pos", required=True)
    a.add_argument("--neg", required=True)
    a.add_argument("--out", required=True)
    a.add_argument("--epochs", type=int, default=14)
    a.add_argument("--seed", type=int, default=0)
    a.add_argument("--merge", default="")
    a.add_argument("--look", type=float, default=.4, help="how much of the other speech is searched for mistakes each time")
    o = a.parse_args()
    os.makedirs(o.out, exist_ok=True)
    d = Data(o)
    merge(o, d) if o.merge else train(o, d)


if __name__ == "__main__":
    main()
