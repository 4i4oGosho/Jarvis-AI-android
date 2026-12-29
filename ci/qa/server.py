"""Stand-in for Gemini and for Claude during the emulator test. Speaks their protocols, follows a script, checks every request."""
import asyncio, base64, hashlib, json, math, os, re, struct, threading, time, wave
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LOG = open("server.log", "a", buffering=1)
REQ = open("requests.jsonl", "a", buffering=1)
ASKED = open("claude.jsonl", "a", buffering=1)                       # what Claude has been asked; it has a grammar of its own, see claude_types.py
CLAUDE_KEY = "sk-ant-api03-TEST-0123456789abcdefghijklmnopqrstuvwxyz"
problems = []


def log(*a):
    print(*a, flush=True)
    LOG.write(" ".join(map(str, a)) + "\n")


def say(t):
    return {"text": t}


def call(fn, **args):
    return {"functionCall": {"name": fn, "args": args}, "thoughtSignature": base64.b64encode(b"sig-" + fn.encode()).decode()}


# what the "model" answers to each spoken clip; the clip is recognised by an exact piece of its sound
SPOKEN = {
    "open_settings": ("Джарвис, отвори настройките", [call("open_app", name="Settings")]),
    "one_breath": ("Какво време ще е утре?", [call("weather", place="Plovdiv", day="tomorrow", plain=True)]),
    "call_maria": ("Обади се на Мария", [call("call", who="Мария")]),
    "no": ("Не, недей", "CONFIRM_NO"),
    "yes": ("Да, обади се", "CONFIRM_YES"),
    "second": ("Втората, моля", [call("call", who="Рени")]),              # the way a light model does it: the name again, without saying which
    "television": ("Отвори настройките", [call("open_app", name="Settings", more=False)]),
    "who_me_asks": ("Джарвис, отвори настройките", [call("open_app", name="Settings", more=False)]),
    "who_she_asks": ("Отвори настройките", [call("open_app", name="Settings", more=False)]),
}
# what a light model makes of a recording when it has misheard it; a file called "brain" says which one it is today
BRAIN = {
    "alarm": [call("set_alarm", hour=0, minute=0)],                                                  # out of nothing at all
    "heard": [say("# Пусни фенерчето\n"), call("flashlight", on=True)],                              # it has heard him, whatever the other one says
    "echo": [say("# (His spoken words.)\n"), call("set_alarm", hour=0, minute=1)],                   # it has taken a note of ours for his words
    "echo_only": [say("# (His spoken words.)\nThe alarm is set for one minute past midnight, sir.")],
    "song": [call("play_music", query="Song", kind="my_playlist", app="auto", more=False)],
    "posne": [call("play_music", query="Posne playlist funk", kind="my_playlist", app="auto", more=False)],
    "driver": [call("call", who="шофьора")],
    "which": [say("# Обади се на шофьора\nWhich driver do you mean, sir?")],
    "ignore": [say("# …\nIGNORE")],
    "torch": [call("flashlight", on=True)],
    "reni": [call("send_message", to="Рене", text="Закъснявам с десет минути", app="viber")],
    "navigate": [call("navigate_to", place="Равда", app="waze")],
    "cafe": [call("navigate_to", place="Кафе Синият пингвин", app="waze")],
    "yes": "CONFIRM_YES",
    "stop_clip": [call("media", action="pause", what="video")],
    "go_on": [call("media", action="play", what="video")],
    "sight": [say("# А това вдясно?\n"), say("A small plant, sir, and it would like some water.")],
    "farther": [call("camera_view", action="closer")],
    "none": [say("# …\nIGNORE")],
}


def size(jpg):
    """Width and height of a JPEG, from its own header."""
    i = 2
    while i < len(jpg) - 9:
        if jpg[i] != 0xFF:
            return "?"
        if jpg[i + 1] in (0xC0, 0xC1, 0xC2):
            return f"{int.from_bytes(jpg[i + 7:i + 9], 'big')}x{int.from_bytes(jpg[i + 5:i + 7], 'big')}"
        i += 2 + int.from_bytes(jpg[i + 2:i + 4], "big")
    return "?"
COMMAND_AT = {"television": (10.2, 11.25)}                        # the rest of that recording is a film
HERE = os.path.dirname(os.path.abspath(__file__))
PIECES = {}
for name in SPOKEN:
    w = wave.open(f"{HERE}/{name}.wav")
    pcm = w.readframes(w.getnframes())
    v = struct.unpack(f"<{len(pcm) // 2}h", pcm)
    a, b = [int(x * 16000) for x in COMMAND_AT.get(name, (0, len(v) / 16000))]
    top = max(range(a, b - 1600, 400), key=lambda i: sum(map(abs, v[i:i + 1600])))
    PIECES[name] = pcm[top * 2:top * 2 + 1600]


def which(raw):
    for name, p in PIECES.items():
        if p in raw:
            return name
    return ""


