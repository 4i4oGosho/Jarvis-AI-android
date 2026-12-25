"""Joins the voice engine to a newer ONNX Runtime than the one it was built with. All it takes from that library is one
function whose interface stays compatible from version to version, but it asks for it together with the exact version
number. This takes the number off. Usage: engine.py libsherpa-onnx-jni.so ..."""
import struct, sys


def free(path, name=b"OrtGetApiBase"):
    b = bytearray(open(path, "rb").read())
    assert b[:5] == b"\x7fELF\x02" and b[5] == 1, "a 64-bit little-endian library is expected"
    off, size, n = struct.unpack_from("<Q", b, 0x28)[0], *struct.unpack_from("<HH", b, 0x3A)
    sec = [dict(zip(("name", "type", "flags", "addr", "off", "size", "link", "info", "align", "each"), struct.unpack_from("<IIQQQQIIQQ", b, off + i * size))) for i in range(n)]
    syms = next(s for s in sec if s["type"] == 11)                   # .dynsym
    text = sec[syms["link"]]
    vers = next(s for s in sec if s["type"] == 0x6FFFFFFF)           # .gnu.version, two bytes for every symbol
    done = 0
    for i in range(syms["size"] // syms["each"]):
        at = text["off"] + struct.unpack_from("<I", b, syms["off"] + i * syms["each"])[0]
        if bytes(b[at:b.index(0, at)]) == name:
            had = struct.unpack_from("<H", b, vers["off"] + i * 2)[0]
            assert had > 1, "nothing to take off"
            struct.pack_into("<H", b, vers["off"] + i * 2, 1)        # "any version"
            done += 1
    assert done == 1, f"{name.decode()} found {done} times"
    open(path, "wb").write(b)
    print("any version of ONNX Runtime will do for", path)


for p in sys.argv[1:]: free(p)
