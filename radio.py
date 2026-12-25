import json, urllib.request, time
UA={"User-Agent":"Jarvis-Android/1.0 (personal assistant)"}
def get(u,t=12):
    s=time.time(); r=urllib.request.urlopen(urllib.request.Request(u,headers=UA),timeout=t).read(); return r, round(time.time()-s,2)
for h in ["de1","de2","fi1","at1","nl1","fr1","all"]:
    try:
        r,t=get(f"https://{h}.api.radio-browser.info/json/stats"); print("RADIO",h,t,json.loads(r).get("stations"))
    except Exception as e: print("RADIO",h,"failed",str(e)[:90])
for h in ["de1","de2","fi1","at1","all"]:
    try:
        r,t=get(f"https://{h}.api.radio-browser.info/json/stations/bycountrycodeexact/BG?hidebroken=true&order=clickcount&reverse=true&limit=300")
        l=json.loads(r); print("RADIO list",h,t,len(l))
        for s in l[:45]: print("RADIO st",s["name"].strip()[:40],"|",s["codec"],s["bitrate"],"|",s["url_resolved"][:90],"|",s["lastcheckok"],s["hls"])
        break
    except Exception as e: print("RADIO list",h,"failed",str(e)[:90])
