#!/usr/bin/env bash
T=$1; O=out; mkdir -p $O
adb wait-for-device; sleep 25
adb shell pm list packages -f | sed 's/^package://' | sort > $O/$T-packages.txt
grep -i -E "youtube|music|spotify|chrome|quicksearch|apps.maps|photos|gm$" $O/$T-packages.txt
for p in com.google.android.youtube com.google.android.apps.youtube.music; do adb shell dumpsys package $p | grep -E "versionName|enabled=" | head -3; done
shot() { adb exec-out screencap -p > $O/$T-$1.png; }
media() { adb shell dumpsys media_session | grep -E "package=|state=PlaybackState|description=|active=" | head -24 > $O/$T-$1.txt; cat $O/$T-$1.txt; }
adb shell settings put global window_animation_scale 0
try() { # name url package
  echo "=== $1"; adb shell am start -W -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d "'$2'" $3 2>&1 | tail -4
  sleep 14; shot $1-14s; media $1-14s; sleep 14; shot $1-28s; media $1-28s; adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml > $O/$T-$1.xml; adb shell input keyevent HOME; sleep 2; }
try music "https://music.youtube.com/watch?v=9vWNauaZAgg" com.google.android.apps.youtube.music
try music2 "https://music.youtube.com/watch?v=9vWNauaZAgg" com.google.android.apps.youtube.music
try video "https://www.youtube.com/watch?v=pAgnJDJN4VA" com.google.android.youtube
try video2 "vnd.youtube:pAgnJDJN4VA" com.google.android.youtube
echo "=== play from search"
adb shell am start -W -a android.media.action.MEDIA_PLAY_FROM_SEARCH --es query "'Back in Black AC/DC'" -p com.google.android.apps.youtube.music | tail -4; sleep 20; shot search; media search
adb shell cmd package query-activities --brief -a android.media.action.MEDIA_PLAY_FROM_SEARCH | tee $O/$T-handlers.txt
adb shell cmd package query-services --brief -a android.media.browse.MediaBrowserService | tee $O/$T-browsers.txt
true
