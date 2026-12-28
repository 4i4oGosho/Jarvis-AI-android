# Shared by every part of the virtual phone test.
P=bg.gerdjika.jarvis
OUT=qa-out; mkdir -p $OUT
A="timeout 150 adb"                                                   # a phone that has died does not hang up, it just never answers
N=0
FAIL=0
KEY=TEST-KEY-0123456789abcdef

shot() { tidy; N=$((N+1)); $A exec-out screencap -p > "$OUT/${PART}_$(printf %02d $N)_$1.png"; }
qa() { $A shell am broadcast -a $P.QA --es do "$1" --es v "'${2:-}'" >/dev/null; }
logs() { $A logcat -d -s Jarvis:V 2>/dev/null; }
clear() { $A logcat -c; }
waitlog() { # text seconds
  local end=$(( $(date +%s) + $2 ))
  while [ $(date +%s) -le $end ]; do if logs | grep -qF -- "$1"; then return 0; fi; sleep 0.4; done; return 1; }
check() { # name result
  if [ "$2" = 0 ]; then echo "PASS  $1" | tee -a $OUT/results.txt; else echo "FAIL  $1" | tee -a $OUT/results.txt; FAIL=$((FAIL+1)); logs | tail -12 | cut -c1-240 | sed 's/^/      /' | tee -a $OUT/fails.txt; still_there; fi; }
DEAD=0
still_there() { # when the virtual phone itself has fallen over there is nothing left to wait for
  [ $DEAD = 1 ] && return 0
  local n; for n in 1 2 3; do [ "$(timeout 20 adb get-state 2>/dev/null | tr -d '\r')" = device ] && return 0; sleep 4; done
  DEAD=1; echo "FAIL  the virtual phone itself has died" | tee -a $OUT/results.txt; FAIL=$((FAIL+1)); finish; exit 1; }
EYES=bg.gerdjika.stub.film/bg.gerdjika.stub.Eyes
eyes_on() { # a stand-in that tells what is on the screen
  $A shell pm path bg.gerdjika.stub.film >/dev/null 2>&1 || $A install -r -g out/stub-film.apk >/dev/null
  local had=$($A shell settings get secure enabled_accessibility_services | tr -d '\r'); case "$had" in *Eyes*) ;; null|"") had=$EYES ;; *) had=$had:$EYES ;; esac
  $A shell settings put secure enabled_accessibility_services "$had"; $A shell settings put secure accessibility_enabled 1; sleep 2.5; }
ui() { $A shell am broadcast -n bg.gerdjika.stub.film/bg.gerdjika.stub.Look >/dev/null 2>&1; $A shell cat /data/data/bg.gerdjika.stub.film/files/ui.xml 2>/dev/null; }
tap_text() { # text, screens to scroll: presses whatever carries it, as a finger would
  local b; for _ in $(seq 1 ${2:-26}); do
    b=$(ui | python3 ci/qa/where.py "$1") && { $A shell input tap $b; return 0; }
    $A shell input swipe 540 1700 540 800 450; sleep 1.2
  done; echo "not on the screen: $1"; ui > "$OUT/${PART}_missing_$N.xml"; $A shell dumpsys accessibility | grep -E "Bound services|Enabled services|label=" | head -4 | tee -a $OUT/fails.txt; return 1; }
