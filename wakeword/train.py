"""Train and evaluate the small classifier; export it to ONNX."""
import argparse, glob, json, os, time
import numpy as np, torch, torch.nn as nn

W = 16
HOLD_MODELS = ("vits-piper-ru_RU-irina-medium-int8", "vits-coqui-bg-cv", "vits-piper-uk_UA-lada-x_low-int8",
               "vits-piper-cs_CZ-jirka-medium-int8", "vits-piper-pl_PL-gosia-medium-int8", "vits-piper-tr_TR-fettah-medium-int8",
               "vits-piper-en_GB-alan-medium-int8")


class Net(nn.Module):
    def __init__(self, d=64):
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


def main():
    a = argparse.ArgumentParser()
    a.add_argument("--pos", required=True)
    a.add_argument("--neg", required=True)
    a.add_argument("--out", required=True)
    a.add_argument("--epochs", type=int, default=14)
    a.add_argument("--nets", type=int, default=2)
    o = a.parse_args()
    os.makedirs(o.out, exist_ok=True)
    torch.manual_seed(3)
    Xp, Xn, Vp, Vn, vinfo = [], [], [], [], []
    for f in sorted(glob.glob(f"{o.pos}/*.npz")):
        d = np.load(f)
        x, y, clip, place = d["x"], d["y"], d["clip"], d["place"]
        model, sid = d["model"][clip], d["sid"][clip]
        hold = np.isin(model, HOLD_MODELS) | (np.char.find(model.astype(str), "libritts") >= 0) & (sid >= 820)
        Xp.append(x[(y == 1) & ~hold])
        Xn.append(x[(y == 0) & ~hold])
        Vp.append(x[(y == 1) & hold])
        Vn.append(x[(y == 0) & hold])
        k = (y == 1) & hold
        vinfo += [(m, os.path.basename(f), int(p)) for m, p in zip(model[k], place[k])]
    Xp, Xn, Vp, Vn = [torch.from_numpy(np.concatenate(v)) for v in (Xp, Xn, Vp, Vn)]
    files = sorted(glob.glob(f"{o.neg}/*.npz"))
    te = [f for f in files if "_test" in f or "_dev" in f and "fleurs" in f]
    tr = [f for f in files if f not in te]
    T, V = Streams(tr), Streams(te)
    print("pos", len(Xp), "hard neg", len(Xn), "val pos", len(Vp), "train h", sum(T.hours.values()), "test h", sum(V.hours.values()), flush=True)
    samp = T.get(T.ok[torch.randint(len(T.ok), (60000,))]).reshape(-1, 96)
    mu, sd = samp.mean(0), samp.std(0) + 1e-3
    places = {}
    for i, v in enumerate(vinfo):
        places.setdefault((v[0], v[1], v[2]), []).append(i)

    @torch.no_grad()
    def score(net, get, n, bs=8192):
        net.eval()
        return torch.cat([net((get(i, min(n, i + bs)) - mu) / sd) for i in range(0, n, bs)])

    def evaluate(fs, tag):
        sp = torch.stack([score(n, lambda i, j: Vp[i:j].float(), len(Vp)) for n in fs]).mean(0).sigmoid().numpy()
        sn = torch.stack([score(n, lambda i, j: V.get(V.ok[i:j]), len(V.ok)) for n in fs]).mean(0).sigmoid().numpy()
        sh = torch.stack([score(n, lambda i, j: Vn[i:j].float(), len(Vn)) for n in fs]).mean(0).sigmoid().numpy()
        H = sum(V.hours.values())
        rep = {}
        best = np.array([sp[v].max() for v in places.values()])
        mods = np.array([k[0] for k in places])
        for th in (0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9, 0.95, 0.98):
            hit = np.where(sn > th)[0]
            ev = 0
            last = -10 ** 9
            for h in hit:
                if h - last > 25:
                    ev += 1
                last = h
            rep[th] = dict(recall=round(float((best > th).mean()), 4), fp_per_h=round(ev / H, 3), confusable=round(float((sh > th).mean()), 4),
                           by={m.replace("vits-", "").replace("-int8", ""): round(float((best[mods == m] > th).mean()), 3) for m in sorted(set(mods))})
        print(tag)
        for th, r in rep.items():
            print(" ", th, "recall", r["recall"], "FP/h", r["fp_per_h"], "confusable", r["confusable"], r["by"] if th in (0.5, 0.8) else "", flush=True)
        return rep

    nets = []
    for ni in range(o.nets):
        torch.manual_seed(10 + ni)
        net = Net()
        opt = torch.optim.AdamW(net.parameters(), 2e-3, weight_decay=1e-2)
        B = 1024
        steps = min(1200, len(Xp) // (B // 4))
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
            if ep >= 2:                                             # mine what still fools it
                s = score(net, lambda i, j: T.get(T.ok[i:j]), len(T.ok))
                k = min(40000, len(s) // 20)
                hard = T.ok[torch.topk(s, k).indices]
            print("net", ni, "epoch", ep, "loss", round(tot / steps, 4), "s", round(time.time() - t0), flush=True)
        nets.append(net.eval())
        rep = evaluate([net], f"net {ni}")
    rep = evaluate(nets, "ensemble")
    ex = Export(nets, mu, sd).eval()
    torch.onnx.export(ex, torch.zeros(1, W, 96), f"{o.out}/jarvis_ww.onnx", input_names=["x"], output_names=["p"], opset_version=13, dynamo=False)
    json.dump({str(k): v for k, v in rep.items()}, open(f"{o.out}/report.json", "w"), indent=1)


if __name__ == "__main__":
    main()