# typed commands: a piece of the words -> what the "model" does
TYPED = [
    ("Светни ми", [call("flashlight", on=True)]),                      # what nobody can do from the words alone
    ("Стига толкова светлина", [call("flashlight", on=False)]),
    ("the protocol Home", [call("protocol", action="run", name="Home")]),
    ("клип за черни дупки", [say("Certainly, sir. "), call("open_app", name="YouTube", more=True)]),            # the light models set out on foot
    ("ютуб и пусни нещо", [call("play_music", query="", kind="video", app="youtube", more=False)]),
    ("пиши на Рени по Viber", [call("send_message", to="Рени Вайбър", text="Закъснявам с десет минути", app="viber")]),
    ("пиши на Стоян по Viber", [call("send_message", to="Стоян", text="Къде си?", app="viber")]),
    ("пиши на Петя по Viber", [call("send_message", to="Петя", text="Ще дойда утре", app="viber")]),
    ("пиши на Гошо по Viber", [call("send_message", to="Гошо", text="Здрасти", app="viber")]),
    ("пиши на Димитър в Instagram", [call("send_message", to="Dimitar", text="Утре снимаме в десет", app="instagram")]),
    ("Прати SMS на Мария", [call("send_message", to="Мария", text="Обади ми се, като можеш", app="sms")]),
    ("аларма за седем и пет", [call("set_alarm", hour=7, minute=5)]),
    ("Таймер за десет минути", [call("set_timer", seconds=600)]),
    ("Кога ми е алармата", [call("show_alarms", more=False)]),
    ("Прочети ми съобщенията", [call("read_notifications")]),
    ("Запомни плейлистите ми", [call("play_music", query="", kind="names_only", app="auto", more=False)]),
    ("Пусни видео за торнадо", [call("play_music", query="торнадо", kind="video", app="youtube", any=True, more=False)]),
    ("Пиши на Рене", [call("send_message", to="Рене", text="Закъснявам с десет минути", app="viber")]),
    ("Напомни ми за водата", [call("set_reminder", text="drink some water", at="2030-01-01T10:00", repeat="none")]),
    ("Сложи аларма, Джарвис", [call("set_alarm", hour=0, minute=0)]),
    ("Закарай ме в Равда", [call("navigate_to", place="Равда")]),
    ("Отвори Spotify", [call("open_app", name="Spotify", more=False)]),
    ("Отвори камерата", [call("open_app", name="Camera", more=False)]),
    ("Включи Bluetooth", [call("switch_setting", what="bluetooth", on=True)]),
    ("Изключи Bluetooth", [call("switch_setting", what="bluetooth", on=False)]),
    ("Мисли с Gemini", [call("adjust_jarvis", setting="brain", value="gemini")]),
    ("Мисли с Claude", [call("adjust_jarvis", setting="brain", value="claude")]),
    ("Личните неща и на заключен", [call("adjust_jarvis", setting="private_when_locked", value="on")]),
    ("Ключовете са в синьото яке", [call("things", action="put", thing="ключовете", where="в синьото яке", where_english="in the blue jacket")]),
    ("Къде са ми ключовете", [call("things", action="find", thing="ключовете ми")]),
    ("Къде е паспортът", [call("things", action="find", thing="паспорта")]),
    ("по-саркастичен", [call("adjust_jarvis", setting="sarcasm", value="more")]),
    ("Покажи кълбото", [call("adjust_jarvis", setting="floating_orb", value="on")]),
    ("Колко аларми имам", [call("show_alarms", more=True)]),
    ("Колко бърз е интернетът", [call("internet_speed")]),
    ("тъмния режим", [say("Right away, sir. "), call("open_app", name="Settings", more=True)]),
    ("Направи го пак", [call("flashlight", on=True)]),
    ("Забрави разговора", [call("forget", what="the conversation")]),
    ("ракетата", [call("tap", target="Rocket launch")]),
    ("Звънни на Рени", [call("call", who="Рени")]),
    ("Щом включа зарядното", [call("when_happens", action="add", event="charger_on", say="Your coffee is ready, sir.", often="always", more=False)]),
    ("Когато ми пише Димитър", [call("when_happens", action="add", event="message", what="Димитър", command="Колко е 20 процента от 1450?", often="once", more=False)]),
    ("Какви правила", [call("when_happens", action="list", more=False)]),
    ("Махни всички правила", [call("when_happens", action="delete", which="all", more=False)]),
    ("тук е вкъщи", [call("places", action="save_place", name="home", more=False)]),
    ("БГ радио", [call("radio", action="play", station="БГ Радио", more=False)]),
    ("Спри радиото", [call("media", action="stop", what="music")]),
    ("Summer Vibes 2023", [call("play_music", query="Summer Vibes 2023", kind="my_playlist", app="spotify", more=False)]),
    ("Summer Vibes 1999", [call("play_music", query="Summer Vibes 1999", kind="my_playlist", app="spotify", more=False)]),
    ("песента от началото", [call("media", action="restart", what="music")]),
    ("на минута и половина", [call("media", action="seek_to", seconds=90, what="music")]),
    ("Спри сериала", [call("media", action="pause", what="video")]),
    ("след половин час", [call("media", action="stop_after", minutes=30)]),
    ("по Viber", [call("call", who="Рени", app="viber")]),
    ("някаква музика", [call("play_music", query="", kind="playlist", app="auto", more=False)]),
    ("Клапа", [call("slate", action="clap", scene="3", take=2, more=False)]),
    ("беше добър", [call("slate", action="good", more=False)]),
    ("дублите", [call("slate", action="list", more=False)]),
    ("суфльора", [say("Of course. "), call("prompter", action="open", more=False, text="Здравейте! Аз съм Георги от Visionary Productions.\n\nСнимаме кратки видеа за заведения, хотели и магазини. Идваме на място, хващаме най-хубавата светлина и монтираме така, че хората да спрат да превъртат.\n\nАко искате Вашето място да изглежда като на кино, пишете ни в Instagram. Първата консултация е безплатна.")]),
    ("Провери се", [call("self_check")]),
    ("Netflix на телевизора", [call("tv", action="open", what="Netflix", more=False)]),
    ("на телевизора", [say("Certainly. "), call("tv", action="play", what="Back in Black AC/DC", more=False)]),
    ("Намали телевизора", [call("tv", action="volume_down", more=False)]),
    ("Телевизорът на 30", [call("tv", action="volume", number=30, more=False)]),
    ("Изключи телевизора", [call("tv", action="off", more=False)]),
    ("Back in Black", [call("play_music", query="Back in Black AC/DC", kind="song", app="auto", more=False)]),
    ("в Spotify", [call("play_music", query="Back in Black AC/DC", kind="song", app="spotify", more=False)]),
    ("Следващата", [call("media", action="next")]),
    ("Какво свири", [call("media", action="whats_playing")]),
    ("Спри музиката", [call("media", action="pause")]),
    ("Продължи музиката", [call("media", action="play")]),
    ("тази песен", [call("media", action="whats_playing")]),
    ("тази седмица", [call("weather", day="week", plain=False)]),
    ("време ще е утре", [call("weather", day="tomorrow", plain=True)]),          # the words of one_breath.wav, for a model that gets them in writing
    ("времето", [call("weather", day="today", plain=True)]),
    ("Бургас", [call("places", action="travel_time", place="Бургас")]),
    ("бензиностанция", [call("places", action="nearest", kind="petrol")]),
    ("паркирах", [call("places", action="save_parking")]),
    ("златният час", [call("golden_hour")]),
    ("процента", [call("calculate", expression="1450*20%", label="20% от 1450 €")]),
    ("QR", [call("show_qr", text="https://instagram.com/visionaryproductions25", title="Visionary Productions")]),
    ("Запиши лекцията", [call("recorder", action="start", kind="lecture", title="")]),
    ("Спри записа", [call("recorder", action="stop")]),
    ("конспект", [call("recorder", action="read")]),
    ("да уча", [call("mode", which="focus", on=True, minutes=25, what="Микроикономика")]),
    ("режима за учене", [call("mode", which="focus", on=False)]),
    ("Превеждай", [call("mode", which="interpreter", on=True, language="English")]),
    ("шофиране", [call("mode", which="driving", on=True)]),
    ("Отговори", [call("reply_to_message", who="Димитър", text="Идвам след десет минути")]),
    ("новини за", [say("Certainly."), call("web_search", query="diesel price Bulgaria today")]),
]
AFTER = {
    "read_page": "It is about Plovdiv, sir: one of the oldest living cities in Europe, on both banks of the Maritsa.",
    "slate": "Two takes so far, sir, and the first one is the keeper.",
    "places": "Burgas is about two and a half hours away, sir, traffic permitting.",
    "golden_hour": "The evening light turns golden shortly after four, sir, though I would keep an eye on the clouds.",
    "calculate": "That is two hundred and ninety euros, sir.",
    "recorder": "The lecture was about elasticity of demand, sir. Shall I quiz you on it?",
    "web_search": "Diesel is holding steady this week, sir.",
}


