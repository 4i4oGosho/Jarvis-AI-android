"""Reads AAC files frame by frame, the way a player does, and says how long they last. Fails if anything is out of place."""
import sys

RATES = [96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350]
bad = len(sys.argv) < 2
for path in sys.argv[1:]:
    b = open(path, "rb").read()
    i = n = 0
    kinds = set()
    while i + 7 <= len(b):
        if b[i] != 0xFF or b[i + 1] & 0xF6 != 0xF0:
            print(path, "broken at byte", i)
            bad = True
            break
        kinds.add((RATES[(b[i + 2] >> 2) & 15], ((b[i + 2] & 1) << 2) | (b[i + 3] >> 6)))
        i += ((b[i + 3] & 3) << 11) | (b[i + 4] << 3) | (b[i + 5] >> 5)
        n += 1
    rate, channels = next(iter(kinds), (1, 0))
    print(path.split("/")[-1], n, "frames,", rate, "Hz,", channels, "channel,", round(n * 1024 / rate, 1), "s,", "ends cleanly" if i == len(b) else "ends in the middle of a frame")
    bad = bad or kinds != {(16000, 1)} or i != len(b) or n < 20
sys.exit(1 if bad else 0)
