#!/usr/bin/env bash
# Drives the app on a virtual Android phone and photographs every step. Usage: run.sh looks|hands|ear|life|lite
set -u
PART=$1
. ci/qa/lib.sh
server
phone

looks() {
  begin "first start"
  $A shell am start -W -n $P/.ui.MainActivity | grep -E 'TotalTime|Status'
  sleep 8; shot setup
  qa calm 1; sleep 1
  ! logs | grep -q "renderer stopped"; check "3D orb draws" $?
  rights
  $A shell settings get secure voice_interaction_service
  waitlog "ready as the default assistant" 10; check "becomes the default assistant" $?
  waitlog "hands: connected" 10; check "screen control connects" $?
  waitlog "notes: connected" 10; check "notification access connects" $?
  open_app; sleep 3; shot setup_done
  $A shell input swipe 540 1700 540 500 500; sleep 3; shot setup_scrolled
  $A shell input swipe 540 1700 540 500 500; sleep 2; $A shell input swipe 540 1700 540 500 500; sleep 3; shot setup_end

  begin "home"
  ready; shot home

  begin "typed commands"
  clear; qa text "Какво можеш?"; sleep 1.2; shot thinking
  waitlog "said 429" 10; check "moves to the next model when one is used up" $?
  waitlog "ms of speech" 20; check "speaks the answer" $?
  sleep 1; shot speaking; sleep 6
  clear; qa text "Покажи ми екрана"; waitlog "tool: read_screen ok" 20; check "reads the screen" $?
  sleep 8

  begin "no key, no network brain"
  clear; qa key ""; sleep 1; qa text "Колко е часът?"; waitlog "ms of speech" 20; check "basic commands work without a key" $?
  sleep 3; shot no_key; sleep 4
  clear; qa text "Настрой аларма за 7:30"; waitlog "tool: set_alarm ok" 20; check "offline alarm command" $?; sleep 5; shot offline_alarm; sleep 3
  qa key $KEY

  begin "other pages"
  qa calm 1; sleep 1; restart
  open_app --es page SETTINGS; sleep 8; shot settings
  for i in 2 3 4 5 6 7; do $A shell input swipe 540 1800 540 450 500; sleep 2.2; shot settings; done
  restart; clear; open_app --es page TEACH; waitlog "mic: open" 20; sleep 4
  for k in 1 2 3 4 5; do qa hear jarvis1.wav; sleep 3.4; done; sleep 3; shot teach
  logs | grep "teach:" | tail -2
  logs | grep -q "teach: peaks"; check "learns the owner's voice" $?
  restart; open_app; sleep 6; $A shell input tap 916 2170; sleep 3; shot history
  $A shell input keyevent 4; sleep 1; $A shell input tap 164 2170; sleep 3; shot typing
  $A shell input text "hello"; $A shell input keyevent 66; sleep 1; $A shell input tap 974 1420; sleep 4; shot typed
}

