#!/usr/bin/env python3
"""Where on the screen is it? Reads the screen as uiautomator describes it and prints the middle of the thing that carries the given text."""
import re
import sys
import xml.etree.ElementTree as E

want = sys.argv[1]
raw = sys.stdin.read()
i = raw.find('<?xml')
if i < 0:
    sys.exit(2)
best = None
for n in E.fromstring(raw[i:raw.rfind('>') + 1]).iter('node'):
    t, d = n.get('text', ''), n.get('content-desc', '')
    if want not in t and want not in d and want != n.get('class', ''):
        continue
    a, b, c, e = map(int, re.findall(r'-?\d+', n.get('bounds', '')))
    x, y = (a + c) // 2, (b + e) // 2
    if not 130 < y < 2290 or c - a < 8 or e - b < 8:
        continue
    exact = 0 if want in (t, d) else 1
    if best is None or exact < best[0]:
        best = (exact, x, y)
if best is None:
    sys.exit(1)
print(best[1], best[2])
