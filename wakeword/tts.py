"""Synthesise wake word clips and confusable words with many open Piper / Coqui voices."""
import argparse, os, random, tarfile, numpy as np
from common import fetch, trim, TTS, CACHE, SR

P = lambda w: [w + ".", w + "!", w + "?", w]
POS = {
    "en": P("Jarvis") + ["Hey, Jarvis.", "Hey Jarvis!", "Okay, Jarvis."],
    "ru": P("Джарвис") + ["Хей, Джарвис.", "Эй, Джарвис!"],
    "bg": P("Джарвис") + ["Хей, Джарвис.", "Ей, Джарвис!"],
    "kk": P("Джарвис"), "uk": P("Джарвіс") + ["Гей, Джарвіс."],
    "sr": P("Džarvis") + ["Hej, Džarvis."], "hr": P("Džarvis"), "sl": P("Džarvis"), "cs": P("Džarvis") + ["Hej, Džarvis."],
    "sk": P("Džarvis") + ["Hej, Džarvis."], "lt": P("Džarvis"), "lv": P("Džarvis"), "et": P("Džarvis"),
    "pl": P("Dżarwis") + ["Hej, Dżarwis."], "ro": P("Gearvis"), "hu": P("Dzsárvisz"), "tr": P("Carvis"),
    "it": P("Giarvis"), "fr": P("Djarvis"), "de": P("Dscharwis"), "ka": P("ჯარვის"), "nl": P("Djarvis"),
}
CYR = ["Сервис.", "Чарльз.", "Джордж.", "Жарко.", "Джаз.", "Дарвин.", "Трэвис.", "Завис.", "Барбарис.", "Кипарис.", "Джокер.",
       "Париж.", "Марвин.", "Девиз.", "Борис.", "Ирис.", "Денис.", "Джинсы.", "Джек.", "Жених.", "Карниз.", "Джунгли.",
       "Нарцисс.", "Жара вниз.", "Царь.", "Чардаш.", "Ярмарка.", "Давид.", "Джем.", "Чашка.", "Дай ми.", "Рис.", "Джип."]
LATSL = ["Servis.", "Džordž.", "Džez.", "Darvin.", "Travis.", "Marvin.", "Devis.", "Boris.", "Denis.", "Džep.", "Džoker.", "Pariz.",
         "Karneval.", "Džungla.", "Žaba.", "Čarobno.", "Jaris.", "Kiparis.", "Avis.", "Džin."]
