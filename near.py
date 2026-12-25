import urllib.request,urllib.parse,json,time
def get(u,data=None):
    t=time.time()
    try:
        r=urllib.request.Request(u,data=data,headers={"User-Agent":"Jarvis-Android/1.0 (personal assistant)"})
        with urllib.request.urlopen(r,timeout=25) as f: b=f.read(); print("  ok",f.status,len(b),"%.2fs"%(time.time()-t),u[:140]); return b.decode()
    except Exception as e: print("  FAILED",e,"%.2fs"%(time.time()-t),u[:140]); return ""
for tag,q in [("amenity:pharmacy","pharmacy"),("amenity:fuel","fuel"),("amenity:atm","atm"),("amenity:parking","parking"),("amenity:cafe","cafe"),("shop:supermarket","supermarket")]:
    s=get("https://photon.komoot.io/api/?limit=6&lang=en&lat=42.1354&lon=24.7453&location_bias_scale=0.1&osm_tag=%s&q=%s"%(tag,q))
    if s:
        for f in json.loads(s)["features"][:4]: p=f["properties"]; print("     ",tag,p.get("name"),p.get("street"),p.get("city"),f["geometry"]["coordinates"])
    s=get("https://photon.komoot.io/reverse?limit=6&lang=en&lat=42.1354&lon=24.7453&radius=3&osm_tag=%s"%tag)
    if s:
        for f in json.loads(s)["features"][:5]: p=f["properties"]; print("      rev",tag,p.get("name"),p.get("street"),p.get("housenumber"),p.get("city"),f["geometry"]["coordinates"])
q="[out:json][timeout:10];nwr(around:2500,42.1354,24.7453)[amenity=pharmacy];out center 12;"
for h in ["https://overpass.kumi.systems/api/interpreter","https://overpass.private.coffee/api/interpreter","https://maps.mail.ru/osm/tools/overpass/api/interpreter","https://overpass-api.de/api/interpreter"]:
    s=get(h+"?data="+urllib.parse.quote(q)); print("     ",s[:0], len(s) and [e.get("tags",{}).get("name") for e in json.loads(s)["elements"]][:8])
