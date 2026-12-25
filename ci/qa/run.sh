#!/usr/bin/env bash
# Drives the app on a real (virtual) Android phone and photographs every step.
set -u
P=bg.gerdjika.jarvis
OUT=qa-out; mkdir -p $OUT
A=adb
N=0
FAIL=0
shot() { N=$((N+1)); $A exec-out screencap -p > "$OUT/$(printf %02d $N)_$1.png"; }
qa() { $A shell am broadcast -a bg.gerdjika.jarvis.QA --es do "$1" --es v "'${2:-}'" >/dev/null; }
logs() { $A logcat -d -s Jarvis:V 2>/dev/null; }
waitlog() { # text seconds
  for _ in $(seq 1 $(( $2 * 2 ))); do if logs | grep -qF -- "$1"; then return 0; fi; sleep 0.5; done; return 1; }
clear() { $A logcat -c; }
check() { # name condition-result
  if [ "$2" = 0 ]; then echo "PASS  $1" | tee -a $OUT/results.txt; else echo "FAIL  $1" | tee -a $OUT/results.txt; FAIL=$((FAIL+1)); fi; }
front() { $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity'; }

pip install -q websockets 2>/dev/null || pip install -q --break-system-packages websockets
( cd $OUT && python3 ../ci/qa/server.py > server.out 2>&1 & )
$A wait-for-device
$A shell settings put global window_animation_scale 1
$A shell svc power stayon true
$A shell settings put system screen_off_timeout 600000
$A root >/dev/null 2>&1; sleep 2; $A wait-for-device
$A install -r -g out/qa.apk; check "installs" $?

echo "=== first start"
clear
$A shell am start -W -n $P/.ui.MainActivity | grep -E 'TotalTime|Status'
sleep 9; shot setup
logs | grep -E 'CRASH|W/Jarvis|W Jarvis' | head -20
! logs | grep -q CRASH; check "opens without crashing" $?
! logs | grep -q "renderer stopped"; check "3D orb draws" $?

echo "=== permissions the owner would give by hand"
$A shell appops set $P SYSTEM_ALERT_WINDOW allow
$A shell appops set $P WRITE_SETTINGS allow
$A shell cmd notification set_dnd off; $A shell cmd notification allow_dnd $P
$A shell cmd notification allow_listener $P/$P.service.JarvisNotifications
$A shell settings put secure enabled_accessibility_services $P/$P.service.JarvisAccessibility
$A shell settings put secure accessibility_enabled 1
$A shell dumpsys deviceidle whitelist +$P >/dev/null
$A shell cmd role add-role-holder android.app.role.ASSISTANT $P 0; sleep 3
$A shell settings get secure voice_interaction_service
waitlog "ready as the default assistant" 10; check "becomes the default assistant" $?
waitlog "hands: connected" 10; check "screen control connects" $?
waitlog "notes: connected" 10; check "notification access connects" $?
sleep 1; shot setup_done
$A shell input swipe 540 1900 540 500 300; sleep 1; shot setup_scrolled

echo "=== home"
qa base http://10.0.2.2:8085; qa key TEST-KEY-0123456789abcdef; sleep 1
$A shell am force-stop $P; sleep 1
$A shell run-as $P true 2>/dev/null
$A shell "echo '<?xml version=\"1.0\" encoding=\"utf-8\"?><map><boolean name=\"setupSeen\" value=\"true\" /><string name=\"qaBase\">http://10.0.2.2:8085</string><string name=\"homeTown\">Plovdiv</string></map>' > /data/data/$P/shared_prefs/jarvis.xml; chown \$(stat -c %u:%g /data/data/$P) /data/data/$P/shared_prefs/jarvis.xml; restorecon /data/data/$P/shared_prefs/jarvis.xml"
$A shell settings put secure enabled_accessibility_services $P/$P.service.JarvisAccessibility
clear
$A shell am start -W -n $P/.ui.MainActivity | grep TotalTime
sleep 3; shot home_boot
waitlog "loaded in" 60; check "offline British voice loads" $?
logs | grep -E "voice:" | head -5
sleep 6; shot home

echo "=== typed commands"
clear; qa text "Какво можеш?"; sleep 2; shot thinking_or_speaking
waitlog "said 429" 10; check "moves to the next model when one is used up" $?
waitlog "ms of speech" 20; check "speaks the answer" $?
sleep 4; shot answer
clear; qa text "Покажи ми екрана"; waitlog "tool: read_screen" 15; check "reads the screen" $?
sleep 5

echo "=== works above other apps"
$A shell am start -a android.settings.SETTINGS >/dev/null; sleep 4
clear; qa text "Какво има на екрана?"; sleep 2; shot overlay_busy
waitlog "tool: tap ok" 25; check "finds and taps an item in Settings" $?
sleep 5; shot overlay_after_tap; front
clear; qa text "Изтрий това"; waitlog "tool: tap" 15; sleep 3; shot after_risky
$A shell am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null; sleep 2
clear; qa text "Какво можеш?"; sleep 5; shot overlay_home; qa stop; sleep 2

echo "=== the name"
for f in ci/qa/*.wav; do $A push "$f" /sdcard/Android/data/$P/files/ >/dev/null; done
$A shell am start -n $P/.ui.MainActivity >/dev/null; sleep 5
clear; qa hear quiet.wav; sleep 3; qa hear jarvis1.wav; waitlog "wake: heard" 12; check "wakes up when called" $?
sleep 1; shot listening
logs | grep -E 'wake:|voice:' | tail -4
sleep 2; qa hear open_settings.wav; waitlog "tool: open_app ok" 25; check "spoken command opens Settings" $?
sleep 4; shot opened_settings; front
sleep 6; clear
echo "--- not fooled by ordinary speech"
qa hear speech.wav; sleep 24; ! logs | grep -q "wake: heard"; check "ordinary speech does not wake him" $?
clear
echo "--- one breath: name and command together, screen off and locked"
$A shell locksettings set-pin 1234 >/dev/null 2>&1; $A shell input keyevent 26; sleep 3
qa hear one_breath.wav; waitlog "wake: heard" 15; check "wakes up on a locked phone" $?
sleep 2; shot locked
$A shell dumpsys power | grep -m1 -E 'mWakefulness='
waitlog "tool: weather" 25; check "answers a one-breath question without greeting" $?
sleep 9; shot locked_answer
$A shell input keyevent 82; $A shell input text 1234; $A shell input keyevent 66; sleep 1; $A shell locksettings clear --old 1234 >/dev/null 2>&1; sleep 2

echo "=== calls need a yes"
$A shell content insert --uri content://com.android.contacts/raw_contacts --bind account_type:n: --bind account_name:n: >/dev/null
RID=$($A shell content query --uri content://com.android.contacts/raw_contacts --projection _id | tail -1 | sed 's/.*_id=//' | tr -d '\r')
$A shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$RID --bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:'"Мария Иванова"' >/dev/null
$A shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$RID --bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:0888123456 --bind data2:i:2 >/dev/null
$A shell am start -n $P/.ui.MainActivity >/dev/null; sleep 3
clear; qa talk; sleep 2; qa hear call_maria.wav; waitlog "guard: waiting for his yes" 25; check "asks before calling" $?
sleep 2; shot confirm
sleep 4; qa hear no.wav; waitlog "tool: confirm ok" 25; check "takes no for an answer" $?
sleep 3; ! $A shell dumpsys telecom | grep -q "0888123456.*ACTIVE"; check "no call was made" $?; shot after_no

echo "=== reminder"
clear; qa text "Напомни ми след минута да пия вода"; waitlog "tool: set_reminder ok" 15; check "sets a reminder" $?
waitlog "remind: reminder due" 95; check "the reminder goes off on time" $?
sleep 3; shot reminder; sleep 6

echo "=== live conversation"
clear; qa live 1; qa talk; waitlog "live: connecting" 10; check "live mode connects" $?
sleep 4; qa hear open_settings.wav; waitlog "tool: device_status ok" 20; check "live mode uses the tools" $?
sleep 2; shot live; sleep 8; qa live 0; qa stop

echo "=== no key, no network brain"
$A shell am start -n $P/.ui.MainActivity >/dev/null; sleep 1
clear; qa key ""; sleep 1; qa text "Колко е часът?"; waitlog "ms of speech" 15; check "basic commands work without a key" $?
sleep 3; shot no_key
qa text "Настрой аларма за 7:30"; waitlog "tool: set_alarm" 15; check "offline alarm command" $?; sleep 4; shot offline_alarm
qa key TEST-KEY-0123456789abcdef

echo "=== other screens"
$A shell am force-stop $P; $A shell settings put secure enabled_accessibility_services $P/$P.service.JarvisAccessibility
$A shell am start -n $P/.ui.MainActivity --es page SETTINGS >/dev/null; sleep 5; shot settings1
for i in 2 3 4 5; do $A shell input swipe 540 1900 540 420 350; sleep 1.2; shot settings$i; done
$A shell am force-stop $P; $A shell am start -n $P/.ui.MainActivity --es page TEACH >/dev/null; sleep 6
for k in 1 2 3 4 5; do qa hear jarvis1.wav; sleep 3.2; done; sleep 2; shot teach
logs | grep "teach:" | tail -2

echo "=== cost of listening"
$A shell am force-stop $P; $A shell settings put secure enabled_accessibility_services $P/$P.service.JarvisAccessibility
$A shell am start -n $P/.ui.MainActivity >/dev/null; sleep 8; $A shell input keyevent 3; sleep 12
$A shell top -b -n 3 -d 4 -p $($A shell pidof $P) | grep -E "$P|%cpu" | tee $OUT/top.txt
$A shell dumpsys meminfo $P | grep -E 'TOTAL PSS|Graphics|Native Heap' | tee $OUT/mem.txt

echo "=== after a reboot"
$A reboot; $A wait-for-device; until [ "$($A shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do sleep 2; done; sleep 35
logs | grep -E 'boot:|assist:|mic:|service:' | tail -8
logs | grep -q "mic: open"; check "listens again by itself after a restart" $?
$A shell dumpsys activity services $P | grep -E 'isForeground|foregroundServiceType' | head -4

$A logcat -d > $OUT/logcat.txt 2>/dev/null
$A shell run-as $P cat files/jarvis.log > $OUT/jarvis.log 2>/dev/null || $A shell cat /data/data/$P/files/jarvis.log > $OUT/jarvis.log
grep -c CRASH $OUT/jarvis.log; grep -A 14 CRASH $OUT/jarvis.log | head -60
echo; cat $OUT/results.txt; echo "failed: $FAIL"
grep PROBLEM $OUT/server.log
exit 0
