import json,re,sys,time,urllib.request,urllib.parse,gzip,datetime
UA="Mozilla/5.0 (Linux; Android 14; SM-S921B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"
def req(u,body=None,h={}):
    t=time.time()
    r=urllib.request.Request(u,data=json.dumps(body).encode() if body is not None else None,headers={"User-Agent":UA,"Accept-Encoding":"gzip","Content-Type":"application/json",**h})
    try:
        with urllib.request.urlopen(r,timeout=20) as f:
            b=f.read(); n=len(b)
            if f.headers.get("Content-Encoding")=="gzip": b=gzip.decompress(b)
            print("  ",f.status,n,"->",len(b),"bytes","%.2fs"%(time.time()-t),u[:110]); return b.decode("utf8","replace")
    except Exception as e:
        print("   FAILED",e,getattr(e,"read",lambda:b"")()[:300],u[:110]); return ""
def walk(o,key):
    if isinstance(o,dict):
        for k,v in o.items():
            if k==key: yield v
            else: yield from walk(v,key)
    elif isinstance(o,list):
        for v in o: yield from walk(v,key)
day=(datetime.date.today()-datetime.timedelta(days=1)).strftime("%Y%m%d")
F={"songs":"EgWKAQIIAWoMEA4QChADEAQQCRAF","videos":"EgWKAQIQAWoMEA4QChADEAQQCRAF","albums":"EgWKAQIYAWoMEA4QChADEAQQCRAF","artists":"EgWKAQIgAWoMEA4QChADEAQQCRAF","featured":"EgeKAQQoADgBagwQDhAKEAMQBBAJEAU%3D","community":"EgeKAQQoAEABagwQDhAKEAMQBBAJEAU%3D","all":None}
def ytm(q,f,show=3):
    b={"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1."+day+".01.00","hl":"en","gl":"BG"}},"query":q}
    if F[f]: b["params"]=F[f]
    s=req("https://music.youtube.com/youtubei/v1/search?prettyPrint=false",b,{"Origin":"https://music.youtube.com","Referer":"https://music.youtube.com/"})
    if not s: return None
    j=json.loads(s); first=None
    for i,r in enumerate(walk(j,"musicResponsiveListItemRenderer")):
        cols=[" ".join(x.get("text","") for x in c["musicResponsiveListItemFlexColumnRenderer"]["text"].get("runs",[])) for c in r.get("flexColumns",[])]
        we=[w.get("videoId") for w in walk(r.get("overlay",{}),"watchEndpoint")]; wp=[w for w in walk(r.get("overlay",{}),"watchPlaylistEndpoint")]; nav=[b.get("browseId") for b in walk(r.get("navigationEndpoint",{}),"browseEndpoint")]
        if i<show: print("     ",f,cols,we[:1],wp[:1],nav[:1])
        if first is None: first=(we[:1],wp[:1],nav[:1],r)
    c=list(walk(j,"musicCardShelfRenderer"))
    if c: print("      CARD",json.dumps(c[0])[:900])
    return first
for q in ["Back in Black AC/DC","ейси диси бек ин блек","Лили Иванова Ветрове","bohemian rhapsody","AC/DC"]:
    print("==",q); x=ytm(q,"songs")