on_screen() { ui | python3 ci/qa/where.py "$1" >/dev/null; }
notes_of() { $A shell cmd notification list 2>/dev/null | tr -d '\r' | grep "|$P|"; }        # his notifications, as the phone lists them
person() { # name number: one more in the address book
  $A shell content insert --uri content://com.android.contacts/raw_contacts --bind account_type:n: --bind account_name:n: >/dev/null
  local r=$($A shell content query --uri content://com.android.contacts/raw_contacts --projection _id | tail -1 | sed 's/.*_id=//' | tr -d '\r')
  $A shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$r --bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:"\"$1\"" >/dev/null
  $A shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$r --bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:$2 --bind data2:i:2 >/dev/null; }
front() { $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | tee -a $OUT/fails.txt; }
begin() { echo "=== $1" | tee -a $OUT/fails.txt; tidy; }
tidy() { # the slow emulator complains about its own launcher; that window is not ours to photograph
  for _ in 1 2 3; do $A shell dumpsys window windows | grep -q "Application Not Responding" || return 0; $A shell input tap 331 1358; sleep 1.5; done; }

server() {
  pip install -q websockets 2>/dev/null || pip install -q --break-system-packages websockets
  ( cd $OUT && exec python3 ../ci/qa/server.py > server.out 2>&1 < /dev/null ) & SERVER=$!
}
record() { adb logcat -v threadtime -b main,system,crash >> $OUT/logcat.txt 2>/dev/null < /dev/null & RECORDER=$!; }

settle() { # a phone that has just been switched on is busy with itself for a while; nobody's first start should be measured then
  local n calm=0; for _ in $(seq 1 ${1:-45}); do
    n=$($A shell 'read -r x a b c d e f g h < /proc/stat; sleep 1.5; read -r x A B C D E F G H < /proc/stat; echo $(( (D-d)*100/(A+B+C+D+E+F+G-a-b-c-d-e-f-g+1) ))' 2>/dev/null | tr -d '\r')
    [ "${n:-0}" -ge 55 ] 2>/dev/null && { calm=$((calm+1)); [ $calm -ge 2 ] && return 0; } || calm=0
  done; echo "still busy, ${n:-?}% idle"; }

place() { # the phone is in Plovdiv from the first moment on
  ( for _ in $(seq 1 500); do $A emu geo fix 24.7453 42.1354 >/dev/null 2>&1; sleep 3; done ) & GEO=$!; }

phone() {

  $A wait-for-device
  place
  $A shell settings put global window_animation_scale 1
  $A shell svc power stayon true
  $A shell settings put system screen_off_timeout 600000
  $A shell settings put secure anr_show_background 0
  $A shell settings put global hide_error_dialogs 1
  $A root >/dev/null 2>&1; sleep 2; $A wait-for-device
  $A logcat -G 16M
  record
  $A install -r -g out/$([ $PART = lite ] && echo qa-lite || echo qa).apk >/dev/null; check "installs" $?
  settle 45
}

stubs() { # stand-ins for a music player with an account, for Spotify, for YouTube, for the apps in which he writes to people, and for a friend who writes to him
  local f r=0; for f in ytmusic spotify film tube viber insta bank waze; do $A install -r -g out/stub-$f.apk >/dev/null || r=1; done; check "stand-in apps install" $r
  sleep 2; qa stub 1
}
stublog() { $A logcat -d -s Stub:V 2>/dev/null; }
waitstub() { local end=$(( $(date +%s) + $2 )); while [ $(date +%s) -le $end ]; do if stublog | grep -qF -- "$1"; then return 0; fi; sleep 0.4; done; return 1; }
quiet_now() { # nothing is being said and nobody is listening for an answer
  local end=$(( $(date +%s) + ${1:-20} )); while [ $(date +%s) -le $end ]; do qa ping; sleep 0.5; logs | grep "qa: ping" | tail -1 | grep -qE "phase=(IDLE|OFF)" && return 0; done; return 1; }

rights() { # what the owner gives by hand
  $A shell appops set $P SYSTEM_ALERT_WINDOW allow
  $A shell appops set $P WRITE_SETTINGS allow
  $A shell cmd notification allow_dnd $P
  $A shell cmd notification allow_listener $P/$P.service.JarvisNotifications
  hands_on
  $A shell dumpsys deviceidle whitelist +$P >/dev/null
  $A shell cmd role add-role-holder android.app.role.ASSISTANT $P 0; sleep 3
}

reply() { # clip text: answers his question, and says it once more if something else got in between
  local n; for n in 1 2; do
    waitlog "talk: listening" 25; sleep 0.4; qa hear "$1"; waitlog "$2" 14 && return 0
    echo "said twice: $1" | tee -a $OUT/fails.txt; clear
  done; return 1; }

lock() { $A shell locksettings set-pin 1234 >/dev/null 2>&1; $A shell input keyevent 223; sleep ${1:-2}; }
finger() { $A shell input text 1234; $A shell input keyevent 66; }                          # what his finger does on the real phone
unlock() { $A shell input keyevent 224; $A shell input keyevent 82; sleep 1; finger; sleep 1; $A shell locksettings clear --old 1234 >/dev/null 2>&1; sleep 1; $A shell input keyevent 3; sleep 1; }

hands_on() { # a force stop takes this right away, as on a real phone
  $A shell settings put secure enabled_accessibility_services "''"; sleep 0.6
  $A shell settings put secure enabled_accessibility_services $P/$P.service.JarvisAccessibility
  $A shell settings put secure accessibility_enabled 1
}

restart() { # ends the process without taking his rights away; the phone brings him back
  $A shell kill -9 $($A shell pidof $P) 2>/dev/null; sleep 2
}

clips() {
  $A shell mkdir -p /data/data/$P/files
  for f in ci/qa/*.wav; do $A push "$f" /data/data/$P/files/ >/dev/null; done
  $A shell "chown -R \$(stat -c %u:%g /data/data/$P) /data/data/$P/files; restorecon -R /data/data/$P/files"
}

open_app() { $A shell am start -W -n $P/.ui.MainActivity "$@" | grep TotalTime; }

ready() { # everything given, first setup over, a key, the voice loaded
  open_app; waitlog "mic: open" 30
  qa seed http://${HOST:-10.0.2.2}:8085; qa place 42.1354,24.7453; qa key $KEY; [ "${1:-}" = calm ] && qa calm 1 || qa calm 0
  sleep 1; clips; clear; restart; settle 25; open_app              # he comes back by himself first and loads his voice
  waitlog "loaded in" 60; check "offline British voice loads" $?
  [ $PART = lite ] || waitlog "hands: connected" 15 || { hands_on; waitlog "hands: connected" 15; }
  sleep 5
}

finish() {
  $A shell cat /data/data/$P/files/jarvis.log > $OUT/${PART}_jarvis.log 2>/dev/null
  $A shell dumpsys activity exit-info $P > $OUT/${PART}_exits.txt 2>/dev/null
  for t in $($A shell ls /data/anr 2>/dev/null | tr -d '\r' | head -4); do $A shell cat /data/anr/$t | grep -B2 -A60 "$P" | head -400 > $OUT/${PART}_$t.txt; done
  kill $SERVER $RECORDER $GEO 2>/dev/null; sleep 1
  mv $OUT/logcat.txt $OUT/${PART}_logcat.txt; grep -E " Jarvis  :|FATAL|AndroidRuntime|DEBUG   :|ANR in" $OUT/${PART}_logcat.txt > $OUT/${PART}_app.txt; gzip -f $OUT/${PART}_logcat.txt
  mv $OUT/server.log $OUT/${PART}_server.log 2>/dev/null; mv $OUT/requests.jsonl $OUT/${PART}_requests.jsonl 2>/dev/null; rm -f $OUT/clip_*.wav
  [ -s $OUT/claude.jsonl ] && mv $OUT/claude.jsonl $OUT/${PART}_claude.jsonl || rm -f $OUT/claude.jsonl; for f in $OUT/screen_*.jpg; do [ -e "$f" ] && mv "$f" "$OUT/${PART}_${f##*/}"; done
  local c=$(( $(grep -cE "FATAL EXCEPTION|Fatal signal" $OUT/${PART}_app.txt) - $(grep -c "AndroidRuntime.*QA CRASH" $OUT/${PART}_app.txt) ))      # one part falls over on purpose
  [ "$c" = 0 ]; check "no crash in the whole part ($c)" $?
  ! grep -q "ANR in $P" $OUT/${PART}_app.txt; check "never froze" $?
  grep -A 22 -E "FATAL EXCEPTION" $OUT/${PART}_app.txt | head -60
  grep PROBLEM $OUT/${PART}_server.log
  echo; cat $OUT/results.txt; echo "failed: $FAIL"
  mv $OUT/results.txt $OUT/${PART}_results.txt; mv $OUT/fails.txt $OUT/${PART}_fails.txt
}
