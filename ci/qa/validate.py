"""Checks every request the app made during the test against Google's own published description of the API."""
import json, sys, urllib.request, urllib.error

D = json.load(urllib.request.urlopen("https://generativelanguage.googleapis.com/$discovery/rest?version=v1beta"))
S = D["schemas"]
bad = set()


def walk(v, ref, path):
    s = S[ref]
    if s.get("type") != "object" or "properties" not in s:
        return
    for k, x in v.items():
        p = s["properties"].get(k)
        if p is None:
            bad.add(f"{path}.{k}: no such field in {ref}")
            continue
        check(x, p, f"{path}.{k}")


def check(x, p, path):
    if "$ref" in p:
        if not isinstance(x, dict):
            bad.add(f"{path}: expected an object")
        else:
            walk(x, p["$ref"], path)
        return
    t = p.get("type")
    if t == "array":
        if not isinstance(x, list):
            bad.add(f"{path}: expected a list")
        else:
            for i in x:
                check(i, p["items"], path + "[]")
    elif t == "string":
        if not isinstance(x, str):
            bad.add(f"{path}: expected text, got {type(x).__name__}")
        elif "enum" in p and x not in p["enum"]:
            bad.add(f"{path}: {x!r} is not one of {p['enum'][:9]}")
    elif t == "object" and isinstance(x, dict) and "additionalProperties" in p and "$ref" in p["additionalProperties"]:
        for k, i in x.items():
            check(i, p["additionalProperties"], f"{path}.{k}")
    elif t in ("number", "integer") and not isinstance(x, (int, float)):
        bad.add(f"{path}: expected a number")
    elif t == "boolean" and not isinstance(x, bool):
        bad.add(f"{path}: expected true/false")


n = 0
last = None
for line in open(sys.argv[1]):
    r = json.loads(line)
    if "live" in r:
        continue
    n += 1
    last = r
    walk(r, "GenerateContentRequest", "request")
print(f"{n} requests checked against the published schema (revision {D.get('revision')}), {len(bad)} problems")
for b in sorted(bad):
    print("SCHEMA PROBLEM", b)
print("stream method:", D["resources"]["models"]["methods"]["streamGenerateContent"]["path"], "| functionResponse:", list(S["FunctionResponse"]["properties"]))


def real(url, body=None):
    q = urllib.request.Request(url, json.dumps(body).encode() if body else None, {"x-goog-api-key": "AIzaSyDUMMYdummyDUMMYdummyDUMMYdummy0000", "Content-Type": "application/json"})
    try:
        return 200, urllib.request.urlopen(q).read()[:300]
    except urllib.error.HTTPError as e:
        return e.code, e.read()[:420].decode(errors="replace").replace("\n", " ")


# with a made-up key the real server must complain about the key and nothing else
B = "https://generativelanguage.googleapis.com/v1beta/models"
print("REAL models      ", *real(B + "?pageSize=5"))
if last:
    print("REAL ask         ", *real(B + "/gemini-3.5-flash-lite:streamGenerateContent?alt=sse", last))
    broken = dict(last, nonsense=1)
    print("REAL broken field", *real(B + "/gemini-3.5-flash-lite:streamGenerateContent?alt=sse", broken))
