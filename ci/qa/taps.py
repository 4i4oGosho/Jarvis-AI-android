#!/usr/bin/env python3
"""Presses every single thing that can be pressed, page by page, and looks after each touch whether he is still standing.

A button that closes the app is the one mistake no other test notices: they all talk to him, and nobody touches the settings.
Usage: taps.py report.txt PAGE[:seconds] ..., where PAGE is one of his pages; SLATE, PROMPTER, SHELF for the things on set; PANEL, ASSIST for what floats.
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as E

P = 'bg.gerdjika.jarvis'
OUT = open(sys.argv[1], 'a', encoding='utf8')
LAST = ('Спри Джарвис', 'Забрави', 'Изтрий', 'Изчисти')         # these change what the others are pressed on
LONG = ('Изтегли по-естествен',)                                 # a hundred megabytes; the light version's test does it
bad, total = [], 0
mute = []                                                        # pressed, and nothing at all has changed on the screen: as good as broken for whoever presses it
unseen = []                                                      # what this check has not got to: once it was silent about that, and a dead button went out


def adb(*a, wait=40):
    try:
        return subprocess.run(['adb', *a], capture_output=True, timeout=wait).stdout.decode('utf8', 'replace')
    except subprocess.TimeoutExpired:
        return ''


def sh(c, wait=40):
    return adb('shell', c, wait=wait)


def say(s):
    print(s, flush=True)
    OUT.write(s + '\n')
    OUT.flush()


def screen():
    """What can be pressed, from top to bottom: (name, x, y), and all the words there are."""
    for _ in range(3):
        raw = sh('am broadcast -n bg.gerdjika.stub.film/bg.gerdjika.stub.Look >/dev/null 2>&1; cat /data/data/bg.gerdjika.stub.film/files/ui.xml')
        i = raw.find('<?xml')
        if i >= 0:
            break
        time.sleep(1)
    else:
        return [], set()
    try:
        root = E.fromstring(raw[i:raw.rfind('>') + 1])
    except E.ParseError:
        return [], set()
    found, words, rows, dumb = [], set(), [], []
    for n in root.iter('node'):
        if n.get('package') != P:
            continue
        for w in (n.get('text'), n.get('content-desc')):
            if w:
                words.add(w)
        if n.get('clickable') != 'true':
            continue
        a, b, c, d = map(int, re.findall(r'-?\d+', n.get('bounds', '[0,0][0,0]')))
        if c - a < 20 or d - b < 20 or c - a > 1000 and d - b > 1500:
            continue
        x, y = (a + c) // 2, (b + d) // 2
        if not 130 < y < 2290:
            continue
        name = ' | '.join(w for m in n.iter('node') for w in (m.get('text'), m.get('content-desc')) if w)
        kind = n.get('class', '').rsplit('.', 1)[-1]
        if name:
            rows.append((a, b, c, d, name))
        else:
            dumb.append((len(found), a, b, c, d))
        found.append((name or f'[{kind} {(c - a) // 10}x{(d - b) // 10} at {x // 60},{y // 60}]', x, y))
    for i, a, b, c, d in dumb:                                    # a switch has no name of its own: it is called after the row in which it stands
        around = [(r[2] - r[0]) * (r[3] - r[1]) for r in rows if r[0] <= a and r[1] <= b and r[2] >= c and r[3] >= d]
        if around:
            name = next(r[4] for r in rows if (r[2] - r[0]) * (r[3] - r[1]) == min(around) and r[0] <= a and r[1] <= b and r[2] >= c and r[3] >= d)
            found[i] = ('switch: ' + name.split(' | ')[0], found[i][1], found[i][2])
    return found, words


def key(name):
    """The same thing with another number on it is still the same thing. One without a name is known only by its place."""
    return name if name.startswith('[') else re.sub(r'[\d.,:%×]+', '#', name)[:90]


def picture():
    """What there is to be seen below the status bar, point by point."""
    raw = subprocess.run(['adb', 'exec-out', 'screencap'], capture_output=True).stdout
    if len(raw) < 100_000:
        return b''
    w, h = int.from_bytes(raw[:4], 'little'), int.from_bytes(raw[4:8], 'little')
    head = len(raw) - w * h * 4
    return raw[head + w * 4 * 130:]


def fallen():
    return [x for x in adb('logcat', '-b', 'crash', '-d', '-v', 'brief').splitlines() if 'FATAL' in x or P in x or 'Exception' in x]


def go(page):
    if page in ('SLATE', 'SHELF', 'PROMPTER'):
        sh(f"am start -n {P}/.ui.SetActivity --es page {'PROMPTER' if page == 'PROMPTER' else 'SLATE'}")
        time.sleep(2.2)
        if page == 'SHELF':
            for n, x, y in screen()[0]:
                if 'Дублите' in n:
                    sh(f'input tap {x} {y}')
                    time.sleep(1)
    elif page == 'PANEL':                                       # the floating one, above another app
        sh(f"input keyevent 3; am broadcast -a {P}.QA --es do text --es v 'Какво можеш?'")
        time.sleep(3)
    elif page == 'ASSIST':
        sh(f'input keyevent 3; am start -n {P}/.ui.AssistActivity')
        time.sleep(2.5)
    else:
        sh(f'am start -n {P}/.ui.MainActivity --es page {page}')
        time.sleep(2.2)


def down():
    sh('input swipe 540 1750 540 750 420')
    time.sleep(1.1)


def keyboard():
    """Puts it away: over it a swipe writes words instead of moving the page."""
    if 'mInputShown=true' in sh('dumpsys input_method | grep -m1 mInputShown'):
        sh('input keyevent 4')
        time.sleep(.9)


def front():
    m = re.search(r'topResumedActivity=.*?u0 (\S+)', sh('dumpsys activity activities | grep -m1 topResumedActivity'))
    return m.group(1) if m else '?'


def look_for(name):
    """From where we are to the end of the page."""
    before = None
    for _ in range(30):
        items = screen()[0]
        hit = [i for i in items if key(i[0]) == key(name)]
        if hit or before == [i[0] for i in items]:
            return hit
        before = [i[0] for i in items]
        down()
    return []


def last_ones(page, names, doors):
    """What takes things away, when everything else has been pressed: each is looked for from the top of the page, or behind the door where it was found."""
    global total
    for name in names:
        go(page)
        hit = look_for(name)
        door = doors.get(key(name))
        if not hit and door:                                       # a note has to be opened before it can be thrown away
            go(page)
            for n, x, y in look_for(door)[:1]:
                sh(f'input tap {x} {y}')
                time.sleep(2)
                hit = look_for(name)
        if not hit:
            say(f'  !!    not found again: {name[:70]}')
            unseen.append((page, name))
            continue
        sh(f'input tap {hit[0][1]} {hit[0][2]}')
        total += 1
        time.sleep(1.6)
        f = fallen()
        if f:
            bad.append((page, name))
        say(f'  {"FELL" if f else "ok  "}  {name[:90]}')
        for line in f[:14]:
            say('        ' + line[:200])
        back = []
        for _ in range(8 if name.startswith('Спри Джарвис') else 1):          # this phone takes its time to draw it
            back = [i for i in screen()[0] if i[0].startswith('Джарвис е спрян')]
            if back:
                break
            time.sleep(1)
        if name.startswith('Спри Джарвис'):
            say(f'  {"ok  " if back else "!!  "}  and it says so')
            if not back:
                unseen.append((page, 'what the red button has done'))
        for n, x, y in back[:1]:                                   # and there he is again, for the pages that follow
            sh(f'input tap {x} {y}')
            time.sleep(3)


def crawl(page, budget):
    global total
    t0, seen, later, deep, still = time.time(), set(), [], 0, 0
    doors, last = {}, None                                       # behind what each thing has been found for the first time
    adb('logcat', '-b', 'crash', '-c')
    go(page)
    here = front()
    say(f'\n== {page} ({here})')
    with open(sys.argv[1].replace('.txt', f'_{page.lower()}.png'), 'wb') as f:
        f.write(subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True).stdout)
    items, words = screen()
    done = False
    while time.time() - t0 < budget:
        for i in items:
            doors.setdefault(key(i[0]), last)
        todo = [i for i in items if key(i[0]) not in seen]
        if not todo:
            before = [i[0] for i in items]
            down()
            deep += 1
            items, words = screen()
            still = still + 1 if [i[0] for i in items] == before else 0
            if still >= 1 or deep > 40:
                done = True
                break
            continue
        name, x, y = todo[0]
        seen.add(key(name))
        if any(w in name for w in LONG):
            say(f'  -     {name[:70]}')
            continue
        if any(name.startswith(w) or f'| {w}' in name for w in LAST):
            later.append(name)
            continue
        before = picture()
        sh(f'input tap {x} {y}')
        last = name
        total += 1
        time.sleep(1.3)
        if before and before == picture():
            mute.append((page, name))
        keyboard()
        f = fallen()
        if f:
            time.sleep(2)
            f = fallen()
            bad.append((page, name))
            say(f'  FELL  {name[:90]}')
            for line in f[:14]:
                say('        ' + line[:200])
            adb('logcat', '-b', 'crash', '-c')
            time.sleep(4)
        now = front()
        new, w2 = screen() if now == here and not f else ([], set())
        if f or now != here or len(w2 & words) < len(words) * .5:                        # it opened something: back to where we were
            say(f'  ok    {name[:70]}' + ('' if now == here else f'  -> {now.split("/")[-1][:50]}')) if not f else None
            for _ in range(14):                                                        # permissions are asked for one after another
                if front() == here:
                    break
                sh('input keyevent 4')
                time.sleep(.7)
            sh(f"am broadcast -a {P}.QA --es do stop")
            new, w2 = screen() if now != here and not f else ([], set())
            if len(w2 & words) < len(words) * .5:                                      # after a visit elsewhere it is mostly where it was
                go(page)
                for _ in range(deep):
                    down()
                new, w2 = screen()
            items, words = new, w2
        else:
            say(f'  ok    {name[:70]}')
            items, words = new, w2
    if not seen:
        say('  !!    nothing to press here at all')
        unseen.append((page, 'anything at all'))
    if not done and not page in ('PANEL', 'ASSIST'):
        say(f'  !!    the time was up before the end of the page')
        unseen.append((page, 'the end of the page'))
    last_ones(page, later, doors)
    say(f'  : {time.time() - t0:.0f} s')


for p in sys.argv[2:]:
    q, _, secs = p.partition(':')
    crawl(q, int(secs or 420))
say(f'\npressed {total} things, {len(bad)} made him fall' + ''.join(f'\n  {a}: {b[:80]}' for a, b in bad))
if mute:
    say('nothing to be seen after: ' + ''.join(f'\n  {a}: {b[:90]}' for a, b in mute))
if unseen:
    say(f'not reached: ' + ', '.join(f'{a}: {b[:60]}' for a, b in unseen))
sys.exit(1 if bad or unseen else 0)