NEG = {
    "en": ["Service.", "Travis.", "Marvin.", "Java.", "Harvest.", "The jar.", "Charlie.", "Nervous.", "Jar is full.", "Java is.",
           "Jealous.", "Davis.", "Jasmine.", "Jared.", "Jeremy.", "Gorgeous.", "Elvis.", "Charges.", "Larvae.", "Marvelous.",
           "Carve this.", "Starve us.", "The job is.", "Drive us.", "Jargon.", "Garage.", "Jar of jam.", "Chavez.", "Jaw.",
           "Arvid.", "Harvey.", "Jarring.", "Giant.", "Germany.", "Journey.", "Hey George.", "Hey Travis.", "Harris."],
    "ru": CYR, "bg": CYR, "kk": CYR, "uk": ["Сервіс.", "Чарльз.", "Джордж.", "Джаз.", "Дарвін.", "Тревіс.", "Барбарис.", "Кипарис.",
                                           "Марвін.", "Девіз.", "Борис.", "Денис.", "Карниз.", "Джунглі.", "Ярмарок.", "Давид."],
    "sr": LATSL, "hr": LATSL, "sl": LATSL, "cs": LATSL, "sk": LATSL, "lt": LATSL, "lv": LATSL, "et": LATSL,
    "pl": ["Serwis.", "Dżordż.", "Dżez.", "Darwin.", "Marwin.", "Dewiza.", "Borys.", "Denis.", "Dżungla.", "Dżoker.", "Paryż.", "Żar."],
    "ro": ["Serviciu.", "George.", "Darwin.", "Marvin.", "Boris.", "Paris.", "Geam.", "Gem.", "Geantă."],
    "hu": ["Szerviz.", "Dzsungel.", "Dzsessz.", "Darvin.", "Marvin.", "Dzsóker.", "Párizs."],
    "tr": ["Servis.", "Caz.", "Cadde.", "Carşı.", "Paris.", "Ceviz.", "Cephe.", "Çarşı."],
    "it": ["Servizio.", "Giardino.", "Giorgio.", "Paris.", "Marvin.", "Giallo.", "Giapponese."],
    "fr": ["Service.", "Jardin.", "Avis.", "Travis.", "Paris.", "Jazz.", "Davis."],
    "de": ["Service.", "Dschungel.", "Jazz.", "Darwin.", "Marvin.", "Paris.", "George."],
    "ka": ["სერვისი.", "ჯაზი.", "პარიზი.", "ჯუნგლი."], "nl": ["Service.", "Jazz.", "Darwin.", "Marvin.", "Parijs."],
}
# (model, language, clips per speaker positive, clips per speaker negative)
G = [
    [("vits-piper-en_US-libritts_r-medium-int8", "en", 3, 3, 0, 300)],
    [("vits-piper-en_US-libritts_r-medium-int8", "en", 3, 3, 300, 600)],
    [("vits-piper-en_US-libritts_r-medium-int8", "en", 3, 3, 600, 904)],
    [("vits-piper-en_GB-vctk-medium-int8", "en", 8, 6), ("vits-piper-en_US-l2arctic-medium-int8", "en", 30, 15),
     ("vits-piper-en_US-arctic-medium-int8", "en", 16, 8)],
    [("vits-piper-ru_RU-dmitri-medium-int8", "ru", 260, 130), ("vits-piper-ru_RU-ruslan-medium-int8", "ru", 260, 130),
     ("vits-piper-ru_RU-denis-medium-int8", "ru", 260, 130)],
    [("vits-piper-ru_RU-irina-medium-int8", "ru", 260, 130), ("vits-piper-uk_UA-ukrainian_tts-medium-int8", "uk", 200, 100),
     ("vits-piper-uk_UA-lada-x_low-int8", "uk", 160, 80)],
    [("vits-coqui-bg-cv", "bg", 300, 150), ("vits-coqui-hr-cv", "hr", 160, 80), ("vits-coqui-sl-cv", "sl", 160, 80),
     ("vits-coqui-sk-cv", "sk", 160, 80), ("vits-coqui-cs-cv", "cs", 160, 80)],
    [("vits-piper-sr_RS-serbski_institut-medium-int8", "sr", 260, 130), ("vits-piper-cs_CZ-jirka-medium-int8", "cs", 200, 100),
     ("vits-piper-sk_SK-lili-medium-int8", "sk", 200, 100), ("vits-piper-sl_SI-artur-medium-int8", "sl", 200, 100)],
    [("vits-piper-pl_PL-darkman-medium-int8", "pl", 200, 100), ("vits-piper-pl_PL-gosia-medium-int8", "pl", 200, 100),
     ("vits-piper-pl_PL-mc_speech-medium-int8", "pl", 200, 100), ("vits-piper-ro_RO-mihai-medium-int8", "ro", 160, 80)],
    [("vits-piper-kk_KZ-issai-high-int8", "kk", 90, 45), ("vits-piper-tr_TR-dfki-medium-int8", "tr", 160, 80),
     ("vits-piper-tr_TR-fettah-medium-int8", "tr", 160, 80), ("vits-piper-hu_HU-imre-medium-int8", "hu", 160, 80)],
    [("vits-piper-it_IT-paola-medium-int8", "it", 160, 80), ("vits-piper-it_IT-riccardo-x_low-int8", "it", 160, 80),
     ("vits-piper-ka_GE-natia-medium-int8", "ka", 160, 80), ("vits-piper-hu_HU-berta-medium-int8", "hu", 160, 80),
     ("vits-coqui-uk-mai", "uk", 200, 100)],
    [("vits-piper-en_GB-alan-medium-int8", "en", 80, 40), ("vits-piper-en_GB-northern_english_male-medium-int8", "en", 80, 40),
     ("vits-piper-en_GB-southern_english_male-medium-int8", "en", 30, 15), ("vits-piper-en_US-ryan-medium-int8", "en", 80, 40),
     ("vits-piper-en_US-joe-medium-int8", "en", 80, 40), ("vits-piper-en_US-hfc_male-medium-int8", "en", 80, 40),
     ("vits-piper-en_US-kusal-medium-int8", "en", 80, 40), ("vits-piper-en_GB-aru-medium-int8", "en", 25, 12)],
]


