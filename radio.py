import json, urllib.request, datetime
day=(datetime.date.today()-datetime.timedelta(1)).strftime("%Y%m%d")
def post(path, extra):
    b=dict(extra, context={"client":{"clientName":"WEB_REMIX","clientVersion":f"1.{day}.01.00","hl":"en","gl":"BG"}})
    r=urllib.request.Request(f"https://music.youtube.com/youtubei/v1/{path}?prettyPrint=false", json.dumps(b).encode(), {"Content-Type":"application/json","Origin":"https://music.youtube.com","User-Agent":"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/140.0.0.0 Mobile Safari/537.36"})
    return json.load(urllib.request.urlopen(r, timeout=20))
def dig(o,k):
    if isinstance(o,dict):
        for a,b in o.items():
            if a==k: yield b
            else: yield from dig(b,k)
    elif isinstance(o,list):
        for x in o: yield from dig(x,k)
def runs(t): return "".join(r["text"] for r in t.get("runs",[]))
for v,l in [("9vWNauaZAgg","RDAMVM9vWNauaZAgg"),("","RDTMAK5uy_kset8DisdE7LSD4TNjEVvrKRTmG7a56sY")]:
    e={"playlistId":l}
    if v: e["videoId"]=v
    try:
        j=post("next",e); t=[runs(x["title"])+" - "+runs(x["longBylineText"]).split(" •")[0] for x in dig(j,"playlistPanelVideoRenderer")]
        print("RADIO", l, len(t), t[:8])
    except Exception as x: print("RADIO", l, "failed", x)