hands() {
  open_app; sleep 2; rights; ready calm
  begin "works above other apps"
  $A shell am start -a android.settings.SETTINGS >/dev/null; sleep 5
  clear; qa text "Какво има на екрана?"; sleep 1; shot overlay_busy
  waitlog "tool: tap ok" 30; check "finds and taps an item in Settings" $?
  sleep 1.5; shot overlay_after_tap; front; sleep 6
  clear; qa text "Изтрий това"; waitlog "tool: tap" 15; check "looks for what he was told to press" $?; sleep 3; shot after_risky; sleep 5
  $A shell am force-stop com.android.settings; $A shell input keyevent 3; sleep 1
  clear; qa text "Влез в настройките за мрежата"; waitlog "tool: tap ok" 40; check "goes on inside an app he has opened" $?; sleep 2; front; sleep 6
  $A shell am start -a android.intent.action.SHOW_ALARMS >/dev/null; sleep 5; qa panel mini; sleep 4; shot overlay_mini; qa panel off; sleep 1     # Settings hides everybody's floating windows, the clock does not
  $A shell input keyevent 3; sleep 2
  clear; qa text "Какво можеш?"; sleep 4; shot overlay_home; sleep 2; qa stop; sleep 2; shot overlay_gone

  begin "calls need a yes"
  $A shell content insert --uri content://com.android.contacts/raw_contacts --bind account_type:n: --bind account_name:n: >/dev/null
  RID=$($A shell content query --uri content://com.android.contacts/raw_contacts --projection _id | tail -1 | sed 's/.*_id=//' | tr -d '\r')
  $A shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$RID --bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:'"Мария Иванова"' >/dev/null
  $A shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$RID --bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:0888123456 --bind data2:i:2 >/dev/null
  open_app; sleep 3
  clear; qa text "Обади се на Мария"; waitlog "guard: waiting for his yes" 25; check "asks before calling" $?
  sleep 1.5; shot confirm
  waitlog "talk: listening for the answer" 20; qa hear no.wav; waitlog "tool: confirm ok" 25; check "takes no for an answer" $?
  sleep 3; ! $A shell dumpsys telecom | grep -q "0888123456"; check "no call was made" $?; shot after_no; sleep 4
  clear; qa text "Обади се на Мария"; waitlog "talk: listening for the answer" 30; qa hear yes.wav; waitlog "tool: confirm ok" 25; check "takes yes for an answer" $?
  sleep 4; shot calling; front; $A shell dumpsys telecom | grep -q "0888123456\|tel:"; check "the call is made" $?; $A shell input keyevent 6; sleep 3

  begin "reminder"
  open_app; sleep 1
  clear; qa text "Напомни ми след минута да пия вода"; waitlog "tool: set_reminder ok" 20; check "sets a reminder" $?
  sleep 6; $A shell input keyevent 3
  waitlog "remind: reminder due" 95; check "the reminder goes off on time" $?
  sleep 2.5; shot reminder; sleep 8

  begin "little things"
  clear; qa text "Пусни фенерчето"; waitlog "tool: flashlight" 15; check "flashlight command arrives" $?; sleep 5
  clear; qa text "Запомни, че пия кафето без захар"; waitlog "tool: remember ok" 15; check "remembers a fact" $?; sleep 5
  clear; qa text "Дай ми доклада за деня"; waitlog "tool: daily_briefing ok" 25; check "daily briefing" $?; sleep 8
  $A shell am start -a android.settings.SETTINGS >/dev/null; sleep 3; $A shell input keyevent 3; sleep 1
  $A shell cmd statusbar expand-notifications; sleep 2; shot notification; $A shell cmd statusbar collapse
}

ear() {
  open_app; sleep 2; rights; ready calm
  begin "the name"
  $A shell input keyevent 3; sleep 2
  clear; qa hear quiet.wav; sleep 3; qa hear jarvis1.wav; waitlog "wake: heard" 12; check "wakes up when called" $?
  sleep 1; shot answering; waitlog "talk: listening" 8; sleep 0.7; shot listening
  qa hear open_settings.wav; waitlog "tool: open_app ok" 25; check "spoken command opens Settings" $?
  sleep 4; shot opened_settings; front
  sleep 8; clear
  begin "not fooled by ordinary speech"
  qa hear speech.wav; sleep 24; ! logs | grep -q "wake: heard"; check "ordinary speech does not wake him" $?
  begin "one breath: name and command together, screen off and locked"
  clear; $A shell locksettings set-pin 1234 >/dev/null 2>&1; $A shell input keyevent 223; sleep 4
  $A shell dumpsys power | grep -m1 -E 'mWakefulness='
  qa hear one_breath.wav; waitlog "wake: heard" 15; check "wakes up on a locked phone" $?
  sleep 2.5; $A shell dumpsys power | grep -m1 -E 'mWakefulness='; shot locked
  waitlog "tool: weather ok" 25; check "answers a one-breath question without greeting" $?
  sleep 5; shot locked_answer; sleep 6
  $A shell input keyevent 224; $A shell input keyevent 82; sleep 1; $A shell input text 1234; $A shell input keyevent 66; sleep 1; $A shell locksettings clear --old 1234 >/dev/null 2>&1; sleep 2

  begin "live conversation"
  open_app; sleep 2
  clear; qa live 1; qa talk; waitlog "live: ready" 12; check "live mode connects" $?
  sleep 4; qa hear open_settings.wav; waitlog "tool: device_status ok" 20; check "live mode uses the tools" $?
  sleep 1; shot live; sleep 8; qa live 0; qa stop
}

life() {
  open_app; sleep 2; rights; ready calm
  begin "cost of listening"
  $A shell input keyevent 3; sleep 14
  $A shell top -b -n 4 -d 4 -p $($A shell pidof $P) | grep -E "$P|%cpu" | tee $OUT/life_top.txt
  $A shell top -H -b -n 2 -d 5 -p $($A shell pidof $P) | tail -45 | head -20 | tee $OUT/life_threads.txt
  $A shell dumpsys meminfo $P | grep -E 'TOTAL PSS|Graphics|Native Heap' | tee $OUT/life_mem.txt
  begin "swiped away from the list of recent apps"
  B=$($A shell pidof $P)
  $A shell input keyevent 187; sleep 3; shot recents; $A shell input swipe 540 1100 540 100 180; sleep 3
  [ "$B" = "$($A shell pidof $P)" ]; check "stays alive when swiped away" $?
  $A shell input keyevent 3; sleep 1
  begin "his process dies"
  restart; sleep 14
  $A shell dumpsys activity services $P | grep -E 'isForeground|foregroundServiceType|types=' | head -4
  $A shell dumpsys activity services $P | grep -q "isForeground=true"; check "comes back by himself" $?
  begin "after a reboot"
  $A reboot; sleep 5; $A wait-for-device; until [ "$($A shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do sleep 2; done; $A root >/dev/null 2>&1; sleep 2; $A wait-for-device
  record
  sleep 40
  logs | grep -E 'boot:|assist:|mic:|service:' | tail -8
  logs | grep -q "mic: open"; check "listens again by itself after a restart" $?
  $A shell dumpsys activity services $P | grep -E 'isForeground|foregroundServiceType' | head -4
}

lite() { # the version for phones that refuse the full one
  open_app; sleep 5; shot setup
  $A shell appops set $P SYSTEM_ALERT_WINDOW allow; $A shell dumpsys deviceidle whitelist +$P >/dev/null
  $A shell cmd role add-role-holder android.app.role.ASSISTANT $P 0
  waitlog "ready as the default assistant" 10; check "becomes the default assistant" $?
  ready calm
  begin "without hands"
  clear; qa text "Какво можеш?"; waitlog "ms of speech" 20; check "speaks the answer" $?; sleep 8
  clear; qa text "Покажи ми екрана"; waitlog "tool: read_screen FAILED: This is the Lite" 20; check "says plainly what it cannot do" $?; sleep 8
  clear; qa text "Напомни ми след минута да пия вода"; waitlog "tool: set_reminder ok" 20; check "sets a reminder" $?; sleep 6
  $A shell input keyevent 3; sleep 2
  clear; qa hear quiet.wav; sleep 3; qa hear jarvis1.wav; waitlog "wake: heard" 12; check "wakes up when called" $?
  waitlog "talk: listening" 8; qa hear open_settings.wav; waitlog "tool: open_app ok" 25; check "spoken command opens Settings" $?
  sleep 4; shot opened_settings; sleep 6

  begin "the larger voice"
  clear; qa premium; waitlog "premium: installed" 300; check "downloads the natural voice" $?
  waitlog "premium loaded" 90; check "the natural voice loads" $?
  waitlog "ms of speech" 120; check "the natural voice speaks" $?
}

$PART
finish
exit 0