def load(model):
    import sherpa_onnx as so
    d = f"{CACHE}/{model}"
    if not os.path.isdir(d):
        try:
            t = fetch(TTS + model + ".tar.bz2", f"{CACHE}/{model}.tar.bz2")
        except RuntimeError:
            alt = model.replace("-int8", "")
            if alt == model:
                return None
            t = fetch(TTS + alt + ".tar.bz2", f"{CACHE}/{alt}.tar.bz2")
            d = f"{CACHE}/{alt}"
        with tarfile.open(t) as f:
            f.extractall(CACHE)
    onnx = [f for f in os.listdir(d) if f.endswith(".onnx")][0]
    data = f"{d}/espeak-ng-data" if os.path.isdir(f"{d}/espeak-ng-data") else ""
    c = so.OfflineTtsConfig(model=so.OfflineTtsModelConfig(
        vits=so.OfflineTtsVitsModelConfig(model=f"{d}/{onnx}", tokens=f"{d}/tokens.txt", data_dir=data, lexicon=""),
        num_threads=int(os.environ.get("WW_THREADS", "2"))))
    return so.OfflineTts(c)


def main():
    import scipy.signal as ss
    a = argparse.ArgumentParser()
    a.add_argument("--group", type=int, required=True)
    a.add_argument("--out", required=True)
    a.add_argument("--limit", type=int, default=0)
    o = a.parse_args()
    rnd = random.Random(1000 + o.group)
    clips, meta = [], []
    for spec in G[o.group]:
        model, lang, npos, nneg = spec[:4]
        lo, hi = (spec[4], spec[5]) if len(spec) > 4 else (0, 10 ** 9)
        try:
            t = load(model)
        except Exception as e:  # noqa: BLE001
            print("SKIP", model, e, flush=True)
            continue
        if t is None:
            continue
        done = 0
        for sid in range(lo, min(hi, max(1, t.num_speakers))):
            if o.limit and done >= o.limit:
                break
            jobs = [(1, rnd.choice(POS[lang][:4] if rnd.random() < 0.8 else POS[lang])) for _ in range(npos)] + \
                   [(0, rnd.choice(NEG[lang])) for _ in range(nneg)]
            for lab, text in jobs:
                if o.limit and done >= o.limit and rnd.random() < 0.9:
                    continue
                g = t.generate(text, sid=sid, speed=rnd.uniform(0.75, 1.4))
                x = np.array(g.samples, np.float32)
                if g.sample_rate < 1 or len(x) < 2000:
                    continue
                if g.sample_rate != SR:
                    from math import gcd
                    k = gcd(g.sample_rate, SR)
                    x = ss.resample_poly(x, SR // k, g.sample_rate // k)
                x = trim(x.astype(np.float32))
                if not (0.25 * SR < len(x) < 2.2 * SR):
                    continue
                x = x / (np.abs(x).max() + 1e-6) * 0.7
                clips.append((x * 32767).astype(np.int16))
                meta.append((lab, model, sid, text))
                done += 1
        print(model, "speakers", t.num_speakers, "clips", done, flush=True)
        del t
    off = np.cumsum([0] + [len(c) for c in clips])
    np.savez(o.out, audio=np.concatenate(clips), off=off, lab=np.array([m[0] for m in meta], np.int8),
             model=np.array([m[1] for m in meta]), sid=np.array([m[2] for m in meta], np.int32),
             text=np.array([m[3] for m in meta]))
    print("TOTAL", len(clips), "positives", sum(m[0] for m in meta))


if __name__ == "__main__":
    main()
