import json, urllib.request, datetime, sys
day=(datetime.date.today()-datetime.timedelta(1)).strftime('%Y%m%d')
UA="Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"
def ask(url,body=None,head={}):
    r=urllib.request.Request(url,data=None if body is None else json.dumps(body).encode(),headers={"User-Agent":UA,"Content-Type":"application/json",**head})
    try:
        with urllib.request.urlopen(r,timeout=20) as f: return f.status,f.read().decode('utf8','replace')
    except urllib.error.HTTPError as e: return e.code,e.read().decode('utf8','replace')[:300]
    except Exception as e: return 0,repr(e)
def ctx(**k): return {"client":{"clientName":"WEB_REMIX","clientVersion":f"1.{day}.01.00","hl":"en","gl":"BG",**k}}
O={"Origin":"https://music.youtube.com"}
B="https://music.youtube.com/youtubei/v1/"
s,t=ask(B+"search?prettyPrint=false",{"context":ctx(),"query":"Back in Black AC/DC","params":"EgWKAQIIAWoMEA4QChADEAQQCRAF"},O); print("search",s,len(t))
vis=json.loads(t).get("responseContext",{}).get("visitorData","") if s==200 else ""; print("visitor",vis[:12],len(vis))
v="9vWNauaZAgg"
def songs(t):
    n=t.count('"playlistPanelVideoRenderer"'); return n
for nm,b,h in (
    ("as it is",{"videoId":v,"playlistId":"RDAMVM"+v},O),
    ("visitor header",{"videoId":v,"playlistId":"RDAMVM"+v},{**O,"X-Goog-Visitor-Id":vis}),
    ("audio only",{"videoId":v,"playlistId":"RDAMVM"+v,"isAudioOnly":True,"enablePersistentPlaylistPanel":True,"tunerSettingValue":"AUTOMIX_SETTING_NORMAL"},O),
    ("audio only + visitor",{"videoId":v,"playlistId":"RDAMVM"+v,"isAudioOnly":True,"enablePersistentPlaylistPanel":True,"tunerSettingValue":"AUTOMIX_SETTING_NORMAL"},{**O,"X-Goog-Visitor-Id":vis}),
    ("list alone",{"playlistId":"RDCLAK5uy_mfut9V_o1n9nVG_m5yZ3ztCif29AHUffI"},O),
    ("list alone + visitor",{"playlistId":"RDCLAK5uy_mfut9V_o1n9nVG_m5yZ3ztCif29AHUffI"},{**O,"X-Goog-Visitor-Id":vis}),
):
    c=ctx(visitorData=vis) if "visitor" in nm else ctx()
    s,t=ask(B+"next?prettyPrint=false",{"context":c,**b},h); print("next",nm,s,songs(t),t[:160].replace("\n"," ") if s!=200 else "")
s,t=ask(B+"search?prettyPrint=false",{"context":ctx(),"query":"AC/DC","params":"EgWKAQIIAWoMEA4QChADEAQQCRAF"},O); print("search the singer",s,t.count('"musicResponsiveListItemRenderer"'))
for x in ("9vWNauaZAgg","pAgnJDJN4VA","M7lc1UVf-VE","dQw4w9WgXcQ","n4RjJKxsamQ","v2AC41dglnM","kJQP7kiw5Fk"):
    s,t=ask(f"https://www.youtube.com/oembed?url=https://www.youtube.com/watch?v={x}&format=json"); print("oembed",x,s,t[:110].replace("\n"," "))
    s,t=ask(f"https://www.youtube.com/embed/{x}",None,{"Referer":"https://bg.gerdjika.jarvis/","Content-Type":"text/html"}); i=t.find('"playabilityStatus"'); print("   embed page",s,len(t),t[i:i+160] if i>0 else "")
L="RDCLAK5uy_mfut9V_o1n9nVG_m5yZ3ztCif29AHUffI"
for nm,b in (("a list by browse",{"browseId":"VL"+L}),("an open list of somebody",{"browseId":"VLPL4fGSI1pDJn6puJdseH2Rt9sMvt9E2M4i"})):
    s,t=ask(B+"browse?prettyPrint=false",{"context":ctx(),**b},O); print(nm,s,t.count('"musicResponsiveListItemRenderer"'),t.count('"videoId"'),t[:120].replace("\n"," ") if s!=200 else "")
s,t=ask("https://www.youtube.com/youtubei/v1/next?prettyPrint=false",{"context":{"client":{"clientName":"WEB","clientVersion":f"2.{day}.00.00","hl":"en","gl":"BG"}},"videoId":v,"playlistId":"RD"+v},{"Origin":"https://www.youtube.com"}); print("the mix on YouTube",s,t.count('"playlistPanelVideoRenderer"'),t[:120].replace("\n"," ") if s!=200 else "")