print("== first item raw"); x=ytm("Back in Black AC/DC","songs",0); print(json.dumps(x[3])[:3500] if x else "")
for q,f in [("Back in Black","albums"),("AC/DC","artists"),("workout rock","featured"),("workout rock","community"),("deep focus study","featured"),("AC/DC Back in Black","all"),("bohemian rhapsody live aid","videos")]:
    print("==",f,q); x=ytm(q,f)
    if f in("albums","featured") and x and x[1]:
        pid=x[1][0]["playlistId"]
        s=req("https://music.youtube.com/youtubei/v1/next?prettyPrint=false",{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1."+day+".01.00","hl":"en","gl":"BG"}},"playlistId":pid},{"Origin":"https://music.youtube.com"})
        if s:
            v=[(p.get("videoId"),p["title"]["runs"][0]["text"]) for p in walk(json.loads(s),"playlistPanelVideoRenderer")]
            print("      queue",len(v),v[:3])
def yt(q):
    s=req("https://www.youtube.com/youtubei/v1/search?prettyPrint=false",{"context":{"client":{"clientName":"WEB","clientVersion":"2."+day+".00.00","hl":"en","gl":"BG"}},"query":q,"params":"EgIQAQ%3D%3D"},{"Origin":"https://www.youtube.com"})
    if s:
        for i,r in enumerate(walk(json.loads(s),"videoRenderer")):
            if i<3: print("     ",r["videoId"],r["title"]["runs"][0]["text"][:60],"|",r.get("ownerText",{}).get("runs",[{}])[0].get("text"),"|",r.get("lengthText",{}).get("simpleText"),"|",r.get("viewCountText",{}).get("simpleText"))
for q in ["AC/DC Back in Black official video","sony zv-e10 ii cinematic settings"]: print("== youtube",q); yt(q)
h=req("https://www.youtube.com/results?search_query="+urllib.parse.quote("AC/DC Back in Black"),None,{"Cookie":"SOCS=CAI"})
print("   page ids",re.findall(r'"videoRenderer":\{"videoId":"([\w-]{11})"',h)[:4])
h=req("https://m.youtube.com/results?search_query="+urllib.parse.quote("AC/DC Back in Black"))
print("   mobile page ids",list(dict.fromkeys(re.findall(r'videoId\\?x?2?2?"?:?\\?x?2?2?"?([\w-]{11})',h)))[:4])
for u in ["https://api.song.link/v1-alpha.1/links?userCountry=BG&url="+urllib.parse.quote("https://music.youtube.com/watch?v=pAgnJDJN4VA",safe="")]:
    s=req(u)
    if s:
        j=json.loads(s); print("   ",{k:(v.get("nativeAppUriMobile") or v.get("nativeAppUriDesktop") or v.get("url")) for k,v in j.get("linksByPlatform",{}).items() if k in("spotify","youtubeMusic","youtube","deezer","appleMusic")})
s=req("https://itunes.apple.com/search?entity=song&limit=2&term="+urllib.parse.quote("AC/DC Back in Black")); print("   itunes",s[:700].replace("\n"," "))
s=req("https://api.deezer.com/search?limit=2&q="+urllib.parse.quote("AC/DC Back in Black")); print("   deezer",s[:900])
for n,u in {"photon":"https://photon.komoot.io/api/?limit=2&lang=en&lat=42.1354&lon=24.7453&q="+urllib.parse.quote("Старинен Пловдив"),
 "photon2":"https://photon.komoot.io/api/?limit=2&lang=en&q="+urllib.parse.quote("УНСС София"),
 "osrm":"https://router.project-osrm.org/route/v1/driving/24.7453,42.1354;27.4626,42.5048?overview=false",
 "overpass":"https://overpass-api.de/api/interpreter?data="+urllib.parse.quote("[out:json][timeout:10];nwr(around:2500,42.1354,24.7453)[amenity=pharmacy];out center 6;"),
 "nominatim":"https://nominatim.openstreetmap.org/search?format=jsonv2&limit=2&q="+urllib.parse.quote("бул. България 100, Пловдив"),
 "releases":"https://api.github.com/repos/4i4oGosho/Jarvis-AI-android/releases/latest",
 "gnews":"https://news.google.com/rss?hl=bg&gl=BG&ceid=BG:bg",
 "ddg":"https://html.duckduckgo.com/html/?q="+urllib.parse.quote("цена дизел Пловдив"),
 "ddglite":"https://lite.duckduckgo.com/lite/?q="+urllib.parse.quote("diesel price Bulgaria today"),
 "bing":"https://www.bing.com/search?format=rss&q="+urllib.parse.quote("diesel price Bulgaria today"),
 "meteo":"https://api.open-meteo.com/v1/forecast?latitude=42.13&longitude=24.74&current=temperature_2m&timezone=auto"}.items():
    s=req(u,None,{"User-Agent":"Jarvis-Android/1.0 (personal assistant)"}); print("  #",n,re.sub(r"\s+"," ",s)[:700])