def script(req):
    c = req["contents"]
    last = c[-1]
    parts = last["parts"]
    system = req.get("systemInstruction", {}).get("parts", [{}])[0].get("text", "")
    for p in parts:                                                # a piece of a recorded lecture
        if p.get("inlineData", {}).get("mimeType") == "audio/aac" and not system.startswith("You are JARVIS"):
            raw = base64.b64decode(p["inlineData"]["data"])
            open(f"tape_{int(time.time() * 1000)}.aac", "wb").write(raw)
            log("TAPE", len(raw), "bytes, header", raw[:7].hex())
            return [say("Лекторът обясни еластичността на търсенето: с колко процента се променя търсеното количество, когато цената се промени с един процент. Пример: хлябът е с нееластично търсене.")]
    clip = next((which(base64.b64decode(p["inlineData"]["data"])) for p in parts if p.get("inlineData", {}).get("mimeType") == "audio/wav"), None)
    if clip in ("yes", "no") and "THE PHONE IS RINGING" in system:
        log("RINGING", clip)
        return [say("# Вдигни\n" if clip == "yes" else "# Откажи\n"), call("call_control", action="answer" if clip == "yes" else "decline")]
    if clip == "yes" and "A FEW MINUTES AGO HE STOPPED HIS ALARM" in system:
        return [say("# Да, станах\nI am proud of you, sir.")]
    if clip == "open_settings" and "HIS ALARM IS RINGING" in system:      # what the song sings
        return [say("# I hit the sack, wake up now, get up and stop it\n"), call("wake_alarm", action="stop")]
    if clip in ("yes", "no") and "HIS ALARM IS RINGING" in system:
        log("ALARM", clip, "wake_alarm offered:", any(d["name"] == "wake_alarm" for t in req.get("tools", []) for d in t.get("functionDeclarations", [])))
        return [say("# Станах\n" if clip == "yes" else "# Още пет минути\n"), call("wake_alarm", action="stop" if clip == "yes" else "snooze")]
    pictures = [p for p in parts if p.get("inlineData", {}).get("mimeType") == "image/jpeg"]
    if pictures and "the owner's phone screen" in parts[-1].get("text", ""):
        open(f"screen_{int(time.time())}.jpg", "wb").write(base64.b64decode(pictures[0]["inlineData"]["data"]))
        log("SCREEN", size(base64.b64decode(pictures[0]["inlineData"]["data"])), "in Bulgarian" if "in Bulgarian" in parts[-1]["text"] else "in English", "|", re.sub(r"\s+", " ", parts[-1]["text"])[:90])
        return [say("Your home screen, sir, as tidy as ever.")]
    if pictures and any("(What the camera sees" in p.get("text", "") for p in parts):
        raw = base64.b64decode(pictures[-1]["inlineData"]["data"])
        old = sum("inlineData" in p and p["inlineData"]["mimeType"] == "image/jpeg" for m in c[:-1] for p in m["parts"])
        open(f"seen_{H.seen:02d}.jpg", "wb").write(raw)
        H.seen += 1
        sound = any(p.get("inlineData", {}).get("mimeType", "").startswith("audio") for p in parts)
        log("EYE", size(raw), len(raw) // 1024, "KB with", "the sound" if sound else "the words", "| he knows that it is open:", "THE CAMERA IS OPEN" in system, "| old pictures:", old, "|", next((p["text"] for p in parts if "text" in p), "")[:60])
        if old:
            problems.append(f"{old} pictures from earlier are sent again")
        if any(p.get("functionResponse", {}).get("name") == "camera_view" for p in parts):
            log("EYE AGAIN", size(raw), "after", next(p["functionResponse"]["response"] for p in parts if "functionResponse" in p))
            return [say("It says \"Mind the step\", sir.")]
        if not sound and "най-отзад" in parts[0].get("text", ""):
            return [call("camera_view", action="closer")]
        if not sound:
            return [say("A desk, sir. "), say("And on it more coffee cups than is wise.")]
    if "These are rough notes" in parts[-1].get("text", ""):
        return [say("Еластичност на търсенето\n\nНакратко:\nКак търсеното количество реагира на промяна в цената и защо това решава дали поскъпването носи повече приходи.\n\nОсновни точки:\n- Еластичността сравнява процентни промени.\n- При нееластично търсене по-високата цена увеличава приходите.\n\nПонятия:\n- Нееластично търсене: количеството се променя по-слабо от цената.\n\nВъзможни въпроси на изпита:\n- Защо хлябът е с нееластично търсене? Защото няма близък заместител.")]
    look = parts[0].get("text", "")
    if look.startswith("(Not from him: a look back"):
        log("LOOK BACK", re.search(r'asked for this: "(.*?)"', look).group(1), "| the screen came along:", "On the screen now" in look)
        if "тъмния режим" in look and H.dark < 2:                     # it had stopped at the door
            H.dark += 1
            m = re.search(r"button: (Accessibility|Display|Security|Location)", look)          # whatever has remained on the screen after that
            return [call("scroll", direction="down")] if H.dark == 1 else [call("tap", target=m.group(1) if m else "Display")]
        if "мрежата" in look and "Влез" in look or H.dark:
            return [say("DONE")]
        return [say("DONE.")]
    fr = [p["functionResponse"] for p in parts if "functionResponse" in p]
    if fr:
        # every signature must come back untouched
        prev = c[-2]["parts"]
        for p in prev:
            if "functionCall" in p and "thoughtSignature" not in p:
                problems.append("thoughtSignature lost for " + p["functionCall"]["name"])
        r = fr[-1]
        body = json.dumps(r["response"], ensure_ascii=False)
        n = r["name"]
        if n == "open_app" and "play_music" in body and "error" in r["response"]:
            return [call("play_music", query="черни дупки", kind="video", app="youtube", any=True, more=False)]
        if n in ("open_app", "scroll") and any("тъмния режим" in p.get("text", "") for c0 in c for p in c0["parts"]):
            return [say("There you are, sir.")]                       # the light models like to stop one step before the end
        if n == "tap" and "error" in r["response"]:                    # it tries the same thing again, as they do
            at = max(i for i, c0 in enumerate(c) if "ракетата" in c0["parts"][0].get("text", "")) if any("ракетата" in c0["parts"][0].get("text", "") for c0 in c) else len(c)
            if at < len(c) and sum("functionResponse" in p for c0 in c[at:] for p in c0["parts"]) < 2:
                return [call("tap", target="The rocket button")]
        if n == "show_alarms":
            times = re.findall(r"\b\d{1,2}:\d\d\b", body)
            return [say(f"You have {len(set(times))} alarms, sir.")]
        if n == "open_app" and any("Влез" in p.get("text", "") for c0 in c[-3:] for p in c0["parts"]):
            n = "read_screen"                                      # it has already brought the screen with it
        if n == "weather":
            return [say("A mixed week, sir. "), say("The best day for being outdoors looks to be the one after tomorrow.")]
        if n in AFTER and "result" in r["response"]:
            return [say(AFTER[n])]
        if n == "protocol":                                            # as the real one does it: everything in one go, and the letters as well
            return [say("Welcome home, sir. The silence was becoming unbearable. "), call("read_notifications", limit=3), call("play_music", query="Back in Black AC/DC", kind="song", app="auto", more=False)]
        if n == "daily_briefing":
            return [say("Good evening, sir. Your day is clear and the battery is healthy.")]
        if n == "read_screen":
            m = re.search(r"\[(\d+)\] button: (Network|Battery|Connected|Sound|Apps)", body)
            return [call("tap", target=m.group(1) if m else "Battery")]
        if n == "tap":
            return [say("There you are, sir.")]
        if n == "read_notifications" and "result" in r["response"]:
            return [say("One message, sir, from Димитър: he asks when you will be at the shoot.")]
        if n == "device_status":
            return [say("All systems are operational, sir.")]
        return [say(("Done, sir." if "result" in r["response"] else "I am afraid that did not work, sir."))]
    audio = [p for p in parts if "inlineData" in p]
    if audio:
        raw = base64.b64decode(audio[0]["inlineData"]["data"])
        name = which(raw)
        if not parts[0].get("text", "").startswith("Listen to the recording") or "(His spoken words" in json.dumps(c, ensure_ascii=False):
            problems.append("the note next to the recording: " + json.dumps(parts[0], ensure_ascii=False)[:80])
        if os.path.exists("brain"):
            today = open("brain").read().strip()
            log("CLIP misheard as", today, "seconds", round((len(raw) - 44) / 32000, 2), "| in a car:", "He is in a car" in system)
            time.sleep(0.5)
            if BRAIN[today] == "CONFIRM_YES":
                m = re.search(r"\(id (a\d+)\)", system)
                return [call("confirm", id=m.group(1) if m else "?", approve=True)]
            return BRAIN[today]
        log("CLIP", name or "unknown", "seconds", round((len(raw) - 44) / 32000, 2))
        if not name:                                                  # what was that? kept for whoever reads the results
            open(f"unknown_{int(time.time())}.wav", "wb").write(raw)
        if system.startswith("You are JARVIS, interpreting"):
            return [say("<heard>Джарвис, отвори"), say(" настройките</heard><to "), say("en>Would you open the settings, please?")]
        shared = " ".join(p.get("text", "") for p in parts if "shared this with you" in p.get("text", ""))
        if shared:
            u = re.search(r"https?://\S+", shared)
            log("SHARED", shared[-120:].replace("\n", " "))
            return [say("# Обобщи ми го\n"), call("read_page", url=u.group(0) if u else "", question="")]
        heard, ans = SPOKEN.get(name, ("(неясно)", [say("I'm afraid I didn't catch that, sir.")]))
        if isinstance(ans, str):
            m = re.search(r"\(id (a\d+)\)", req["systemInstruction"]["parts"][0]["text"])
            return [say(f"# {heard}\n"), call("confirm", id=m.group(1) if m else "?", approve=ans == "CONFIRM_YES")]
        if name == "open_settings":                                   # one that cannot let go of the old way
            return [say("<heard>" + heard[:6]), say(heard[6:] + "</heard>")] + ans
        if name != "television" and all("functionCall" in a for a in ans):
            return ans
        return [say("# " + heard[:6]), say(heard[6:] + "\n")] + ans
    t = parts[0].get("text", "")
    # the same words as in the recording of today, but in writing: those who had nothing wrong but their ears do the right thing now
    if os.path.exists("brain") and os.path.exists("words") and t.strip() and open("words").read().strip() == t.strip():
        today = open("brain").read().strip()
        if today in ("cafe", "stop_clip", "go_on"):
            log("IN WRITING", today)
            return BRAIN[today]
    for piece, answer in TYPED:
        if piece in t:
            return answer
    if "аларма след малко" in t:                                      # a real one, two minutes from now by the phone's own clock
        import datetime
        now = datetime.datetime.fromisoformat(re.search(r"ISO (\S+)", system).group(1)) + datetime.timedelta(minutes=2)
        return [call("set_alarm", hour=now.hour, minute=now.minute)]
    if "фенер" in t:
        return [call("flashlight", on=True)]
    if "доклад" in t:
        return [say("One moment, sir."), call("daily_briefing")]
    if "екрана" in t:
        return [call("read_screen")]
    if "напомни" in t.lower():
        at = time.strftime("%Y-%m-%dT%H:%M", time.localtime(time.time() + 75))
        now = re.search(r"ISO (\S+)", req["systemInstruction"]["parts"][0]["text"])
        if now:                                                   # the phone's clock, not ours
            import datetime
            at = (datetime.datetime.fromisoformat(now.group(1)) + datetime.timedelta(minutes=4 if "четири минути" in t else 1)).strftime("%Y-%m-%dT%H:%M")
        return [call("set_reminder", text="drink some water", at=at, repeat="none")]
    if "Влез" in t:
        return [call("open_app", name="Settings", more=True)]
    if "обади" in t.lower():
        return [call("call", who="Мария")]
    if "изтрий" in t.lower():
        return [call("tap", target="Delete")]
    if "състояние" in t.lower():
        return [call("device_status")]
    if "запомни" in t.lower():
        return [call("remember", fact="He drinks his coffee without sugar")]
    return [say("I can open your apps, manage your calls and messages, and keep an eye on the weather. "), say("What shall we begin with, sir?")]


def improper(r):
    """What the real one refuses with a 400, as far as it can be seen from outside."""
    l = []
    extra = set(r) - {"model", "max_tokens", "messages", "system", "tools", "stream", "output_config", "thinking"}
    if extra:
        l.append(f"unknown fields {sorted(extra)}")
    if r.get("model") != "claude-haiku-5-5":
        l.append(f"model {r.get('model')}")
    if r.get("output_config", {}).get("effort") not in ("low", "medium", "high"):
        l.append("effort")
    m = r["messages"]
    if not m or m[0]["role"] != "user" or m[-1]["role"] != "user":
        l.append("he has to begin and to end")
    open_ids = []
    for i, t in enumerate(m):
        b = t["content"] if isinstance(t["content"], list) else [{"type": "text", "text": t["content"]}]
        if i and m[i - 1]["role"] == t["role"]:
            l.append("two turns of the same one")
        if not b:
            l.append("an empty turn")
        got = [x["tool_use_id"] for x in b if x["type"] == "tool_result"]
        if [x["type"] == "tool_result" for x in b[:len(got)]] != [True] * len(got):
            l.append("results have to come first")
        if sorted(got) != sorted(open_ids):
            l.append(f"commands {open_ids} and results {got}")
        open_ids = [x["id"] for x in b if x["type"] == "tool_use"]
        for x in b:
            if x["type"] == "text" and not x["text"].strip():
                l.append("an empty text")
            if x["type"] == "tool_use" and (t["role"] != "assistant" or not re.fullmatch(r"[a-zA-Z0-9_-]+", x["id"]) or not isinstance(x["input"], dict)):
                l.append("a strange command")
            if x["type"] == "image" and (t["role"] != "user" or x["source"]["media_type"] not in ("image/jpeg", "image/png")):
                l.append("a strange picture")
    if json.dumps(r).count('"cache_control"') > 4:
        l.append("more than four marks")
    for t in r.get("tools", []):
        if not re.fullmatch(r"[a-zA-Z0-9_-]{1,128}", t["name"]) or t["input_schema"].get("type") != "object" or re.search(r'"type": "[A-Z]+"', json.dumps(t["input_schema"])):
            l.append(f"tool {t['name']}")
    if "# and his exact words" in json.dumps(r.get("system", ""), ensure_ascii=False):
        l.append("he is asked for a line that he cannot write")
    return l


def as_gemini(r):
    """The same question the other way round, so that both of them can follow one script."""
    names, contents = {}, []
    for t in r["messages"]:
        parts = []
        for x in (t["content"] if isinstance(t["content"], list) else [{"type": "text", "text": t["content"]}]):
            if x["type"] == "text":
                parts.append({"text": x["text"]})
            elif x["type"] == "tool_use":
                names[x["id"]] = x["name"]
                parts.append({"functionCall": {"name": x["name"], "args": x["input"]}, "thoughtSignature": "c2ln"})
            elif x["type"] == "tool_result":
                parts.append({"functionResponse": {"name": names.get(x["tool_use_id"], "?"), "response": {"error" if x.get("is_error") else "result": x["content"]}}})
            elif x["type"] == "image":
                parts.append({"inlineData": {"mimeType": x["source"]["media_type"], "data": x["source"]["data"]}})
        contents.append({"role": "model" if t["role"] == "assistant" else "user", "parts": parts})
    how = r.get("system", "")
    return {"contents": contents, "systemInstruction": {"parts": [{"text": how if isinstance(how, str) else "\n".join(x["text"] for x in how)}]},
            "tools": [{"functionDeclarations": [{"name": t["name"]} for t in r.get("tools", [])]}]}


# The player that YouTube lends to other people's pages, as far as Jarvis talks to it. A "refuses" file: the first song may not be shown there.
PLAYER = """(function(){var refuses=REFUSES,LONG=26;window.YT={Player:function(at,o){var me=this,st=-1,t=0,id='',box=document.getElementById(at),ev=o.events;
box.innerHTML='<div style="position:absolute;inset:0;background:linear-gradient(135deg,#7a1f1f,#1d2433);color:#fff;font:600 19px sans-serif;display:flex;align-items:center;justify-content:center"></div>';
function to(s){st=s;box.firstChild.textContent='stand-in '+id+['',' is over',' plays',' waits',' loads'][s+1]||'';ev.onStateChange({data:s,target:me})}
me.loadVideoById=function(v){id=v;t=0;st=-1;setTimeout(function(){if(id!=v)return;if(refuses){refuses=false;ev.onError({data:150,target:me});return}to(3);setTimeout(function(){if(id==v&&st==3)to(1)},350)},250)};
me.playVideo=function(){if(st==2)to(1)};me.pauseVideo=function(){if(st==1||st==3)to(2)};me.seekTo=function(x){t=x};me.getPlayerState=function(){return st};me.getCurrentTime=function(){return t};me.getDuration=function(){return LONG};
setInterval(function(){if(st==1&&(t+=.25)>=LONG)to(0)},250);setTimeout(function(){ev.onReady({target:me});me.loadVideoById(o.videoId)},200)}};
window.onYouTubeIframeAPIReady&&onYouTubeIframeAPIReady()})()"""


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def reply(self, code, body, kind="application/json"):
        b = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def do_GET(self):
        log("GET", self.path.split("?")[0])
        if self.path.split("?")[0] == "/iframe_api":                      # what a page of others gets from YouTube, and a player that plays nothing but says so
            js = PLAYER.replace("REFUSES", "true" if os.path.exists("refuses") else "false").encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/javascript")
            self.send_header("Content-Length", str(len(js)))
            self.end_headers()
            return self.wfile.write(js)
        if self.headers.get("x-goog-api-key") != "TEST-KEY-0123456789abcdef":
            return self.reply(400, {"error": {"code": 400, "message": "API key not valid. Please pass a valid API key.", "status": "INVALID_ARGUMENT"}})
        g = ["generateContent", "countTokens"]
        self.reply(200, {"models": [
            {"name": "models/gemini-3.8-flash", "supportedGenerationMethods": g}, {"name": "models/gemini-3.6-flash", "supportedGenerationMethods": g}, {"name": "models/gemini-3.5-flash-lite", "supportedGenerationMethods": g},
            {"name": "models/gemini-3.1-flash-lite", "supportedGenerationMethods": g}, {"name": "models/gemini-3.8-flash-tts", "supportedGenerationMethods": g},
            {"name": "models/gemini-transcribe-1", "supportedGenerationMethods": g}, {"name": "models/gemini-3.5-transcribe", "supportedGenerationMethods": g}, {"name": "models/gemini-transcribe-live-1", "supportedGenerationMethods": ["bidiGenerateContent"]},
            {"name": "models/gemini-3.8-live", "supportedGenerationMethods": ["bidiGenerateContent"]}]})

    def do_HEAD(self):
        self.send_response(404)
        self.send_header("Content-Length", "0")
        self.end_headers()

    hits = {}
    seen = 0
    dark = 0

    def write(self, model, raw):
        """gemini-transcribe-1: a recording goes in, words come out."""
        req = json.loads(raw)
        part = req["contents"][0]["parts"][0]["inlineData"]
        b = base64.b64decode(part["data"])
        cfg = req.get("generationConfig", {}).get("audioTranscriptionConfig", {})
        req["contents"][0]["parts"][0]["inlineData"]["data"] = "AAAA"
        REQ.write(json.dumps(req, ensure_ascii=False) + "\n")
        name = which(b)
        words = open("words", encoding="utf8").read().strip() if os.path.exists("words") else SPOKEN.get(name, ("", 0))[0]
        log("PEN", model, part["mimeType"], len(b), "bytes, header", b[:3].hex(), "languages", cfg.get("languageCodes"), "names", ", ".join(cfg.get("customVocabulary", [])), "|", words)
        if part["mimeType"] == "audio/aac":
            open(f"spoken_{int(time.time() * 1000)}.aac", "wb").write(b)
        if os.path.exists("spent"):
            return self.reply(429, {"error": {"code": 429, "message": "You exceeded your current quota", "status": "RESOURCE_EXHAUSTED"}})
        if os.path.exists("pen"):                                        # "gone": this key may not use it; "mute": and nobody else will write either; "new": it does not know the list of names; "lazy": it takes its time
            how = open("pen").read().strip()
            if how in ("gone", "mute"):
                return self.reply(404, {"error": {"code": 404, "message": f"models/{model} is not found for API version v1beta", "status": "NOT_FOUND"}})
            if how == "new" and "customVocabulary" in cfg:
                return self.reply(400, {"error": {"code": 400, "message": "Invalid JSON payload received. Unknown name \"customVocabulary\"", "status": "INVALID_ARGUMENT"}})
            if how == "lazy":
                time.sleep(2.5)
        time.sleep(0.15)
        return self.reply(200, {"candidates": [{"content": {"role": "model", "parts": [{"text": words}] if words else []}, "finishReason": "STOP", "index": 0}], "modelVersion": model})

    known = {}                                                           # what Claude still knows by heart, and since when
    numbers = 0

    def claude(self, raw):
        r = json.loads(raw)
        slim = json.loads(raw)
        for t in slim["messages"]:
            for x in t["content"] if isinstance(t["content"], list) else []:
                if x["type"] == "image":
                    x["source"]["data"] = "AAAA"
        ASKED.write(json.dumps(slim, ensure_ascii=False) + "\n")

        def no(code, kind, message, **more):
            log("CLAUDE", code, kind)
            return self.reply(code, {"type": "error", "error": {"type": kind, "message": message, **more}, "request_id": "req_test"})
        how = open("claude").read().split() if os.path.exists("claude") else []
        if self.headers.get("anthropic-version") != "2026-10-21":
            log("PROBLEM claude: version", self.headers.get("anthropic-version"))
        if self.headers.get("x-api-key") != CLAUDE_KEY or "key" in how:
            return no(401, "authentication_error", "invalid x-api-key")
        wrong = improper(r)
        if wrong:
            log("PROBLEM claude:", "; ".join(wrong))
            return no(400, "invalid_request_error", "; ".join(wrong))
        if "broke" in how:
            return no(400, "invalid_request_error", "Your credit balance is too low to access the Anthropic API. Please go to Plans & Billing to upgrade or purchase credits.")
        if "busy" in how:
            return no(529, "overloaded_error", "Overloaded")
        # what stands before the last mark is remembered for five minutes, and is cheaper the second time
        head = json.dumps([r.get("tools"), [x for x in r["system"] if "cache_control" in x] if isinstance(r.get("system"), list) else None, r["output_config"]], ensure_ascii=False)
        marked = '"cache_control"' in head
        k = hashlib.sha1(head.encode()).hexdigest()
        knew = marked and time.time() - H.known.get(k, 0) < 300
        if marked:
            H.known[k] = time.time()
        long = int(len(head) / 3.6) if marked else 0
        pictures = sum(x["type"] == "image" for t in r["messages"] for x in (t["content"] if isinstance(t["content"], list) else []))
        fresh = int((len(raw) - len(head)) / 3.6) if not pictures else 1500
        last = r["messages"][-1]["content"]
        words = last if isinstance(last, str) else " ".join(x.get("text", "") or f"[{x['type']}]" for x in last)
        log("CLAUDE", r["output_config"]["effort"], "turns", len(r["messages"]), "tools", len(r.get("tools", [])), "bytes", len(raw), "knew" if knew else "new", *(["with a picture"] if pictures else []), "|", re.sub(r"\s+", " ", words)[:90])
        if "slow" in how:
            time.sleep(float(how[how.index("slow") + 1]))
        parts = [say("ready")] if "single word: ready" in words else script(as_gemini(r))
        try:
            self.claude_says(parts, fresh, 0 if knew else long, long if knew else 0, "half" in how)
        except (BrokenPipeError, ConnectionResetError):
            log("CLAUDE HUNG UP")
            self.close_connection = True

    def claude_says(self, parts, fresh, stored, knew, half=False):
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream; charset=utf-8")
        self.send_header("Connection", "close")
        self.end_headers()

        def ev(kind, **d):
            self.wfile.write(f"event: {kind}\ndata: {json.dumps({'type': kind, **d}, ensure_ascii=False)}\n\n".encode())
            self.wfile.flush()
        out = 0
        ev("message_start", message={"id": "msg_test", "type": "message", "role": "assistant", "model": "claude-haiku-5-5", "content": [], "stop_reason": None, "stop_sequence": None,
                                      "usage": {"input_tokens": fresh, "cache_creation_input_tokens": stored, "cache_read_input_tokens": knew, "output_tokens": 1}})
        # it may think for a moment, and nobody here is to hear anything of that
        ev("content_block_start", index=0, content_block={"type": "thinking", "thinking": "", "signature": ""})
        ev("content_block_delta", index=0, delta={"type": "signature_delta", "signature": "EqQBCgIYAhIM"})
        ev("content_block_stop", index=0)
        ev("ping")
        calls = 0
        for i, p in enumerate(parts, 1):
            if "text" in p:
                ev("content_block_start", index=i, content_block={"type": "text", "text": ""})
                t = p["text"]
                for a in range(0, len(t), 9):
                    ev("content_block_delta", index=i, delta={"type": "text_delta", "text": t[a:a + 9]})
                    time.sleep(0.03)
                out += len(t) // 3
            else:
                f = p["functionCall"]
                H.numbers += 1
                calls += 1
                ev("content_block_start", index=i, content_block={"type": "tool_use", "id": f"toolu_test{H.numbers:04d}", "name": f["name"], "input": {}})
                j = json.dumps(f["args"], ensure_ascii=False)
                ev("content_block_delta", index=i, delta={"type": "input_json_delta", "partial_json": ""})
                for a in range(0, len(j), 11):
                    ev("content_block_delta", index=i, delta={"type": "input_json_delta", "partial_json": j[a:a + 11]})
                out += 30 + len(j) // 3
            if half:                                                      # the line breaks in the middle of a sentence
                self.close_connection = True
                return
            ev("content_block_stop", index=i)
        ev("message_delta", delta={"stop_reason": "tool_use" if calls else "end_turn", "stop_sequence": None}, usage={"output_tokens": out})
        ev("message_stop")
        self.close_connection = True

    def do_POST(self):
        raw = self.rfile.read(int(self.headers["Content-Length"]))
        if self.path == "/v1/messages":
            return self.claude(raw)
        m = re.match(r"/v1beta/models/([^:]*transcribe[^:]*):generateContent$", self.path)
        if m:
            return self.write(m.group(1), raw)
        m = re.match(r"/v1beta/models/([^:]+):streamGenerateContent\?alt=sse", self.path)
        if not m:
            return self.reply(404, {"error": {"code": 404, "message": "no such path", "status": "NOT_FOUND"}})
        req = json.loads(raw)
        slim = json.loads(raw)
        for c in slim["contents"]:
            for p in c["parts"]:
                if "inlineData" in p:
                    p["inlineData"]["data"] = "AAAA"
        REQ.write(json.dumps(slim, ensure_ascii=False) + "\n")
        n = H.hits[m.group(1)] = H.hits.get(m.group(1), 0) + 1
        log("POST", m.group(1), "bytes", len(raw), "turns", len(req["contents"]), "tools", len(req.get("tools", [{}])[0].get("functionDeclarations", [])))
        if os.path.exists("spent"):                                      # a day on which every free model has been used up
            return self.reply(429, {"error": {"code": 429, "message": "You exceeded your current quota", "status": "RESOURCE_EXHAUSTED",
                                              "details": [{"@type": "type.googleapis.com/google.rpc.QuotaFailure", "violations": [{"quotaId": "GenerateRequestsPerMinutePerProjectPerModel-FreeTier"}]}]}})
        if m.group(1) == "gemini-3.1-flash-lite" and n == 1:            # the first one is used up: the app must move on by itself
            return self.reply(429, {"error": {"code": 429, "message": "You exceeded your current quota", "status": "RESOURCE_EXHAUSTED",
                                              "details": [{"@type": "type.googleapis.com/google.rpc.QuotaFailure", "violations": [{"quotaId": "GenerateRequestsPerMinutePerProjectPerModel-FreeTier"}]}]}})
        if any("googleSearch" in t for t in req.get("tools", [])):          # not part of the free plan
            return self.reply(429, {"error": {"code": 429, "message": "You exceeded your current quota for Google Search", "status": "RESOURCE_EXHAUSTED"}})
        model = m.group(1)
        if req.get("systemInstruction", {}).get("parts", [{}])[0].get("text", "").startswith("You write down speech"):        # a light model stands in for the one who only writes
            if os.path.exists("pen") and open("pen").read().strip() == "mute":
                return self.reply(503, {"error": {"code": 503, "message": "The model is overloaded. Please try again later.", "status": "UNAVAILABLE"}})
            name = which(base64.b64decode(req["contents"][0]["parts"][1]["inlineData"]["data"]))
            words = open("words", encoding="utf8").read().strip() if os.path.exists("words") else SPOKEN.get(name, ("", 0))[0]
            log("PEN", model, "stands in |", words)
            return self.stream([say(words or "-")], model)
        if os.path.exists("packed") and any("audio/aac" in p.get("inlineData", {}).get("mimeType", "") for c in req.get("contents", []) for p in c.get("parts", [])):
            log("PACKED", model, "refused")
            return self.reply(400, {"error": {"code": 400, "message": "Unsupported MIME type: audio/aac", "status": "INVALID_ARGUMENT"}})
        if os.path.exists("busy") and model in open("busy").read().split():      # the way it looks on the evening when the whole world asks the same model
            log("BUSY", model)
            return self.reply(503, {"error": {"code": 503, "message": "This model is currently experiencing high demand. Spikes in demand are usually temporary. Please try again later.", "status": "UNAVAILABLE"}})
        if os.path.exists("slow"):                                      # "<model> <seconds>", as often as one likes: today everybody wants that one
            how = open("slow").read().split()
            for who, sec in zip(how[::2], how[1::2]):                   # one model, several with a comma between them, or "all"
                if who == "all" or model in who.split(","):
                    log("SLOW", model)
                    time.sleep(float(sec))
                    break
        odd = open("odd").read().split() if os.path.exists("odd") else []
        if odd:                                                         # one answer that nobody can use, of the given kind
            open("odd", "w").write(" ".join(odd[1:]))
            log("ODD", odd[0], "from", model)
            c = {"malformed": {"finishReason": "MALFORMED_FUNCTION_CALL", "index": 0, "finishMessage": "Malformed function call: call:default_api:flashlight{on:"},
                 "empty": {"content": {"role": "model", "parts": [{"text": ""}]}, "finishReason": "STOP", "index": 0},
                 "leak": {"content": {"role": "model", "parts": [{"text": "<call:default_api:flashlight{on:true}>"}]}, "finishReason": "STOP", "index": 0}}[odd[0]]
            return self.reply(200, b"data: " + json.dumps({"candidates": [c], "modelVersion": model}).encode() + b"\r\n\r\n", "text/event-stream")
        for c in req["contents"]:                                       # the real one refuses unknown fields and signatures of other models
            if set(c) - {"role", "parts"}:
                log("PROBLEM unknown field in contents", sorted(set(c) - {"role", "parts"}))
            for p in c["parts"]:
                g = p.get("thoughtSignature")
                if g and g != "skip_thought_signature_validator" and not base64.b64decode(g).decode().endswith("@" + model):
                    log("PROBLEM signature of another model sent to", model, base64.b64decode(g))
        parts = [dict(p, thoughtSignature=base64.b64encode(base64.b64decode(p["thoughtSignature"]) + b"@" + model.encode()).decode()) if "thoughtSignature" in p else p for p in script(req)]
        try:
            self.stream(parts, m.group(1))
        except (BrokenPipeError, ConnectionResetError):                 # he has already had his answer from another model
            log("HUNG UP", model)
            self.close_connection = True

    def stream(self, parts, model):
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Connection", "close")
        self.end_headers()
        for i, p in enumerate(parts):
            ev = {"candidates": [{"content": {"role": "model", "parts": [p]}, "index": 0}], "modelVersion": model}
            if i == len(parts) - 1:
                ev["candidates"][0]["finishReason"] = "STOP"
            self.wfile.write(b"data: " + json.dumps(ev, ensure_ascii=False).encode() + b"\r\n\r\n")
            self.wfile.flush()
            time.sleep(0.12)
        self.close_connection = True


async def live(ws):
    path = ws.request.path if hasattr(ws, "request") else ws.path
    log("LIVE connect", path.split("?")[0])
    setup = json.loads(await ws.recv())
    REQ.write(json.dumps({"live": setup}, ensure_ascii=False) + "\n")
    assert "setup" in setup
    await ws.send(json.dumps({"setupComplete": {}}).encode())
    chunks, voiced, asked, seen = 0, 0, False, 0

    async def speak(text, sec):
        n = int(24000 * sec)
        pcm = b"".join(struct.pack("<h", int(5000 * math.sin(i * 0.05) * (0.5 + 0.5 * math.sin(i * 0.0011)))) for i in range(n))
        for i in range(0, len(pcm), 9600):
            await ws.send(json.dumps({"serverContent": {"modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": base64.b64encode(pcm[i:i + 9600]).decode()}}]}}}).encode())
        await ws.send(json.dumps({"serverContent": {"outputTranscription": {"text": text}}}).encode())
        await ws.send(json.dumps({"serverContent": {"turnComplete": True}}).encode())

    async for m in ws:
        j = json.loads(m)
        if "clientContent" in j:
            await speak("Yes, sir?", 0.8)
        elif "realtimeInput" in j:
            if "video" in j["realtimeInput"]:
                seen += 1
                log("LIVE EYE", seen, size(base64.b64decode(j["realtimeInput"]["video"]["data"])))
                if seen == 3:
                    await speak("A desk, sir.", 0.8)
                    await ws.send(json.dumps({"toolCall": {"functionCalls": [{"id": "f3", "name": "end_conversation", "args": {}}]}}).encode())
                continue
            chunks += 1
            d = base64.b64decode(j["realtimeInput"]["audio"]["data"])
            v = struct.unpack("<%dh" % (len(d) // 2), d)
            if max(map(abs, v)) > 1500:
                voiced += 1
            if voiced > 6 and not asked:
                asked = True
                log("LIVE heard speech after", chunks, "chunks")
                eye = os.path.exists("live_eye")                       # today he wants it to look at something
                await ws.send(json.dumps({"serverContent": {"inputTranscription": {"text": "Какво виждаш?" if eye else "Какво е състоянието?"}}}).encode())
                await ws.send(json.dumps({"toolCall": {"functionCalls": [{"id": "f1", "name": "look_with_camera" if eye else "device_status", "args": {}}]}}).encode())
        elif "toolResponse" in j:
            log("LIVE tool answer", json.dumps(j)[:160])
            if j["toolResponse"]["functionResponses"][0]["name"] == "look_with_camera":
                continue
            await speak("All systems are operational, sir.", 1.2)
            await ws.send(json.dumps({"toolCall": {"functionCalls": [{"id": "f2", "name": "end_conversation", "args": {}}]}}).encode()) if j["toolResponse"]["functionResponses"][0]["name"] == "device_status" else None


async def main():
    import websockets
    srv = ThreadingHTTPServer(("0.0.0.0", 8085), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    async with websockets.serve(live, "0.0.0.0", 8086, max_size=None):
        log("ready")
        while True:
            await asyncio.sleep(1)
            if problems:
                log("PROBLEM", problems.pop())


asyncio.run(main())
