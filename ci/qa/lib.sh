# Shared by every part of the virtual phone test.
P=bg.gerdjika.jarvis
OUT=qa-out; mkdir -p $OUT
A=adb
N=0
FAIL=0
KEY=TEST-KEY-0123456789abcdef

shot() { N=$((N+1)); $A exec-out screencap -p > "$OUT/${PART}_$(printf %02d $N)_$1.png"; }
qa() { $A shell am broadcast -a $P.QA --es do "$1" --es v "'${2:-}'" >/dev/null; }
logs() { $A logcat -d -s Jarvis:V 2>/dev/null; }
clear() { $A logcat -c; }
waitlog() { # text seconds
  local end=$(( $(date +%s) + $2 ))
  while [ $(date +%s) -le $end ]; do if logs | grep -qF -- "$1"; then return 0; fi; sleep 0.4; done; return 1; }
check() { # name result
  if [ "$2" = 0 ]; then echo "PASS  $1" | tee -a $OUT/results.txt; else echo "FAIL  $1" | tee -a $OUT/results.txt; FAIL=$((FAIL+1)); logs | tail -12 | cut -c1-240 | sed 's/^/      /' | tee -a $OUT/fails.txt; fi; }
front() { $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | tee -a $OUT/fails.txt; }
begin() { echo "=== $1" | tee -a $OUT/fails.txt; }

server() {
  pip install -q websockets 2>/dev/null || pip install -q --break-system-packages websockets
  ( cd $OUT && python3 ../ci/qa/server.py > server.out 2>&1 & )
}

phone() {
  $A wait-for-device
  $A shell settings put global window_animation_scale 1
  $A shell svc power stayon true
  $A shell settings put system screen_off_timeout 600000
  $A shell settings put secure anr_show_background 0
  $A shell settings put global hide_error_dialogs 1
  $A root >/dev/null 2>&1; sleep 2; $A wait-for-device
  $A logcat -G 16M
  ( $A logcat -v threadtime -b main,system,crash > $OUT/logcat.txt 2>/dev/null & )
  $A install -r -g out/qa.apk >/dev/null; check "installs" $?
}

rights() { # what the owner gives by hand
  $A shell appops set $P SYSTEM_ALERT_WINDOW allow
  $A shell appops set $P WRITE_SETTINGS allow
  $A shell cmd notification allow_dnd $P
  $A shell cmd notification allow_listener $P/$P.service.JarvisNotifications
  $A shell settings put secure enabled_accessibility_services $P/$P.service.JarvisAccessibility
  $A shell settings put secure accessibility_enabled 1
  $A shell dumpsys deviceidle whitelist +$P >/dev/null
  $A shell cmd role add-role-holder android.app.role.ASSISTANT $P 0; sleep 3
}

seed() { # settings of somebody who has finished the first setup
  $A shell "mkdir -p /data/data/$P/shared_prefs; echo '<?xml version=\"1.0\" encoding=\"utf-8\"?><map><boolean name=\"setupSeen\" value=\"true\" /><string name=\"qaBase\">http://10.0.2.2:8085</string><string name=\"homeTown\">Plovdiv</string></map>' > /data/data/$P/shared_prefs/jarvis.xml; chown -R \$(stat -c %u:%g /data/data/$P) /data/data/$P/shared_prefs; restorecon -R /data/data/$P/shared_prefs"
}

open_app() { $A shell am start -W -n $P/.ui.MainActivity "$@" | grep TotalTime; }

ready() { # the app with everything given, a key and the voice loaded
  $A shell am force-stop $P; seed
  $A shell settings put secure enabled_accessibility_services $P/$P.service.JarvisAccessibility
  open_app; sleep 2
  qa key $KEY; [ "${1:-}" = calm ] && qa calm 1
  waitlog "loaded in" 60; check "offline British voice loads" $?
  sleep 4
}

finish() {
  $A shell cat /data/data/$P/files/jarvis.log > $OUT/${PART}_jarvis.log 2>/dev/null
  $A shell dumpsys activity exit-info $P > $OUT/${PART}_exits.txt 2>/dev/null
  for t in $($A shell ls /data/anr 2>/dev/null | tr -d '\r' | head -4); do $A shell cat /data/anr/$t | grep -B2 -A60 "$P" | head -400 > $OUT/${PART}_$t.txt; done
  mv $OUT/logcat.txt $OUT/${PART}_logcat.txt; grep -E " Jarvis  :|FATAL|AndroidRuntime|DEBUG   :|ANR in" $OUT/${PART}_logcat.txt > $OUT/${PART}_app.txt; gzip -f $OUT/${PART}_logcat.txt
  mv $OUT/server.log $OUT/${PART}_server.log 2>/dev/null; mv $OUT/requests.jsonl $OUT/${PART}_requests.jsonl 2>/dev/null; rm -f $OUT/clip_*.wav
  local c=$(grep -cE "FATAL EXCEPTION|Fatal signal" $OUT/${PART}_app.txt)
  [ "$c" = 0 ]; check "no crash in the whole part ($c)" $?
  ! grep -q "ANR in $P" $OUT/${PART}_app.txt; check "never froze" $?
  grep -A 22 -E "FATAL EXCEPTION" $OUT/${PART}_app.txt | head -60
  grep PROBLEM $OUT/${PART}_server.log
  echo; cat $OUT/results.txt; echo "failed: $FAIL"
  mv $OUT/results.txt $OUT/${PART}_results.txt; mv $OUT/fails.txt $OUT/${PART}_fails.txt
}
