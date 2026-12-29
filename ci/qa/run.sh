#!/usr/bin/env bash
# Drives the app on a virtual Android phone and photographs every step. Usage: run.sh looks|hands|errands|road|locked|rings|ear|life|lite|music|skills|stage|taps|guide|press|tongue|who|eyes|off|island|claude|arm
set -u
PART=$1
[ $PART = arm ] && { HOST=172.17.0.1; export ANDROID_SERIAL=localhost:16555; }          # the machine as seen from inside the container, and the container as seen from here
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

  for _ in $(seq 1 60); do $A shell grep -q "'voice: settled on'" /data/data/$P/files/jarvis.log && break; sleep 1; done
  $A shell grep -E "'settled on|s of work'" /data/data/$P/files/jarvis.log | tail -5 | tee $OUT/looks_tuning.txt; grep -q "settled on" $OUT/looks_tuning.txt; check "measures how many cores speak fastest" $?

  begin "no key, no network brain"
  clear; qa key ""; sleep 1; qa text "Колко е часът?"; waitlog "ms of speech" 20; check "basic commands work without a key" $?
  sleep 3; shot no_key; sleep 4
  clear; qa text "Настрой аларма за 7:30"; waitlog "tool: set_alarm ok" 20; check "offline alarm command" $?; sleep 5; shot offline_alarm; sleep 3
  clear; qa text "Запази дневника"; waitlog "diary: saved as Jarvis-log.txt" 20; check "saves the diary when asked, without a key too" $?; sleep 4
  qa key $KEY

  begin "other pages"
  qa calm 1; sleep 1; restart
  open_app --es page SETTINGS; sleep 8; shot settings
  for i in 2 3 4 5 6 7; do $A shell input swipe 540 1800 540 450 500; sleep 2.2; shot settings; done
  restart; clear; open_app --es page TEACH; waitlog "mic: open" 20; sleep 4
  for k in 1 2 3 4 5; do qa hear jarvis1.wav; sleep 3.4; done; sleep 3; shot teach
  logs | grep "teach:" | tail -2
  logs | grep -q "teach: peaks"; check "learns how he says the name" $?

  begin "the diary leaves the phone"
  restart; eyes_on; open_app --es page SETTINGS; sleep 8; clear; ui > $OUT/looks_ui.xml; B=$($A shell pidof $P)
  tap_text "Изпрати дневника"; check "the row is there" $?; sleep 4; shot diary_share
  $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | tee -a $OUT/looks_diary_front.txt | grep -qiE "chooser|resolver"; check "pressing it opens the list of apps" $?
  tap_text "Test Inbox" 5; waitstub "inbox: got" 15; check "and another app can read the file" $?; stublog | grep "inbox:" | cut -c1-240 | tee -a $OUT/looks_diary_front.txt
  open_app --es page SETTINGS; sleep 4; tap_text "Запиши дневника"; sleep 3; tap_text "Запиши дневника"; sleep 3; shot diary_saved
  $A shell ls -la /sdcard/Download | tee -a $OUT/looks_diary_front.txt; [ "$($A shell ls /sdcard/Download | grep -c Jarvis-log)" = 1 ]; check "one copy of it is in Downloads" $?
  $A shell cat /sdcard/Download/Jarvis-log.txt > $OUT/looks_diary.txt; grep -q "^phone: " $OUT/looks_diary.txt && grep -q "app: start" $OUT/looks_diary.txt; check "with the phone and the whole log in it" $?; ! grep -q "$KEY" $OUT/looks_diary.txt; check "and without the key" $?
  [ "$B" = "$($A shell pidof $P)" ]; check "he did not close himself on the way" $?

  begin "after a mistake of his own"
  open_app; sleep 3; qa fall; sleep 8; open_app; sleep 7; shot fell; clear; tap_text "се затворих заради" 1; check "says that he fell" $?; sleep 4
  $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -qiE "chooser|resolver"; check "and offers the diary" $?; $A shell input keyevent 4; sleep 1

  restart; open_app; sleep 6; $A shell input tap 916 2170; sleep 3; shot history
  $A shell input keyevent 4; sleep 1; $A shell input tap 164 2170; sleep 3; shot typing
  $A shell input text "hello"; $A shell input keyevent 66; sleep 1; $A shell input tap 974 1420; sleep 4; shot typed
}

hands() {
  open_app; sleep 2; rights; ready calm
  begin "works above other apps"
  $A shell am start -a android.settings.SETTINGS >/dev/null; sleep 5
  clear; qa text "Намери батерията на екрана и я отвори"; sleep 1; shot overlay_busy
  waitlog "tool: tap ok" 30; check "finds and taps an item in Settings" $?
  sleep 1.5; shot overlay_after_tap; front; sleep 6
  clear; qa text "Изтрий това"; waitlog "tool: tap" 15; check "looks for what he was told to press" $?; sleep 3; shot after_risky; sleep 5
  $A shell am force-stop com.android.settings; $A shell input keyevent 3; sleep 1
  clear; qa text "Влез в настройките за мрежата"; waitlog "tool: tap ok" 40; check "goes on inside an app he has opened" $?; waitlog "looked again: it is finished" 20; check "and looks whether it is finished" $?; front; quiet_now
  $A shell am force-stop com.android.settings; $A shell input keyevent 3; sleep 1
  clear; qa text "Включи тъмния режим"; waitlog "tool: tap ok" 60; check "goes on when the model stops half-way" $?; [ $(logs | grep -c "looked again: something is still missing") = 2 ]; check "because he has looked again" $?; quiet_now 30
  clear; qa text "Натисни копчето за ракетата"; waitlog "tool: tap FAILED" 20; sleep 7; grep -q "POST gemini-3.8-flash" $OUT/server.log; check "asks the wiser model when he is stuck" $?; quiet_now
  echo "gemini-3.8-flash gemini-3.6-flash" > $OUT/busy; clear; T0=$(date +%s%N); qa text "Натисни копчето за ракетата"; waitlog "said 503" 20; check "the wiser one is overrun" $?; waitlog "speed: first sound" 12; check "and he does not wait for it" $?; echo "$(( ($(date +%s%N)-T0)/1000000 )) ms with an overrun model" | tee -a $OUT/hands_race.txt; rm -f $OUT/busy; quiet_now
  $A shell am start -a android.intent.action.SHOW_ALARMS >/dev/null; sleep 5; qa panel mini; sleep 4; shot overlay_mini; qa panel off; sleep 1     # Settings hides everybody's floating windows, the clock does not
  $A shell input keyevent 3; sleep 2
  clear; qa text "Какво можеш?"; sleep 4; shot overlay_home; sleep 2; qa stop; sleep 2; shot overlay_gone

  ! grep "PROBLEM" $OUT/server.log; check "and the two models understand each other's history" $?

  begin "calls need a yes"
  person "Мария Иванова" 0888123456
  open_app; sleep 3
  clear; qa text "Обади се на Мария"; waitlog "guard: waiting for his yes" 25; check "asks before calling" $?
  sleep 1.5; shot confirm
  waitlog "talk: listening for the answer" 20; qa hear no.wav; waitlog "tool: confirm ok" 25; check "takes no for an answer" $?
  sleep 3; ! $A shell dumpsys telecom | grep -q "0888123456"; check "no call was made" $?; shot after_no; sleep 4
  clear; qa text "Обади се на Мария"; waitlog "talk: listening for the answer" 30; qa hear yes.wav; waitlog "tool: confirm ok" 25; check "takes yes for an answer" $?
  sleep 4; shot calling; front; $A shell dumpsys telecom | grep -q "0888123456\|tel:"; check "the call is made" $?; $A shell input keyevent 6; sleep 3

  begin "which of them"
  person "Рени Иванова" 0888111222; person "Рени Петрова" 0888333444; person "Рени Хотел" 0888555666; quiet_now
  clear; qa text "Звънни на Рени"; waitlog "people: 3 of that name, asking which one" 25; check "asks which of three" $?
  waitlog "talk: listening for the answer" 25; sleep 0.6; shot which_one; reply second.wav "people: he means number 2 of 3"; check "understands the second one" $?
  waitlog "guard: waiting for his yes" 5; check "and still wants a yes" $?; clear; waitlog "talk: listening" 20; shot which_yes; reply yes.wav "tool: confirm ok"; check "takes it" $?
  sleep 4; $A shell dumpsys telecom > $OUT/hands_telecom.txt; grep -q "0888333444\|0888 333 444\|tel:" $OUT/hands_telecom.txt; check "and calls" $?; $A shell input keyevent 6; sleep 4; quiet_now
  clear; qa text "Звънни на Рени"; waitlog "people: 3 of that name, he has chosen before" 25; check "does not ask the same thing twice" $?
  waitlog "talk: listening for the answer" 25; reply no.wav "tool: confirm ok"; quiet_now
  clear; qa text "Звънни на Рени"; waitlog "people: 3 of that name, asking which one" 25; check "but does after a no" $?; sleep 2
  eyes_on; tap_text "Рени Хотел" 1; waitlog "people: he means number" 10; check "a finger on the name is an answer too" $?; sleep 4; shot which_call
  waitlog "guard: he says yes with a finger" 5; check "and needs no second yes" $?; $A shell input keyevent 6; sleep 4; quiet_now

  begin "a slow model, and one that talks nonsense"
  echo "gemini-3.1-flash-lite 7" > $OUT/slow; clear; T0=$(date +%s%N); qa text "Светни ми малко"; waitlog "tool: flashlight" 6; check "does not wait for a slow model" $?; echo "$(( ($(date +%s%N)-T0)/1000000 )) ms with a slow model" | tee -a $OUT/hands_race.txt; logs | grep "keeps him waiting" | tee -a $OUT/hands_race.txt; quiet_now
  clear; T0=$(date +%s%N); qa text "Стига толкова светлина"; waitlog "tool: flashlight" 6; check "and asks the quick one first the next time" $?; echo "$(( ($(date +%s%N)-T0)/1000000 )) ms after that" | tee -a $OUT/hands_race.txt; ! logs | grep -q "keeps him waiting"; check "without trying the slow one again" $?; quiet_now; rm -f $OUT/slow; sleep 7     # until the slow one is done with its nap
  for k in malformed empty leak; do echo $k > $OUT/odd; qa fresh; sleep 0.5; clear; qa text "Светни ми малко"; waitlog "asking another" 10; check "notices an answer that is $k" $?; waitlog "tool: flashlight" 10; check "and another model does it" $?; quiet_now; done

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
  waitlog "talk: listening" 12; qa hear open_settings.wav; shot listening
  waitlog "tool: open_app ok" 25; check "spoken command opens Settings" $?
  sleep 4; shot opened_settings; front
  sleep 8; clear
  begin "not fooled by ordinary speech"
  qa hear speech.wav; sleep 24; ! logs | grep -q "wake: heard"; check "ordinary speech does not wake him" $?
  begin "a television talks in the room"
  $A shell input keyevent 3; sleep 6; clear; T0=$(date +%s); qa hear television.wav; waitlog "wake: heard" 14; check "hears his name over the television" $?; logs | grep "wake: heard" | cut -c40-160
  waitlog "talk: listening" 6; check "answers the name at once instead of recording the film" $?
  waitlog "tool: open_app ok" 14; check "carries out the command while the television goes on" $?; echo "$(( $(date +%s) - T0 )) s after the beginning, of 26" | tee -a $OUT/ear_room.txt; logs | grep -E "talk:|speed:|tool:" | cut -c40-170 | tee -a $OUT/ear_room.txt
  sleep 12; qa stop; sleep 2; $A shell input keyevent 3; sleep 1
  begin "one breath: name and command together, screen off and locked"
  clear; $A shell locksettings set-pin 1234 >/dev/null 2>&1; $A shell input keyevent 223; sleep 4
  $A shell dumpsys power | grep -m1 -E 'mWakefulness='
  qa hear one_breath.wav; waitlog "wake: heard" 15; check "wakes up on a locked phone" $?
  sleep 2.5; $A shell dumpsys power | grep -m1 -E 'mWakefulness='; shot locked
  waitlog "tool: weather ok" 25; check "answers a one-breath question without greeting" $?
  sleep 5; shot locked_answer; sleep 6
  $A shell input keyevent 224; $A shell input keyevent 82; sleep 1; $A shell input text 1234; $A shell input keyevent 66; sleep 1; $A shell locksettings clear --old 1234 >/dev/null 2>&1; sleep 2

  begin "two claps"
  wave() { ( while :; do $A emu sensor set acceleration $1; $A emu sensor set acceleration $2; done >/dev/null 2>&1 ) & SHAKE=$!; sleep 1; }
  lay_down() { kill $SHAKE 2>/dev/null; wait $SHAKE 2>/dev/null; $A emu sensor set acceleration 0:9.81:0 >/dev/null; sleep 2; }
  $A shell input keyevent 3; sleep 2; qa claps call; wave 0:9.81:0 0.1:9.75:0.05; clear; qa hear claps.wav; waitlog "claps: two, but not for him: another app is in front" 12; check "claps mean nothing while he holds the phone" $?; logs | grep "claps:" | cut -c40-190 | tee -a $OUT/ear_claps.txt; lay_down
  clear; qa hear claps.wav; waitlog "claps: two, and he comes" 12; check "on a table they count with another app in front as well" $?; sleep 1; qa stop; sleep 1
  $A shell input keyevent 223; sleep 3; clear; qa hear claps.wav; waitlog "claps: two, and he comes" 12; check "two claps call him when the screen is dark" $?; waitlog "talk: listening" 14; check "and he listens" $?; sleep 1; shot claps; qa stop; sleep 1
  $A shell input keyevent 223; sleep 3; clear; qa hear speech.wav; sleep 24; ! logs | grep -q "claps: two"; check "speech is not applause" $?
  clear; qa hear rattle.wav; waitlog "claps: two of something, but not hands" 12; check "what a hole in the road does to the things in a car is not" $?; sleep 1; ! logs | grep -q "claps: two, and he comes"; check "and he stays where he is" $?
  wave 0.9:9.2:1.1 -0.7:10.3:-0.9; clear; qa hear claps.wav; waitlog "claps: two, but not for him: the phone does not lie still" 12; check "nor does he come while the phone is shaken about" $?; logs | grep "claps:" | cut -c40-190 | tee -a $OUT/ear_claps.txt; lay_down
  $A shell input keyevent 224; $A shell input keyevent 82; sleep 1; clear; qa claps home; $A shell input keyevent 223; sleep 3; qa hear claps.wav; waitlog "claps: two, and he comes" 12; waitlog "tool: play_music" 40; check "and he welcomes him home with music" $?; sleep 2; shot home; qa stop; sleep 1; $A shell input keyevent 224; $A shell input keyevent 82; sleep 1

  begin "the page where he tries out his clapping"
  eyes_on; $A shell input keyevent 3; sleep 1; clear; qa hear claps_own.wav; waitlog "claps: two of something, but not hands" 12; check "nobody would take his way of clapping for that" $?
  clear; qa hear claps_far.wav; waitlog "claps: two of something, but not hands" 12; check "and from across the room even less" $?; logs | grep "claps:" | cut -c40-190 | tee -a $OUT/ear_claps.txt
  qa claps off; clear; qa text "Тествай пляскането"; waitlog "tool: adjust_jarvis ok" 20; check "opens when he asks for it" $?; quiet_now; sleep 1; shot clap_test; tap_text "Викат Джарвис" 6; sleep 1; shot clap_conditions; $A shell input swipe 540 700 540 1900 300; sleep 1
  clear; qa hear claps.wav; waitlog "claps: tried: two" 12; check "says that it has heard two" $?; sleep 0.6; shot clap_heard; ! logs | grep -q "he comes"; check "and nobody comes while he tries" $?
  clear; qa hear rattle.wav; waitlog "claps: tried: other" 12; sleep 0.5; logs | grep -q "tried: other.*unlike the others"; check "tells a knock from hands" $?; shot clap_knock
  : > $OUT/ear_lesson.txt; for i in 1 2 3; do clear; qa hear claps_own.wav; waitlog "claps: tried:" 12; sleep 1; logs | grep "claps:" | cut -c40-190 | tee -a $OUT/ear_lesson.txt; [ $i = 1 ] && shot clap_first; sleep 1; done; shot clap_learnt
  grep -q "learnt how he claps, from [345] of 5" $OUT/ear_lesson.txt; check "learns from three alike how he claps, whatever was in between" $?; clear; qa hear claps_own.wav; waitlog "claps: tried: two" 12; check "and now they count" $?; sleep 0.6; shot clap_known
  tap_text "Готово" 1; sleep 2; $A shell input keyevent 3; $A shell input keyevent 223; sleep 3; clear; qa hear claps_far.wav; waitlog "claps: two, and he comes" 12; check "he hears them from across the room, where he has never shown them" $?; sleep 1; qa stop; sleep 1; $A shell input keyevent 223; sleep 2
  wave 0.05:9.80:0.25 -0.05:9.82:-0.05; clear; qa hear claps_own.wav; waitlog "claps: two, and he comes" 12; check "and beside him on the bed, which trembles when he claps" $?; logs | grep "claps:" | cut -c40-190 | tee -a $OUT/ear_claps.txt; sleep 1; qa stop; lay_down
  $A shell input keyevent 224; $A shell input keyevent 82; sleep 1; clear; restart; waitlog "mic: open" 40; sleep 4; clear; qa hear claps_own.wav; waitlog "claps: two, and he comes" 12; check "he still knows them after a night" $?; sleep 1; qa stop; sleep 1
  clear; qa text "Тествай пляскането"; waitlog "tool: adjust_jarvis ok" 20; quiet_now; sleep 1; shot clap_again; clear; tap_text "Отначало" 1; waitlog "claps: all that he has shown is forgotten" 6; check "and forgets them when he wishes" $?; tap_text "Готово" 1; sleep 1; qa claps off; $A shell input keyevent 3; sleep 1

  begin "live conversation"
  open_app; sleep 2
  clear; qa live 1; qa talk; waitlog "live: ready" 12; check "live mode connects" $?
  sleep 4; qa hear open_settings.wav; waitlog "tool: device_status ok" 20; check "live mode uses the tools" $?
  sleep 1; shot live; sleep 8; qa live 0; qa stop

  begin "every free model is used up"
  $A shell input keyevent 3; sleep 3; touch $OUT/spent; $A shell cmd package query-services --brief -a android.speech.RecognitionService 2>/dev/null | grep / | tee $OUT/ear_dictation.txt
  clear; qa hear quiet.wav; sleep 3; qa hear jarvis1.wav; waitlog "talk: listening" 14; qa hear open_settings.wav; waitlog "agent: failed" 30; check "says that the allowance is spent" $?
  waitlog "talk: listening through Google" 15; check "and goes on listening with the other ears" $?; sleep 1; shot spent; sleep 6; qa stop; sleep 1
  P0=$(grep -c POST $OUT/server.log); clear; qa text "Пусни фенерчето"; waitlog "tool: flashlight" 6; check "a simple command is carried out at once" $?; quiet_now
  clear; qa text "Превърти песента на минута и половина"; waitlog "tool: media" 6; check "one about the song too" $?; quiet_now
  [ "$(grep -c POST $OUT/server.log)" = "$P0" ]; check "without asking the model in vain" $?
  person "Рени Иванова" 0888111222; person "Рени Петрова" 0888333444
  clear; qa text "Обади се на Рени"; waitlog "people: 2 of that name, asking which one" 10; check "asks which of two by himself" $?; quiet_now
  clear; qa text "Петрова"; waitlog "people: he means number" 10; check "and understands the answer" $?; waitlog "guard: waiting for his yes" 5; quiet_now
  clear; qa text "Не, недей"; waitlog "guard: he says no" 10; check "and the no after it" $?; quiet_now
  rm -f $OUT/spent
}

life() {
  open_app; sleep 2; rights; ready calm
  begin "cost of listening"
  $A shell input keyevent 3; sleep 14
  $A shell top -b -n 4 -d 4 -p $($A shell pidof $P) | grep -E "$P|%cpu" | tee $OUT/life_top.txt
  $A shell top -H -b -n 2 -d 5 -p $($A shell pidof $P) | tail -45 | head -20 | tee $OUT/life_threads.txt
  $A shell dumpsys meminfo $P | grep -E 'TOTAL PSS|Graphics|Native Heap' | tee $OUT/life_mem.txt
  begin "the notification that has nothing to say"
  notes_of | tee $OUT/life_notes.txt; ! notes_of | grep -qE "\|$P\|(1|4)\|"; check "he is not among the notifications" $?
  $A shell dumpsys activity services $P | grep -E "isForeground" | head -2 | tee -a $OUT/life_notes.txt | grep -q "isForeground=true"; check "and is at work all the same" $?
  $A shell cmd statusbar expand-notifications; sleep 2.5; shot shade_clean; $A shell cmd statusbar collapse; sleep 1
  clear; qa hear quiet.wav; sleep 3; qa hear jarvis1.wav; waitlog "wake: heard" 12; check "hears his name without it" $?; sleep 3; qa stop; sleep 1; $A shell input keyevent 3
  qa notice 0; sleep 2.5; notes_of | grep -q "|$P|1|"; check "it comes back when wanted" $?; $A shell cmd statusbar expand-notifications; sleep 2.5; shot shade_shown; $A shell cmd statusbar collapse; sleep 1
  qa notice 1; sleep 2.5; ! notes_of | grep -qE "\|$P\|(1|4)\|"; check "and goes away again" $?
  qa pause 1; sleep 2.5; notes_of | grep -q "|$P|1|"; check "a pause is shown, with a button to end it" $?; qa pause 0; sleep 2.5; ! notes_of | grep -qE "\|$P\|(1|4)\|"; check "until it is over" $?
  $A shell dumpsys activity services $P | grep -q "isForeground=true"; check "still at work after all that" $?; logs | grep -E "changing the notification|foreground refused|my own notification" | tail -5 | tee -a $OUT/life_notes.txt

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
  notes_of | tee -a $OUT/life_notes.txt; ! notes_of | grep -qE "\|$P\|(1|4)\|"; check "and stays out of the notifications after a restart too" $?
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
  waitlog "talk: listening" 12; qa hear open_settings.wav; waitlog "tool: open_app ok" 25; check "spoken command opens Settings" $?
  sleep 4; shot opened_settings; sleep 6

  begin "hidden by the owner's own hand"
  notes_of | tee $OUT/lite_notes.txt | grep -q "|$P|4|"; check "without access to the notifications his own is still there" $?
  eyes_on; open_app --es page SETTINGS; sleep 4; tap_text "Още се вижда?"; check "the settings say how to hide it" $?; sleep 3; shot channel; front | tail -1; on_screen "Джарвис е на линия"; check "and open the right page of the phone" $?
  tap_text "android.widget.Switch" 1 || tap_text "Show notifications" 1; sleep 2; shot channel_off; ! notes_of | grep -q "|$P|4|"; check "one touch and it is gone" $?
  $A shell input keyevent 3; sleep 2; $A shell dumpsys activity services $P | grep -q "isForeground=true"; check "he is at work all the same" $?
  clear; qa hear quiet.wav; sleep 3; qa hear jarvis1.wav; waitlog "wake: heard" 12; check "and hears his name" $?; sleep 3; qa stop; sleep 1

  begin "the larger voice"
  clear; qa premium; waitlog "premium: installed" 300; check "downloads the natural voice" $?
  waitlog "premium loaded" 90; check "the natural voice loads" $?
  waitlog "ms of speech" 120; check "the natural voice speaks" $?
}

arm() { # a real Android on a processor of the same family as his; the emulator never runs a line of the code that his phone runs
  $A shell getprop ro.product.cpu.abilist; $A shell grep -m1 Features /proc/cpuinfo | cut -c1-200
  log_of() { $A shell cat /data/data/$P/files/jarvis.log 2>/dev/null; }
  in_log() { local end=$(( $(date +%s) + $2 )); while [ $(date +%s) -le $end ]; do log_of | grep -qE -- "$1" && return 0; sleep 1; done; return 1; }
  if [ -f out/Jarvis.apk ]; then
    begin "the very file that he installs, over the one that he has now"
    $A uninstall $P >/dev/null; curl -fsSL --retry 3 -o out/before.apk https://github.com/${GITHUB_REPOSITORY:-4i4oGosho/Jarvis-AI-android}/releases/latest/download/Jarvis.apk
    $A install -r -g out/before.apk >/dev/null; check "the published one installs" $?; open_app; in_log "36 letters" 90; $A shell "echo '- mark' >> /data/data/$P/files/mark"
    $A install -r -g out/Jarvis.apk >/dev/null; check "the new one goes over it" $?; $A shell grep -q mark /data/data/$P/files/mark; check "and keeps what was there" $?
    $A shell rm -r /data/data/$P/files/jarvis.log /data/data/$P/files/said; open_app; in_log "voice: local loaded in" 60; check "the voice loads" $?; in_log "36 letters" 60; check "and speaks" $?
    B=$($A shell pidof $P); sleep 20; [ -n "$B" ] && [ "$B" = "$($A shell pidof $P)" ]; check "and he stays on his feet" $?; shot release
    $A shell am start-foreground-service -n $P/.service.JarvisService -a text --es text "'Говори на български'" >/dev/null; in_log "voice: Bulgarian loaded in" 60; check "he can speak Bulgarian" $?; in_log "letters in Bulgarian" 40; check "and does" $?; sleep 25
    log_of > $OUT/arm_release.log; grep -E "letters|loaded" $OUT/arm_release.log | tail -6; ! grep -qiE "crash|wake: model did not load" $OUT/arm_release.log; check "nothing went wrong" $?
    $A uninstall $P >/dev/null; $A install -r -g out/qa.apk >/dev/null
  fi
  begin "wakes up and answers"
  open_app; sleep 2; rights; ready calm
  clear; qa hear quiet.wav; sleep 3; qa hear jarvis1.wav; waitlog "wake: heard" 12; check "wakes up when called" $?
  waitlog "talk: listening" 14; qa hear open_settings.wav; waitlog "tool: open_app ok" 25; check "spoken command opens Settings" $?; sleep 3; shot settings; quiet_now
  $A shell input keyevent 3; sleep 2; clear; qa hear television.wav; sleep 14; logs | grep "wake:" | tail -3
  P1=$($A shell pidof $P); T1=$($A shell cat /proc/$P1/stat | awk '{print $14+$15}'); qa hear speech.wav; sleep 30; T2=$($A shell cat /proc/$P1/stat | awk '{print $14+$15}'); echo "$(( (T2-T1)*10 )) ms of work in 30 s, a third of them speech" | tee -a $OUT/arm_speed.txt

  begin "how fast he knows a voice here"
  clear; open_app --es page TEACH; sleep 4; qa hear who_names.wav; waitlog "teach: peaks" 40; sleep 1.5; qa hear who_line.wav; waitlog "who: that is his voice now, sentence and all" 60; check "learns a voice" $?; logs | grep "who:" | cut -c40- | tee -a $OUT/arm_speed.txt
  $A shell input keyevent 3; sleep 2; owner who_me.wav; check "answers its owner" $?; logs | grep "wake: heard" | cut -c40- | tee -a $OUT/arm_speed.txt; M=$(logs | grep "wake: heard" | tail -1 | grep -oE "weighed in [0-9]+" | grep -oE "[0-9]+"); [ "${M:-999}" -lt 200 ]; check "and knows him in less than a fifth of a second ($M ms)" $?; sleep 1; qa stop; sleep 1
  stranger who_other.wav; check "and nobody else" $?; clear; qa text "Забрави гласа ми"; waitlog "who: forgotten" 20; quiet_now

  begin "how fast he speaks here"
  # with the launcher in front: this machine has no graphics chip, and the orb would be drawn by the very cores that are being measured
  qa calm 0; sleep 2; restart; open_app; sleep 4; $A shell input keyevent 3; in_log "voice: settled on" 150; check "measures the small voice" $?
  clear; qa premium; in_log "premium: installed" 300; check "downloads the natural voice" $?
  in_log "premium loaded" 90; check "the natural voice loads" $?; in_log "premium with 2 threads" 200; sleep 25
  qa calm 1; sleep 1; clear; qa text "Какво можеш?"; waitlog "voice after" 30; check "and answers in it" $?; logs | grep "speed:" | cut -c40- | tee -a $OUT/arm_speed.txt; log_of > $OUT/arm_voice.log
  quiet_now; $A shell input keyevent 3; sleep 1; clear; qa text "Настрой аларма за 7:30"; waitlog "voice after" 30; logs | grep "speed:" | cut -c40- | tee -a $OUT/arm_speed.txt
  M=$(logs | grep "first sound" | tail -1 | grep -oE "sound [0-9]+" | grep -oE "[0-9]+"); [ "${M:-9999}" -lt 400 ]; check "a nod hides the time that a long sentence takes ($M ms)" $?
  quiet_now; clear; restart; open_app; in_log "all of them from the shelf" 40; check "after a restart the ready lines come from the shelf" $?; $A shell ls /data/data/$P/files/said | wc -l | tee -a $OUT/arm_speed.txt
  quiet_now; clear; qa say "Рени Петрова is calling, sir."; waitlog "ms of speech" 40; M=$(logs | grep "ms of speech" | tail -1 | grep -oE "[0-9]+ ms of speech" | grep -oE "^[0-9]+"); echo "a Bulgarian name takes $M ms in the natural voice" | tee -a $OUT/arm_speed.txt; [ "${M:-9999}" -gt 1100 ] && [ "$M" -lt 3600 ]; check "a Bulgarian name is said and not spelled out" $?
  grep -E "with [0-9] threads|settled|loaded in|too slow" $OUT/arm_voice.log | cut -c20- | tee -a $OUT/arm_speed.txt
  grep -qE "premium with [0-9] threads: 0\.[0-2]" $OUT/arm_voice.log; check "a second of the natural voice takes less than three tenths" $?
  qa tongue bg; in_log "Bulgarian loaded in" 60; check "the Bulgarian voice loads" $?; sleep 25; for l in "Часът е седем и половина, сър." "Режимът за шофиране е включен." "Батерията е на четиридесет и три процента, а до алармата има още седем часа."; do clear; qa say "$l"; waitlog "letters in Bulgarian" 20; logs | grep "letters in Bulgarian" | cut -c30-160 | tee -a $OUT/arm_speed.txt; quiet_now; sleep 4; done
  log_of | grep -E "Bulgarian loaded|lines at hand" | tail -3 | cut -c20- | tee -a $OUT/arm_speed.txt; grep "letters in Bulgarian" $OUT/arm_speed.txt | grep -oE "[0-9]+ ms of speech in [0-9]+" | awk '{n++; s+=$6/$1} END {printf "%.3f s of work for a second of Bulgarian\n", s/n; exit !(n>2 && s/n<0.35)}' | tee -a $OUT/arm_speed.txt; [ "${PIPESTATUS[2]}" = 0 ]; check "a second of Bulgarian takes less than a third" $?
  $A shell top -b -n 1 -m 8 | tail -9 | cut -c1-110; $A shell dumpsys meminfo $P | grep -E "TOTAL PSS|Native Heap" | head -2 | tee -a $OUT/arm_speed.txt
}

music() { # "play this" has to end with the song playing
  open_app; sleep 2; rights; ready calm; stubs
  begin "a song by name"
  $A shell input keyevent 3; sleep 2
  clear; qa text "Пусни Back in Black"; sleep 1.5; shot searching
  waitlog "music: found it" 15; check "finds the recording on YouTube Music itself" $?
  waitlog "music: playing" 25; check "the song is playing" $?
  stublog | grep "opened with" | tail -1; stublog | grep -q "watch?v="; check "the player is given the exact recording" $?
  stublog | grep -q "play pressed"; check "presses play when the player hesitates" $?
  sleep 1; shot playing; sleep 4
  ! logs | sed -n '/music: playing/,$p' | grep -q "talk: listening"; check "does not go on listening while the music plays" $?
  $A shell dumpsys media_session | grep -A 12 "bg.gerdjika.stub.music" | grep -q "state=PLAYING"; check "the music goes on after the conversation" $?

  begin "the same in Spotify, which only shows results"
  clear; qa text "Пусни я в Spotify"; waitlog "music: pressing a search result" 25; check "looks through the results" $?
  waitstub "song pressed" 10; check "presses the song, not the album" $?
  waitlog "music: playing" 20; check "Spotify is playing" $?; ! stublog | grep -q "WRONG ROW"; check "no wrong row was pressed" $?
  sleep 1; shot spotify; sleep 3

  begin "his own playlist, and nothing instead of it"
  $A shell am force-stop com.spotify.music; $A shell input keyevent 3; sleep 1
  clear; qa text "Пусни моя плейлист Summer Vibes 2023 от Spotify"; waitstub "list playing: Summer Vibes 2023" 60; check "finds his playlist in his library and plays it" $?
  waitlog "music: playing" 20; check "it can be heard" $?; stublog | grep -E "library|list|WRONG" | cut -c60-200 | tee -a $OUT/music_library.txt; ! stublog | grep -q "WRONG"; check "without pressing anything else on the way" $?; sleep 1; shot my_playlist; quiet_now
  clear; qa text "Пусни моя плейлист Summer Vibes 1999 от Spotify"; waitlog "lists known in Spotify, that is all of them" 90; check "goes through his library to the end" $?; waitlog "tool: play_music ok" 10; waitlog "talk: listening" 15; check "asks which one when there is no such playlist" $?; qa stop; ! stublog | grep -qE "playing|WRONG"; check "and puts nothing else on" $?; quiet_now
  $A shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "'Summer Vibes 2023 https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=ab12'" -n $P/.ui.ShareActivity >/dev/null; waitlog "links: kept" 25; check "keeps a playlist that is shared with him" $?; sleep 2; shot shared; quiet_now

  begin "a film on the television is left alone"
  clear; qa text "Пусни я в Spotify"; waitlog "music: playing" 45; sleep 2; $A shell am start -n bg.gerdjika.stub.film/bg.gerdjika.stub.Film >/dev/null; sleep 3
  clear; qa text "Пусни песента от началото"; waitstub "com.spotify.music: seek to 0" 20; check "the song starts again from the beginning" $?; quiet_now
  clear; qa text "Превърти песента на минута и половина"; waitstub "com.spotify.music: seek to 90000" 20; check "to an exact moment" $?; quiet_now
  qa talk; waitlog "talk: listening" 20; sleep 1; qa stop; sleep 1; $A logcat -d -s Stub:V | grep "film:" | tail -4; ! $A logcat -d -s Stub:V | grep -qE "INTERRUPTED|film: seek"; check "the film was neither stopped nor wound" $?
  clear; qa text "Спри сериала"; waitstub "film: pause pressed" 20; check "the film stops when he says so" $?; quiet_now
  clear; qa text "Спри музиката след половин час"; waitlog "tool: media ok" 15; check "sleep timer" $?; sleep 1.5; shot sleep_timer; quiet_now

  begin "the buttons of the player"
  clear; qa text "Следващата"; waitstub "next pressed" 15; check "next song" $?; sleep 4
  open_app; sleep 2; clear; qa text "Каква е тази песен?"; waitlog "tool: media ok" 15; check "says what is playing" $?; sleep 2.5; shot now_playing; sleep 5

  begin "just some music"
  $A shell am force-stop bg.gerdjika.stub.music; $A shell am force-stop com.spotify.music; sleep 1; $A shell input keyevent 3; sleep 1
  clear; qa text "Пусни някаква музика"; waitlog "music: playing" 45; check "plays something when he names nothing" $?; stublog | tail -3; sleep 4

  begin "a real player that wants an account"
  qa stub 0; $A shell am force-stop bg.gerdjika.stub.music; $A shell pm uninstall com.spotify.music >/dev/null
  clear; qa text "Пусни Back in Black"; waitlog "tool: play_music" 75; logs | grep -E "music:" | tail -6
  logs | grep -q "tool: play_music FAILED"; check "admits it when the song does not start" $?; sleep 2; shot refused; sleep 4
}

errands() { # what is only done when it is done to the end
  open_app; sleep 2; rights; ready calm; stubs; eyes_on
  person "Рени Вайбър" 0888765001; person "Стоян Колев" 0888765777; person "Петя Илиева" 0888765888; person "Гошо Димов" 0888765999; person "Мария Иванова" 0888123456

  begin "a message that is sent, and not only written"
  $A shell input keyevent 3; sleep 1
  clear; qa text "пиши на Рени по Viber, че закъснявам"; waitlog "guard: waiting for his yes" 25; check "asks before it is sent" $?; ! stublog | grep -q "sent to"; check "and sends nothing before the yes" $?; waitlog "talk: listening for the answer" 20; shot viber_ask
  tap_text "Да, давай" 1; waitstub "sent to +359888765001: Закъснявам с десет минути" 25; check "a finger on yes, and the message is gone" $?; waitlog "chat: Viber: gone" 10; check "and he has seen it leave" $?; sleep 1; shot viber_sent; quiet_now
  $A shell input keyevent 3; sleep 1; clear; qa text "пиши на Стоян по Viber"; reply yes.wav "guard: he says yes"; waitstub "sent to +359888765777: Къде си?" 25; check "a button that only believes a real finger" $?; quiet_now
  $A shell input keyevent 3; sleep 1; clear; qa text "пиши на Петя по Viber"; reply yes.wav "guard: he says yes"; waitstub "sent to +359888765888: Ще дойда утре" 25; check "an app that has left the box empty" $?; quiet_now
  $A shell input keyevent 3; sleep 1; clear; qa text "пиши на Гошо по Viber"; reply yes.wav "guard: he says yes"; waitlog "tool: confirm FAILED" 40; check "says so when there is no conversation" $?; ! stublog | grep -q "sent to"; check "and nothing has been sent" $?; quiet_now
  ! $A logcat -d -s Stub:V | grep -q WRONG; check "nothing else was pressed on the way" $?
  $A shell input keyevent 3; sleep 1; clear; qa text "пиши на Димитър в Instagram"; waitlog "guard: waiting for his yes" 45; check "finds him among the people on Instagram" $?; waitlog "talk: listening for the answer" 20; shot insta_ask; ! stublog | grep -q "direct to"; check "and still waits for the yes" $?
  reply yes.wav "guard: he says yes"; waitstub "direct to dimitar.visionary: Утре снимаме в десет" 20; check "the message goes to him alone" $?; ! stublog | grep -q WRONG; check "and not into the stories" $?; quiet_now
  $A shell input keyevent 3; sleep 1; clear; qa text "Прати SMS на Мария"; reply yes.wav "guard: he says yes"; waitlog "chat: sms of" 30; logs | grep "chat: sms"; logs | grep -q "chat: sms of .*: gone"; check "an ordinary text message, confirmed by the network" $?; quiet_now
  logs > /dev/null; ! $A shell cat /data/data/$P/files/jarvis.log | grep -E "Закъснявам|Къде си|Ще дойда|снимаме"; check "the diary holds none of the words" $?

  begin "a clip, with a subject and without"
  $A shell input keyevent 3; sleep 1; clear; qa text "Отвори ютуб и пусни клип за черни дупки"; waitstub "video playing: Video" 45; check "a clip on a subject plays at once" $?; waitlog "music: playing" 10; check "and he knows it" $?; ! stublog | grep -q WRONG; check "without walking through the app" $?; quiet_now
  $A shell am force-stop bg.gerdjika.stub.tube; $A shell input keyevent 3; sleep 1
  clear; qa text "Отвори ютуб и пусни нещо"; waitstub "video playing:" 45; stublog | grep -qE "video playing: (Why|Rebuilding)"; check "with no subject it is one from his own first page" $?; ! stublog | grep -q WRONG; check "and neither an advertisement nor a short" $?; stublog | grep "tube\|playing" | tail -4; quiet_now

  begin "an alarm that is really there"
  $A shell input keyevent 3; sleep 1; clear; qa text "Направи ми аларма за седем и пет"; waitlog "clock: alarm: it is set" 25; check "the phone knows of the alarm" $?; sleep 1; shot alarm; quiet_now
  clear; qa text "Направи ми аларма за седем и пет"; waitlog "tool: set_alarm ok" 15; ! logs | grep -q "clock: alarm"; check "and gets no second one for the same time" $?; quiet_now
  clear; qa text "Колко аларми имам?"; waitlog "tool: show_alarms ok" 20; check "reads the list" $?; sleep 2; shot alarms; quiet_now; $A shell input keyevent 3; sleep 1

  begin "how fast the internet is"
  for _ in 1 2 3; do clear; qa text "Колко бърз е интернетът?"; waitlog "net: " 45; X=$?; [ $X = 0 ] && break; quiet_now; sleep 10; done; check "measures the connection" $X; waitlog "tool: internet_speed ok" 5; sleep 4; [ $(logs | grep -c "ms of speech") -ge 2 ]; check "and tells him what it has found" $?; logs | grep "net:" | cut -c40- | tee -a $OUT/errands_net.txt; sleep 1.5; shot speed; quiet_now

  begin "what was said before"
  quiet_now; restart; sleep 12; open_app; sleep 5; shot home_after; clear; qa text "Направи го пак"; waitlog "tool: flashlight" 20; tail -1 $OUT/requests.jsonl | grep -q "EARLIER CONVERSATIONS"; tail -3 $OUT/requests.jsonl | grep -q "Колко бърз е интернетът"; check "after a restart he still knows what they talked about" $?; quiet_now
  $A shell input tap 916 2170; sleep 3; shot talk
  clear; qa text "Забрави разговора"; waitlog "tool: forget ok" 20; quiet_now; $A shell cat /data/data/$P/files/talk.json | tee $OUT/errands_talk.txt | grep -q "^\[\]"; check "and forgets it when he is told to" $?
}

stranger() { # clip: nobody answers him
  clear; qa hear quiet.wav; sleep 2; qa hear "$1"; waitlog "wake: taken for somebody else" 14 && ! logs | grep -q "wake: heard"; }
owner() { clear; qa hear quiet.wav; sleep 2; qa hear "$1"; waitlog "wake: heard" 14; }

who() { # whose voice it is
  open_app; sleep 2; rights; ready calm

  begin "before the lesson"
  $A shell input keyevent 3; sleep 1; owner who_other.wav; check "answers everybody as long as he knows nobody" $?; sleep 1; qa stop; sleep 1

  begin "the lesson"
  clear; open_app --es page TEACH; sleep 4; shot teach; qa hear who_names.wav; waitlog "teach: peaks" 40; check "hears the name five times" $?; sleep 1.5; shot teach_line
  qa hear who_line.wav; waitlog "who: that is his voice now, sentence and all" 40; check "learns the voice from five names and a sentence" $?; logs | grep "who:" | cut -c40-200 | tee -a $OUT/who_scores.txt; sleep 2.5; shot teach_done
  qa hear who_me.wav; waitlog "wake: heard" 12; check "he can try it at once: that is he" $?; qa hear who_other.wav; waitlog "wake: taken for somebody else" 12; check "and that is not" $?; sleep 2; shot teach_tried
  ! logs | grep -q "talk:"; check "without starting a conversation" $?

  begin "whose voice"
  $A shell input keyevent 3; sleep 2
  owner who_me.wav; check "answers its owner" $?; waitlog "talk: listening" 14; check "and listens to him" $?; logs | grep "wake:" | cut -c40-260 | tee -a $OUT/who_scores.txt; sleep 1; qa stop; sleep 1
  stranger who_other.wav; check "another man is not answered" $?; logs | grep "wake:" | tail -1 | cut -c40-260 | tee -a $OUT/who_scores.txt
  stranger who_she.wav; check "nor is a woman" $?; logs | grep "wake:" | tail -1 | cut -c40-260 | tee -a $OUT/who_scores.txt
  stranger who_other.wav; check "nor the other man when he insists" $?
  owner who_me_asks.wav; waitlog "tool: open_app ok" 30; check "the name and a command in one breath" $?; logs | grep -E "wake:|who:|speed:" | cut -c40-260 | tee -a $OUT/who_scores.txt; quiet_now; $A shell input keyevent 3; sleep 1
  owner who_me.wav; waitlog "talk: listening" 14; sleep 0.5; clear; qa hear who_she_asks.wav; waitlog "who: somebody else is talking" 16; check "after his call somebody else's order is not carried out" $?; sleep 3; ! logs | grep -q "tool:"; check "not by the brain either" $?; logs | grep "who:" | cut -c40-200 | tee -a $OUT/who_scores.txt; qa stop; sleep 1

  begin "a film that knows his name"
  clear; qa hear who_film.wav; sleep 14; ! logs | grep -q "wake: heard"; check "a man in the film calls in vain" $?; waitlog "wake: heard" 12; check "the owner is heard over the film" $?; logs | grep "wake:" | cut -c40-260 | tee -a $OUT/who_scores.txt; qa stop; sleep 8

  begin "do you know me"
  clear; qa text "Познаваш ли ме?"; waitlog "talk: no need to think" 10; check "is asked in writing, and answers" $?; quiet_now
  begin "by word of mouth"
  clear; qa text "Слушай всички"; waitlog "tool: adjust_jarvis ok" 15; quiet_now; owner who_other.wav; check "answers everybody when he is told to" $?; qa stop; sleep 1
  clear; qa text "Слушай само мен"; waitlog "tool: adjust_jarvis ok" 15; quiet_now; stranger who_other.wav; check "and only him again" $?
  clear; qa talk; waitlog "talk: listening" 14; sleep 0.5; qa hear who_she_asks.wav; waitlog "tool: open_app ok" 25; check "whoever holds the phone and presses the button is answered" $?; quiet_now; $A shell input keyevent 3; sleep 1

  begin "the next day"
  restart; sleep 14; clear; stranger who_she.wav; check "remembers his voice after a restart" $?; owner who_me.wav; check "and answers it" $?; logs | grep -E "wake:|who:" | cut -c40-260 | tee -a $OUT/who_scores.txt; qa stop; sleep 1
  ! $A shell cat /data/data/$P/shared_prefs/vault.xml | grep -qE '"near"|"far"'; check "what he knows of the voice lies locked away" $?
  open_app --es page SETTINGS; sleep 5; for i in 1 2; do $A shell input swipe 540 1800 540 700 500; sleep 1.5; done; shot settings; $A shell input swipe 540 1700 540 900 500; sleep 1.5; shot settings
  open_app --es page NEWS; sleep 4; shot news; $A shell input keyevent 3; sleep 1
  T1=$($A shell dumpsys meminfo $P | grep -m1 "TOTAL PSS" | awk '{print $3}'); echo "memory with the voice model: $T1 KB" | tee -a $OUT/who_scores.txt
  begin "a cold"
  clear; for k in 1 2 3; do qa hear quiet.wav; sleep 1.5; qa hear who_other.wav; sleep 6; done; waitlog "who: the same voice for the third time" 5; check "notices that one and the same voice calls again and again" $?; shot was_it_you; notes_of | grep -q "|7004|"; check "and asks him whether it was he" $?
  clear; $A shell am startservice -n $P/.service.JarvisService -a was_me >/dev/null; waitlog "who: that was he after all" 10; check "one tap, and he is known like this too" $?; quiet_now 12; owner who_other.wav; check "and is answered from then on" $?; logs | grep "wake:" | cut -c40-260 | tee -a $OUT/who_scores.txt; qa stop; sleep 1
  clear; qa text "Забрави гласа ми"; waitlog "who: forgotten" 15; check "forgets it when he is told to" $?; quiet_now; owner who_other.wav; check "and then answers everybody" $?; qa stop

  begin "a lesson in the car"
  eyes_on; clear; open_app --es page TEACH; sleep 4; qa hear who_names_car.wav; waitlog "teach: peaks" 45; check "hears the name five times on the road as well" $?; sleep 1.5; shot car_line
  qa hear who_line_car.wav; waitlog "who: that is his voice now, sentence and all" 40; check "and learns the voice there" $?; logs | grep -E "teach:|who:" | cut -c40-200 | tee -a $OUT/who_scores.txt; sleep 2.5; shot car_done
  on_screen "макар че тук е шумно"; check "saying that it would do better in a quiet place" $?
  $A shell input keyevent 3; sleep 2; owner who_me.wav; check "at home he is known by it" $?; logs | grep "wake:" | tail -1 | cut -c40-260 | tee -a $OUT/who_scores.txt; sleep 1; qa stop; sleep 1
  stranger who_other.wav; check "and another man is not" $?; logs | grep "wake:" | tail -1 | cut -c40-260 | tee -a $OUT/who_scores.txt
  begin "half a sentence"
  clear; open_app --es page TEACH; sleep 4; qa hear who_names.wav; waitlog "teach: peaks" 40; sleep 1.5; qa hear one_breath.wav; waitlog "teach: the sentence:" 20; sleep 1; on_screen "Чух само част от него"; check "asks once more when he has heard only a part" $?; shot half
  for _ in 1 2 3 4; do qa hear one_breath.wav; waitlog "who: that is his voice now" 12 && break; done; logs | grep -q "who: that is his voice now"; check "but nobody has to read it for ever" $?; logs | grep -E "teach:|who:" | cut -c40-200 | tee -a $OUT/who_scores.txt; sleep 2; shot half_done
}

asks() { # words, what the model makes of the sound: he goes on talking, without calling anybody
  echo "$1" > $OUT/words; echo "$2" > $OUT/brain; waitlog "talk: listening" 25; sleep 0.5; clear; qa hear yes.wav; }

eyes() { # the camera that stays open
  open_app; sleep 2; rights; ready calm; $A shell input keyevent 3; sleep 1

  begin "what do I see"
  T0=$(date +%s); clear; qa text "Какво виждам в момента?"; waitlog "talk: no need to think: he wants me to look" 6; check "knows at once that the camera is meant" $?; waitlog "eye: open after" 15; check "the camera opens" $?; waitlog "eye: a look of" 10; check "and sees something" $?
  waitlog "ms of speech" 20; check "he says what it is" $?; echo "$(( $(date +%s) - T0 )) s until the answer" | tee -a $OUT/eyes_log.txt; sleep 0.6; shot eye; logs | grep -E "eye:|speed:" | cut -c40-200 | tee -a $OUT/eyes_log.txt
  grep -q "EYE .* with the words | he knows that it is open: True" $OUT/server.log; check "the picture has gone along with his words" $?
  waitlog "talk: listening" 25; check "goes on listening without being called" $?; sleep 0.6; shot eye_listening
  asks "А това вдясно?" sight; waitlog "eye: a look of" 12; check "the next question brings its own picture" $?; waitlog "speed: he fell silent" 25; check "and gets its answer" $?; sleep 0.5; shot eye_second; [ "$(grep -c 'EYE ' $OUT/server.log)" -ge 2 ] && ! grep -q "old pictures: [1-9]" $OUT/server.log; check "old pictures are not sent again" $?; grep "EYE " $OUT/server.log | tee -a $OUT/eyes_log.txt

  asks "Какво пише най-отзад?" farther; waitlog "tool: camera_view ok" 14; check "he steps closer by himself when he cannot read it" $?; waitlog "eye: a look of" 8; waitlog "ms of speech" 15; check "and answers from the new picture" $?; grep "EYE AGAIN" $OUT/server.log | tail -1 | tee -a $OUT/eyes_log.txt | grep -q "with this"; check "which has gone along with it" $?; sleep 0.5; shot eye_closer_himself

  begin "words to the camera"
  asks "Приближи" none; waitlog "tool: camera_view ok" 14; check "comes closer" $?; sleep 1; shot eye_closer
  asks "Обърни камерата" none; waitlog "tool: camera_view ok" 14; check "looks the other way" $?; sleep 3; shot eye_front
  asks "Снимай го" none; waitlog "tool: camera_view ok" 14; check "takes a photo" $?; $A shell content query --uri content://media/external/images/media --projection _display_name | grep -q "Jarvis_"; check "and it is in the gallery" $?
  asks "Между другото, Рени, ще ходим ли" none; sleep 8; waitlog "talk: listening" 12; check "what is said to somebody else does not end it" $?
  asks "Затвори" none; waitlog "eye: shut" 14; check "closes when he is told to" $?; as_usual; ! front | grep -q EyeActivity; check "and is gone" $?

  begin "he leaves"
  clear; qa text "Какво е това?"; waitlog "eye: open after" 15; waitlog "talk: listening" 30; check "opens for \"what is this\" too" $?; $A shell input keyevent 3; waitlog "eye: shut" 8; check "nothing looks on when he goes somewhere else" $?; quiet_now 10; check "and nobody waits for him" $?
  clear; qa text "Как изглеждам?"; waitlog "eye: open after" 15; check "looks at himself" $?; waitlog "talk: listening" 30; shot eye_mirror; $A shell input keyevent 4; waitlog "eye: shut" 8; check "the back button closes it" $?; quiet_now 10

  begin "the screen is something else"
  clear; qa text "Какво има на екрана?"; waitlog "tool: look_at_screen ok" 25; check "looks at the screen when he says so" $?; waitlog "ms of speech" 15; ! logs | grep -q "eye:"; check "and leaves the camera alone" $?; grep "SCREEN " $OUT/server.log | tail -1 | tee -a $OUT/eyes_log.txt; quiet_now

  begin "over the lock screen"
  lock 3; clear; qa text "Какво виждам?"; waitlog "eye: open after" 20; check "works on a locked phone" $?; waitlog "talk: listening" 30; sleep 0.5; shot eye_locked; echo "gemini" > /dev/null; asks "Затвори камерата" none; waitlog "eye: shut" 14; check "and closes there" $?; as_usual; unlock

  begin "in a live conversation"
  touch $OUT/live_eye; open_app; sleep 2; clear; qa live 1; qa talk; waitlog "live: ready" 12; sleep 4; qa hear open_settings.wav; waitlog "eye: open after" 25; check "a live conversation opens it too" $?; sleep 6; [ "$(grep -c 'LIVE EYE' $OUT/server.log)" -ge 3 ]; check "and sees through it all the time" $?; grep "LIVE EYE" $OUT/server.log | head -4 | tee -a $OUT/eyes_log.txt
  waitlog "eye: shut" 15; check "it goes with the conversation" $?; rm -f $OUT/live_eye; qa live 0; qa stop; sleep 2; $A shell input keyevent 3; sleep 1

  begin "without permission"
  $A shell pm revoke $P android.permission.CAMERA; sleep 3; open_app; sleep 9; $A shell input keyevent 3; sleep 1; clear; qa text "Какво виждам?"; sleep 5; shot eye_asks; front | grep -qi "permission"; check "asks for the camera when it is needed for the first time" $?
  $A shell input tap 540 1225; waitlog "eye: open after" 15; check "and goes on as soon as he may" $?; waitlog "speed: he fell silent" 25; check "without being asked again" $?; quiet_now 5; qa stop
}

misheard() { # his words, and what the light model makes of the same recording
  echo "$1" > $OUT/words; echo "$2" > $OUT/brain; clear; qa talk; waitlog "talk: listening" 20; sleep 0.4; qa hear yes.wav; }
as_usual() { rm -f $OUT/words $OUT/brain $OUT/pen; quiet_now 25; qa fresh; sleep 0.5; }
alarms() { logs | grep -c "clock: alarm: it is set"; }

road() { # behind the wheel: what he has really said counts, the map stays in front, and nobody sets an alarm that nobody has asked for
  open_app; sleep 2; rights; ready calm; stubs
  person "Рени" 0888111222; $A shell input keyevent 3; sleep 1

  begin "no alarms out of thin air"
  echo "gemini-3.5-flash-lite 3" > $OUT/slow; misheard "Светни ми малко" alarm; waitlog "is not what he has said, asking again in writing" 15; rm -f $OUT/slow; check "notices that nobody has asked for an alarm" $?; waitlog "tool: flashlight ok" 15; check "and does what he has really said" $?; [ "$(alarms)" = 0 ]; check "without an alarm" $?; quiet_now
  misheard "" alarm; waitlog "talk: no words in it" 15; check "nothing said, nothing done" $?; sleep 3; [ "$(alarms)" = 0 ]; check "no alarm from an empty recording" $?; qa stop; sleep 1
  misheard "" heard; waitlog "has heard some, and they fit" 15; check "when one of the two has heard nothing, the other one counts if it makes sense" $?; waitlog "tool: flashlight ok" 10; check "and it is done" $?; quiet_now
  misheard "Джарвис" alarm; waitlog "talk: he has only called" 15; check "his name alone is a call and not a command" $?; sleep 3; [ "$(alarms)" = 0 ]; check "no alarm from his name" $?; shot only_called; qa stop; sleep 1
  misheard "Сложи аларма, Джарвис" alarm; waitlog "set_alarm: nobody has asked for that" 15; check "an alarm without an hour is not set for midnight" $?; [ "$(alarms)" = 0 ]; check "it asks for the hour instead" $?; qa stop; sleep 1
  echo gone > $OUT/pen; misheard "Светни ми малко" alarm; waitlog "has written it down instead" 15; check "somebody else writes when the one who does only that is not to be had" $?; waitlog "tool: flashlight ok" 15; check "and his words count just the same" $?; [ "$(alarms)" = 0 ]; check "still no alarm" $?; quiet_now
  echo mute > $OUT/pen; misheard "" echo; waitlog "it has not heard him" 20; check "a note of ours is never taken for his words" $?; sleep 6; [ "$(alarms)" = 0 ]; check "and nothing is done on the strength of it" $?; qa stop; sleep 1
  qa fresh; misheard "" alarm; waitlog "set_alarm: nobody has asked for that" 15; check "midnight is doubted even when nobody could write down his words" $?; [ "$(alarms)" = 0 ]; check "no alarm" $?; qa stop; sleep 1
  qa fresh; misheard "" torch; waitlog "tool: flashlight ok" 15; check "without the one who writes everything else goes on as before" $?; as_usual
  echo new > $OUT/pen; misheard "Пусни фенерчето" torch; waitlog "ears: gemini-transcribe-1" 15; waitlog "words" 5; check "writes without the list of names when that is not wanted" $?; as_usual

  begin "I am driving"
  misheard "Шофирам" driver; waitlog "road: driving mode on" 15; check "one word is enough" $?; waitstub "waze: in front" 10; check "Waze is open" $?; ! logs | grep -q "tool: call"; check "and nobody looks for a driver among his contacts" $?; sleep 1.5; shot driving; quiet_now
  misheard "Изключи режим шофиране" which; waitlog "road: driving mode off" 15; check "and off again" $?; quiet_now; $A shell input keyevent 3; sleep 1
  misheard "Протокол шофиране" which; waitlog "road: driving mode on" 15; check "as a protocol, too" $?; quiet_now
  $A shell input keyevent 3; sleep 1; clear; qa text "Шофирам"; waitlog "road: driving mode on" 6; check "typed, without asking any model" $?; quiet_now

  begin "the way there"
  misheard "Закарай ме в Равда" navigate; waitstub "waze: NAVIGATING to 42.6" 25; check "Waze sets off instead of only searching" $?; logs | grep "world: the way" | cut -c40-160; sleep 1.5; shot on_the_way; quiet_now
  misheard "Закарай ме до кафе Синият пингвин" cafe; waitstub "waze: NAVIGATING to Кафе Синият пингвин" 30; check "what has to be searched for is found and pressed" $?; ! stublog | grep -q "waze: WRONG"; check "without pressing anything else" $?; quiet_now

  begin "his list, and back to the map"
  $A shell am force-stop com.spotify.music; $A shell am force-stop bg.gerdjika.stub.music; sleep 1
  misheard "Пусни плейлиста ми Summer Vibes 2023" song; waitstub "list playing: Summer Vibes 2023" 60; check "plays the list that he has named and not the one that was misheard" $?; waitlog "road: back to Waze" 15; check "then the map is back" $?; sleep 2; front | grep -q com.waze; check "Waze is in front" $?
  $A shell dumpsys media_session | grep -A 12 "com.spotify.music" | grep -q "state=PLAYING"; check "and the music plays on" $?; shot back_on_the_road; logs | grep "lists known" | cut -c40-160; quiet_now
  clear; misheard "Превърти песента" song; waitstub "next pressed" 12; check "the next song is one press of a button" $?; logs | grep -E "no need to think|speed:" | cut -c40-160; sleep 2; ! stublog | grep -qE "library|list opened|waze: covered"; check "no library is opened and the map stays where it is" $?; quiet_now
  clear; misheard "Пусни плейлиста Summer Vibes 2023" posne; waitstub "list playing: Summer Vibes 2023" 25; check "a list that is known starts at once" $?; waitlog "no need to think: play_music" 3; check "without a second thought" $?; waitlog "road: back to Waze" 15; check "and the map is back again" $?; quiet_now
  clear; misheard "Пусни плейлиста ми Непознат" song; waitlog "tool: play_music ok" 25; sleep 1; ! stublog | grep -qE "library|list opened"; check "a name that is on none of his shelves is a question and not a search" $?; waitlog "talk: listening" 15; check "and he listens for the answer" $?; shot which_list; qa stop; sleep 1

  begin "a message on the way"
  misheard "Пиши на Рене по Viber, че закъснявам с десет минути" reni; waitlog "guard: waiting for his yes" 20; check "finds Рени when it sounds like Рене" $?; clear; waitlog "talk: listening" 20; echo "Да" > $OUT/words; echo yes > $OUT/brain; sleep 0.4; qa hear yes.wav; waitstub "sent to" 25; check "the message is sent" $?; waitlog "road: back to Waze" 15; check "and then the map is back" $?; quiet_now

  begin "the journey is over"
  $A shell input keyevent 3; sleep 1; qa drive 1; clear; $A shell am broadcast -n bg.gerdjika.stub.music/bg.gerdjika.stub.Friend >/dev/null; waitlog "talk: listening for the answer" 40; check "reads a message aloud on the road" $?; qa stop; sleep 1
  $A shell am force-stop com.waze; sleep 1; qa arrived; clear; $A shell am broadcast -n bg.gerdjika.stub.music/bg.gerdjika.stub.Friend --es text "Стигна_ли" >/dev/null; waitlog "road: the journey is over" 20; check "notices by himself that he has arrived" $?; sleep 4; ! logs | grep -q "talk: listening for the answer"; check "and reads nothing aloud in his living room" $?; quiet_now

  begin "a clip that shows nobody its player"
  qa drive 0; $A shell settings put global tube_hidden 1; $A shell am force-stop bg.gerdjika.stub.tube; $A shell am force-stop com.spotify.music; $A shell input keyevent 3; sleep 1; rm -f $OUT/words $OUT/brain
  clear; qa text "Пусни видео за торнадо"; waitstub "tube can be heard" 30; check "a clip is on" $?; waitlog "music: playing" 15; quiet_now
  misheard "Спри клипа" stop_clip; waitstub "tube has stopped for good" 15; check "stops when he says so" $?; quiet_now; sleep 2; $A logcat -d -s Stub:V | tail -3 | grep -q "tube goes on" && false; ! $A logcat -d -s Stub:V | sed -n '/stopped for good/,$p' | grep -q "tube goes on"; check "and does not begin again by itself" $?
  misheard "Пусни клипа" go_on; waitstub "play video pressed" 15; check "goes on when he wants it to" $?; quiet_now
  $A shell settings put global tube_hidden 0; as_usual

  begin "a weak signal"
  qa narrow 1; misheard "Пусни фенерчето" torch; waitlog "tool: flashlight ok" 15; check "a packed recording is understood" $?; grep "PEN" $OUT/server.log | tail -1 | cut -c1-140 | tee -a $OUT/road_sizes.txt; grep "PEN" $OUT/server.log | tail -1 | grep -q "audio/aac"; check "it is sent packed" $?; as_usual
  echo no > $OUT/packed; misheard "Светни ми малко" torch; waitlog "from now on it goes as it is" 15; check "notices that nobody wants a packed recording" $?; waitlog "tool: flashlight ok" 15; check "and sends it once more as it is" $?; rm -f $OUT/packed; qa narrow 0; as_usual
  echo lazy > $OUT/pen; misheard "Светни ми малко" torch; waitlog "tool: flashlight ok" 6; check "does not wait for his words when what is to be done is harmless" $?; as_usual

  begin "learning his lists"
  $A shell input keyevent 3; clear; qa text "Запомни плейлистите ми"; waitlog "lists known in Spotify, that is all of them" 60; check "leafs through his library once and knows them all" $?; ! stublog | grep -qE "list opened|playing|WRONG"; check "without playing anything" $?; quiet_now
}

locked() { # the phone lies there locked with a PIN: what he does all the same, and what waits for a finger
  open_app; sleep 2; rights; ready calm; stubs; eyes_on; person "Рени Вайбър" 0888765001; person "Мария Иванова" 0888123456
  asked() { logs | grep -q "lock: waiting for his finger"; }
  top() { $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | tee -a $OUT/locked_front.txt | grep -qi "$1"; }
  keep() { logs | grep -E " (lock|music|clock|chat|guard|tool|talk):" | cut -c32-230 >> $OUT/locked_story.txt; echo "--" >> $OUT/locked_story.txt; }

  begin "a switch on the open phone"
  $A shell settings put secure sysui_qs_tiles "internet,bt,flashlight,dnd,rotation"; $A shell input keyevent 3; sleep 2; B=$($A shell settings get global bluetooth_on | tr -d '\r'); [ "$B" = 1 ] && W="Изключи" || W="Включи"; clear; qa text "$W Bluetooth"; waitlog "tool: switch_setting" 25; logs | grep "phone:" | cut -c30-900 | tee -a $OUT/locked_switch.txt; [ "$($A shell settings get global bluetooth_on | tr -d '\r')" != "$B" ]; check "moves ($B)" $?; quiet_now

  begin "nothing to unlock"
  $A shell input keyevent 3; sleep 1; lock
  clear; qa text "Направи ми аларма за седем и пет"; waitlog "clock: alarm: it is set" 25; check "an alarm" $?; ! asked; check "without a finger" $?; keep; quiet_now
  clear; qa text "Кога ми е алармата?"; waitlog "tool: show_alarms ok" 15; check "tells when it will ring" $?; ! asked; check "without a finger" $?; keep; quiet_now
  clear; qa text "Таймер за десет минути"; waitlog "tool: set_timer ok" 25; check "a timer" $?; ! asked; check "without a finger" $?; keep; quiet_now
  $A shell am force-stop bg.gerdjika.stub.music; $A shell am force-stop com.spotify.music; clear; qa text "Пусни я в Spotify"; waitlog "has woken up behind the lock screen" 20; check "a sleeping player wakes up where nobody sees it" $?
  waitstub "search from outside" 10; sleep 1.5; top AssistActivity; check "his own screen stays in front" $?; waitlog "music: playing" 20; check "and the song is on" $?; shot song; ! asked; check "without a finger" $?; keep; stublog | cut -c30-200 >> $OUT/locked_story.txt; sleep 3; $A shell dumpsys media_session | grep -A 12 "com.spotify.music" | grep -q "state=PLAYING"; check "it goes on after the conversation" $?; quiet_now
  clear; qa text "Спри музиката след половин час"; waitlog "tool: media ok" 15; check "and does what it is told" $?; ! asked; check "without a finger" $?; quiet_now; $A shell am force-stop com.spotify.music

  begin "nobody behind the lock screen plays it, so he does"
  mine() { $A shell dumpsys media_session | grep -A 14 "Jarvis jukebox\|Jarvis radio" | grep -m1 -oE "state=[A-Z]+\([0-9]\)|state=[A-Z]+"; }
  $A shell am force-stop bg.gerdjika.stub.music; qa behind deaf; $A shell input keyevent 223; sleep 2; clear; qa text "Пусни Back in Black"; waitlog "jukebox: it plays after" 25; check "a song starts on the locked phone" $?; ! asked; check "without a finger" $?
  waitlog "music: playing above the lock screen" 5; check "and he knows it" $?; top JukeboxActivity; check "above the lock screen" $?; logs | grep "jukebox:" | cut -c40-170 | tee -a $OUT/locked_story.txt; quiet_now; sleep 2; shot jukebox
  $A shell dumpsys window | grep -E "mShowingLockscreen|isKeyguardShowing|KeyguardShowing|mDreamingLockscreen" | head -3 | tee -a $OUT/locked_story.txt; mine | tee -a $OUT/locked_story.txt | grep -q PLAYING; check "it goes on after the conversation" $?; for _ in 1 2 3 4 5 6 7 8; do logs | grep -q "more to come" && break; sleep 1; done; logs | grep -q "more to come"; check "and more of the kind is waiting" $?
  clear; qa text "Какво свири"; waitlog "tool: media ok" 15; check "he can say what it is" $?; sleep 1; shot jukebox_talk; quiet_now; sleep 2; mine | grep -q PLAYING; check "and it waits only for as long as they talk" $?
  T1=$($A shell dumpsys media_session | grep -A 20 "Jarvis jukebox" | grep -m1 -oE "description=.*" | cut -c1-80); clear; qa text "Следващата"; waitlog "tool: media ok" 15; quiet_now; sleep 4; T2=$($A shell dumpsys media_session | grep -A 20 "Jarvis jukebox" | grep -m1 -oE "description=.*" | cut -c1-80); echo "$T1 | $T2" | tee -a $OUT/locked_story.txt; [ -n "$T2" ] && [ "$T1" != "$T2" ]; check "the next song" $?
  clear; qa text "Спри музиката"; waitlog "tool: media ok" 15; quiet_now; sleep 4; mine | tee -a $OUT/locked_story.txt | grep -q PAUSED; check "stops when he says so" $?; shot jukebox_paused
  clear; qa text "Продължи музиката"; quiet_now; sleep 3; mine | grep -q PLAYING; check "and goes on" $?; clear; $A shell input keyevent 223; waitlog "jukebox: out of sight, so it falls silent" 10; check "falls silent when the screen goes dark, as YouTube wishes" $?; sleep 1; ! mine | grep -q PLAYING; check "and stays so" $?
  qa jukebox; sleep 1; touch $OUT/refuses; clear; qa text "Пусни Back in Black"; waitlog "jukebox: it plays after" 30; check "another recording when the first may not be shown outside YouTube" $?; logs | grep "jukebox:" | cut -c40-170 | tee -a $OUT/locked_story.txt; logs | grep -q "jukebox: error 150"; check "which it was" $?; rm -f $OUT/refuses; quiet_now
  tap_text "Затвори" 1; sleep 2; ! top JukeboxActivity; check "a finger closes it" $?

  begin "two claps, and he is welcomed home"
  qa jukebox; $A shell input keyevent 223; sleep 3; qa claps home; clear; qa hear claps.wav; waitlog "claps: two, and he comes" 12; check "he hears them on a locked phone" $?; waitlog "lock: read_notifications is private and is left out" 20; check "his letters are left out" $?; waitlog "jukebox: it plays after" 30; check "and the song starts" $?; ! asked; check "without a finger" $?; logs | grep -E "jukebox:|lock:|music:" | cut -c40-170 | tee -a $OUT/locked_story.txt; qa claps off; quiet_now; qa jukebox; sleep 1

  begin "a song that lies in this phone"
  $A shell pm grant $P android.permission.READ_MEDIA_AUDIO; python3 -c "
import wave,struct,math
w=wave.open('$OUT/song.wav','wb'); w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000)
w.writeframes(b''.join(struct.pack('<h',int(2500*math.sin(i*.12)*(1+math.sin(i*.0004)))) for i in range(16000*70))); w.close()"
  $A push $OUT/song.wav "/sdcard/Music/AC_DC - Back In Black (320).wav" >/dev/null; rm -f $OUT/song.wav; $A shell content call --uri content://media --method scan_volume --arg external_primary >/dev/null 2>&1; sleep 3
  $A shell input keyevent 223; sleep 2; clear; qa text "Пусни Back in Black"; waitlog "radio: playing a song from this phone" 25; check "is played from there" $?; ! asked; check "without a finger" $?; quiet_now; $A shell input keyevent 223; sleep 4; $A shell dumpsys power | grep -m1 mWakefulness= | tee -a $OUT/locked_story.txt; mine | tee -a $OUT/locked_story.txt | grep -q PLAYING; check "and the screen may be dark" $?
  clear; qa text "Спри музиката"; waitlog "tool: media ok" 15; quiet_now; sleep 2; mine | grep -q PAUSED; check "stops when he says so" $?; $A shell rm -f "/sdcard/Music/AC_DC*"; $A shell content call --uri content://media --method scan_volume --arg external_primary >/dev/null 2>&1

  begin "which players listen behind the lock screen"
  qa behind ""; $A shell am force-stop bg.gerdjika.stub.music; $A shell am force-stop com.spotify.music; $A shell input keyevent 223; sleep 2; clear; qa text "Пробвай плейърите"; waitlog "tool: play_music ok" 90; check "he tries them all" $?; logs | grep "music:" | cut -c40-200 | tee -a $OUT/locked_story.txt; logs | grep -q "behind the lock screen: "; check "and remembers it" $?; sleep 2; shot players; quiet_now 40
  $A shell am force-stop bg.gerdjika.stub.music; $A shell am force-stop com.spotify.music; $A shell input keyevent 223; sleep 2; clear; qa text "Пусни Back in Black"; waitlog "tool: play_music ok" 30; check "the next song goes to one that does" $?; logs | grep -E "music:|jukebox:" | cut -c40-200 | tee -a $OUT/locked_story.txt; ! asked; check "without a finger" $?; quiet_now; qa text "Спри музиката"; quiet_now; $A shell am force-stop bg.gerdjika.stub.music; $A shell am force-stop com.spotify.music

  begin "the same with YouTube itself"                                     # to look at, and for the diary: what others may do is not for this exam to say
  qa jukebox; qa behind deaf; qa stub 0; $A shell input keyevent 223; sleep 2; clear; qa text "Пусни Back in Black"; waitlog "jukebox: it plays after" 25; sleep 5; shot jukebox_youtube; logs | grep -E "jukebox:|music:" | cut -c40-200 | tee -a $OUT/locked_story.txt; quiet_now; sleep 4; shot jukebox_youtube_later; mine | tee -a $OUT/locked_story.txt; qa stub 1; qa stop; qa jukebox; $A shell input keyevent 223; sleep 2

  begin "nothing to unlock, once more"
  $A shell settings put secure sysui_qs_tiles "internet,bt,flashlight,dnd,rotation"; sleep 2; B=$($A shell settings get global bluetooth_on | tr -d '\r'); [ "$B" = 1 ] && W="Изключи" || W="Включи"; clear; qa text "$W Bluetooth"; sleep 2; shot switching; sleep 2; shot switching; waitlog "tool: switch_setting" 25; logs | grep "phone:" | cut -c30-900 | tee -a $OUT/locked_switch.txt; sleep 1; shot switch; [ "$($A shell settings get global bluetooth_on | tr -d '\r')" != "$B" ]; check "a switch in the quick settings ($B)" $?; ! asked; check "without a finger" $?; keep; quiet_now
  clear; qa text "Отвори камерата"; waitlog "tool: open_app ok" 20; check "the camera" $?; ! asked; check "without a finger" $?; sleep 4; top camera; check "it stands over the lock screen" $?; shot camera; keep; $A shell input keyevent 4; sleep 1; quiet_now

  begin "something to look at takes one finger"
  # now and then the lock screen is still making room for him and drops the question by itself; then it is asked again, as he would do
  for _ in 1 2 3; do $A shell input keyevent 223; sleep 2; clear; qa text "Отвори Spotify"; waitlog "lock: waiting for his finger" 20; X=$?; waitlog "speed: first sound" 10; Y=$?; sleep 3; logs | grep -q "lock: he has waved it away" || break; sleep 8; done
  check "asks for it" $X; check "aloud" $Y; shot finger; finger; waitlog "lock: open after" 10; check "sees that it has come" $?; waitlog "tool: open_app ok" 10; sleep 2; top com.spotify.music; check "and goes on by himself" $?; keep; quiet_now
  $A shell input keyevent 3; sleep 1; $A shell input keyevent 223; sleep 2; clear; qa text "Отвори Spotify"; waitlog "lock: waiting for his finger" 20; sleep 2; $A shell input keyevent 4; waitlog "tool: open_app" 1; waitlog "lock: " 45; waitlog "lock: he has waved it away" 40 || waitlog "lock: nobody has unlocked it" 5; check "without one he lets it be" $?; ! top com.spotify.music; check "and nothing has been opened" $?; keep; quiet_now

  begin "what is private"
  $A shell am broadcast -f 0x20 -n bg.gerdjika.stub.music/bg.gerdjika.stub.Friend >/dev/null; sleep 2; $A shell input keyevent 223; sleep 2
  clear; qa text "Прочети ми съобщенията"; waitlog "lock: waiting for his finger" 20; check "his messages wait for his finger" $?; sleep 1.5; shot private; ! logs | grep -q "tool: read_notifications"; check "and are not touched before" $?; finger; waitlog "tool: read_notifications ok" 15; check "then he reads them without being asked again" $?; keep; quiet_now
  $A shell input keyevent 3; sleep 1; $A shell input keyevent 223; sleep 2; clear; qa text "Личните неща и на заключен екран"; waitlog "lock: waiting for his finger" 20; check "nobody else can switch that off" $?; sleep 2.5; finger; waitlog "guard: waiting for his yes" 15; check "he asks once more" $?; shot private_ask; reply yes.wav "guard: he says yes"; waitlog "tool: confirm ok" 10; check "and then does as he is told" $?; keep; quiet_now
  $A shell input keyevent 3; sleep 1; $A shell input keyevent 223; sleep 2; clear; qa text "Прочети ми съобщенията"; waitlog "tool: read_notifications ok" 20; check "from then on he reads them at once" $?; ! asked; check "without a finger" $?; keep; quiet_now
  clear; qa text "Прати SMS на Мария"; reply yes.wav "guard: he says yes"; waitlog "chat: sms of" 30; logs | grep -q "chat: sms of .*: gone"; check "and sends a text message" $?; ! asked; check "without a finger" $?; keep; quiet_now
  clear; qa text "Отговори на Димитър"; reply yes.wav "guard: he says yes"; waitstub "answer received" 15; check "answers through the notification, in whatever app it was" $?; ! asked; check "without a finger" $?; keep; quiet_now
  clear; qa text "пиши на Рени по Viber, че закъснявам"; reply yes.wav "guard: he says yes"; waitlog "lock: waiting for his finger" 20; check "a chat that has to be opened asks for it after the yes" $?; sleep 2.5; finger; waitstub "sent to +359888765001: Закъснявам с десет минути" 30; check "and the message goes out" $?; keep; quiet_now
  qa private 0

  begin "what he has arranged himself"
  $A shell am broadcast -f 0x20 -n bg.gerdjika.stub.music/bg.gerdjika.stub.Friend >/dev/null; $A shell input keyevent 3; sleep 1; $A shell input keyevent 223; sleep 2; clear; qa order "Прочети ми съобщенията"; waitlog "tool: read_notifications ok" 30; check "is done on a locked phone too" $?; ! asked; check "without a finger" $?; keep; quiet_now 40
  clear; qa text "Прочети ми съобщенията"; waitlog "lock: waiting for his finger" 20; check "but only that" $?; qa stop; sleep 1
  unlock

  begin "a phone without a PIN"
  $A shell locksettings set-disabled false; $A shell input keyevent 223; sleep 2; clear; qa text "Отвори Spotify"; waitlog "it is not really locked, moving it aside" 20; check "sees that nothing is really locked" $?; waitlog "lock: open after" 10; check "moves the lock screen aside himself" $?; sleep 2; top com.spotify.music; check "and opens the app" $?; keep; shot swipe; quiet_now
  $A shell input keyevent 3; sleep 1; $A shell input keyevent 223; sleep 2; clear; qa text "Прочети ми съобщенията"; waitlog "tool: read_notifications ok" 20; check "and keeps nothing from him" $?; ! asked; check "without a finger" $?; keep; quiet_now; $A shell input keyevent 224; $A shell input keyevent 82; sleep 1; $A shell locksettings set-disabled true
}

board() { # his board on the home screen
  open_app; sleep 2; rights; ready calm; stubs; eyes_on; $A shell input keyevent 3; sleep 1
  T=$(( ($($A shell date +%s | tr -d '\r') / 1800 + 4) * 1800000 ))                       # some two hours ahead
  $A shell "content insert --uri 'content://com.android.calendar/calendars?caller_is_syncadapter=true&account_name=me&account_type=LOCAL' --bind account_name:s:me --bind account_type:s:LOCAL --bind name:s:me --bind calendar_displayName:s:me --bind calendar_access_level:i:700 --bind ownerAccount:s:me --bind visible:i:1 --bind sync_events:i:1"
  CAL=$($A shell content query --uri content://com.android.calendar/calendars --projection _id | tail -1 | sed 's/.*_id=//' | tr -d '\r'); echo "calendar $CAL"
  entry() { $A shell "content insert --uri content://com.android.calendar/events --bind calendar_id:i:$CAL --bind title:s:'$1' --bind dtstart:l:$2 --bind dtend:l:$(($2 + 5400000)) --bind eventTimezone:s:Europe/Sofia"; }
  entry "Лекция по микроикономика" $T; entry "Снимки в центъра" $((T + 10800000))
  hung() { $A shell dumpsys appwidget | tr -d '\r' | sed -n '/^Widgets:/,/^Hosts:/p' | grep -c "BoardWidget"; }
  press() { local b; b=$(ui | python3 ci/qa/where.py "$1") && { $A shell input tap $b; return 0; }; echo "not here: $1"; return 1; }           # a home screen is not a page that one scrolls
  aside() { $A shell input keyevent 3; sleep 2; on_screen "$1" || { $A shell input swipe 950 1150 120 1150 180; sleep 2; }; }          # the home screen has several pages, and after a change of clothes it is back on the first one
  see() { local end=$(( $(date +%s) + $2 )); while [ $(date +%s) -le $end ]; do on_screen "$1" && return 0; sleep 0.8; done; echo "never on the screen: $1"; return 1; }

  begin "the page on which he sets it up"
  clear; open_app --es page BOARD; waitlog "board: looked: 2 things ahead, the sky is known" 25; check "it hangs there with what comes next" $?; sleep 4; shot page
  for S in "4 × 1" "4 × 3" "2 × 2" "1 × 1"; do tap_text "$S" 1; sleep 2; shot size; done; tap_text "4 × 2" 1; sleep 1
  tap_text "Прозрачен" 3; sleep 1; tap_text "Шофирам" 1 || $A shell input swipe 540 900 540 1300 300; sleep 1; for _ in 1 2 3 4; do $A shell input swipe 540 700 540 1900 200; sleep 0.4; done; sleep 1; shot glass; on_screen "Шофирам"; check "another button takes its place" $?
  for _ in 1 2; do $A shell input swipe 540 1700 540 900 300; done; sleep 1; tap_text "Шофирам" 2; tap_text "Музика" 1; tap_text "Плътен" 3; sleep 1; for _ in 1 2 3 4; do $A shell input swipe 540 700 540 1900 200; sleep 0.4; done; sleep 1; shot page_again

  begin "it moves in"
  clear; tap_text "Сложи го на екрана" 1; waitlog "the home screen has been asked to take it in" 6; check "one button, and the home screen is asked" $?; sleep 3; shot asked
  for B in "Add to home screen" "Add automatically" "ADD AUTOMATICALLY" "Add"; do tap_text "$B" 1 && break; done; sleep 4; [ "$(hung)" -ge 1 ]; check "it hangs on the home screen" $?
  $A shell settings put system time_12_24 24; $A shell input keyevent 3; sleep 4; see "Лекция по микроикономика" 15; check "what comes next is written on it" $?; see "НА ЛИНИЯ" 5; check "and that he is there" $?; shot home; $A shell dumpsys appwidget | tr -d '\r' | grep -A 14 "BoardWidget" | head -60 > $OUT/board_widget.txt

  begin "what a finger does"
  clear; press "Говори с Джарвис"; waitlog "board: touched: orb" 8; check "the orb calls him" $?; waitlog "talk: listening" 15; check "and he listens" $?; see "СЛУШАМ ВИ" 4; check "the board says so" $?; shot listening
  sleep 0.4; qa hear one_breath.wav; waitlog "tool: weather ok" 25; check "hears him" $?; shot working; quiet_now 30; see "НА ЛИНИЯ" 12; check "and is at rest again" $?; bar_gone 16
  clear; press "Фенерче"; waitlog "board: touched: torch" 8; see "Угаси" 6; check "one touch and there is light" $?; $A shell dumpsys media.camera | grep -iE "torch" | head -5 | tee -a $OUT/board_widget.txt; shot torch; ! logs | grep -q "ms of speech"; check "without a word" $?; press "Угаси"; see "Фенерче" 6; check "another one puts it out" $?
  clear; press "Музика"; waitlog "no need to think: play_music" 10; check "music without a second thought" $?; waitlog "music: playing" 25; check "it plays" $?; quiet_now; sleep 1; $A shell input keyevent 3; sleep 2; see "Пауза" 12; check "then the same button stops it" $?; shot music; clear; press "Пауза"; waitlog "tool: media ok" 10; check "and so it does" $?; see "Музика" 10; check "and is what it was" $?
  press "Писане"; sleep 3; front | grep -q "$P/.ui.MainActivity"; check "one of them is for writing" $?; shot write; $A shell input keyevent 4; sleep 1; $A shell input keyevent 3; sleep 2

  begin "it keeps up with the day"
  entry "Зъболекар" $((T - 3600000)); see "Зъболекар" 15; check "a new entry comes by itself" $?; shot entry
  $A shell cmd uimode night yes >/dev/null; sleep 3; aside "Зъболекар"; see "Зъболекар" 6; check "by night as by day" $?; shot night; $A shell cmd uimode night no >/dev/null; sleep 3

  begin "he has been sent away"
  open_app --es page SETTINGS; sleep 5; for _ in $(seq 1 16); do $A shell input swipe 540 1800 540 450 260; sleep 0.5; done; sleep 1; tap_text "Спри Джарвис напълно" 3; sleep 2; aside "СПРЯН"; see "СПРЯН" 8; check "the board says so" $?; shot away
  press "Джарвис е спрян"; sleep 3; front | grep -q "$P/.ui.MainActivity"; check "and the orb leads to where he is called back" $?; $A shell input keyevent 3; sleep 1
}

pulls() { # only on demand: does the phone ever take the orb for its own "back"
  open_app; sleep 2; rights; ready calm; stubs; eyes_on; $A shell input keyevent 3; sleep 4
  for i in $(seq 1 14); do Y=$(ui | python3 ci/qa/where.py "Джарвис"); clear; [ "${Y%% *}" -gt 540 ] && T=300 || T=800; $A shell input swipe $Y $T $((900 + 60 * i)) $((400 + 50 * (i % 5))); sleep 2; echo "$i from $Y towards $T: now $(ui | python3 ci/qa/where.py "Джарвис"); $(logs | grep "orb:" | cut -c40-140 | tr '\n' ';')"
    [ $((i % 4)) = 0 ] && { $A shell monkey -p bg.gerdjika.stub.bank 1 >/dev/null 2>&1; sleep 3; $A shell input keyevent 3; sleep 3; }; done | tee $OUT/pulls.txt
  $A shell dumpsys window displays | grep -iE "exclusion" | head -5 | tee -a $OUT/pulls.txt; $A shell dumpsys activity service com.android.systemui 2>/dev/null | grep -A40 "EdgeBackGestureHandler" | head -60 | tee -a $OUT/pulls.txt
  true; check "pulled" $?
  $A shell input keyevent 3; sleep 3; Y=$(ui | python3 ci/qa/where.py "Джарвис"); clear; $A shell input swipe $Y $Y 900; waitlog "page: the writing field is open" 15; check "held, it lets one write" $?; sleep 2; shot orb_write
  clear; $A shell input text "hello"; sleep 1; $A shell input tap 974 1420; waitlog "talk: written" 25; check "and he answers in writing" $?; sleep 1.5; ! logs | grep -q "speed: first sound"; check "without a sound" $?; shot orb_written; logs | tail -12 | cut -c20-200 | tee -a $OUT/pulls.txt
}

rings() { # the phone's own alarm and its calls: things that ring by themselves
  open_app; sleep 2; rights; ready calm; stubs; eyes_on; person "Рени Вайбър" 0888765001
  ring_volume() { $A shell cmd media_session volume --stream 2 --get 2>/dev/null | grep -oE "volume is [0-9]+" | grep -oE "[0-9]+"; }

  begin "over the song of the alarm"
  $A shell input keyevent 3; sleep 1; clear; qa text "Направи ми аларма след малко"; waitlog "clock: alarm: it is set" 25; check "an alarm of the phone's own clock" $?; waitlog "and so shall I" 5; check "he knows when it will ring" $?; quiet_now
  $A shell locksettings set-pin 1234 >/dev/null 2>&1; $A shell input keyevent 223; sleep 2; clear
  waitlog "rooster: the alarm is ringing" 140; check "is there when it rings" $?; sleep 3; shot alarm_rings; front | tee -a $OUT/rings_front.txt
  waitlog "ms of speech" 25; check "and speaks over it" $?; sleep 1; shot alarm_speaks; $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | tee -a $OUT/rings_front.txt | grep -qi clock; check "the alarm keeps its own screen" $?
  waitlog "talk: listening" 40; check "waits for a word from the bed" $?; $A shell dumpsys audio | grep -iE "duck|USAGE_ALARM" | head -12 | tee $OUT/rings_audio.txt
  qa hear no.wav; waitlog "rooster: the alarm is put off" 25; check "puts it off when asked to" $?; logs | grep "rooster:" | cut -c40-240 | tee -a $OUT/rings_rooster.txt; sleep 3; shot alarm_later
  $A shell input keyevent 224; $A shell input keyevent 82; sleep 1; $A shell input text 1234; $A shell input keyevent 66; sleep 1; $A shell locksettings clear --old 1234 >/dev/null 2>&1; sleep 1; $A shell input keyevent 3; sleep 1; quiet_now
  clear; qa text "Направи ми аларма след малко"; waitlog "clock: alarm: it is set" 25; quiet_now; clear; waitlog "rooster: the alarm is ringing" 140; check "the same with the phone in his hand" $?; waitlog "talk: listening" 45; shot alarm_in_hand
  qa hear yes.wav; waitlog "rooster: the alarm is off" 25; check "stops it when he is up" $?; logs | grep "rooster:" | cut -c40-240 | tee -a $OUT/rings_rooster.txt; sleep 4; ! $A shell dumpsys audio | grep -E "state:started" | grep -q "USAGE_ALARM"; check "nothing sounds any more" $?; quiet_now
  grep "ALARM" $OUT/server.log | tee -a $OUT/rings_rooster.txt | grep -q "offered: True"; check "the model is told what is ringing" $?

  begin "a word in his sleep"
  $A shell input keyevent 3; sleep 1; clear; qa text "Направи ми аларма след малко"; waitlog "clock: alarm: it is set" 25; quiet_now
  $A shell locksettings set-pin 1234 >/dev/null 2>&1; $A shell input keyevent 223; sleep 2; clear
  waitlog "rooster: the alarm is ringing" 140; waitlog "talk: listening" 45; sleep 0.5; echo "I hit the sack, wake up now, get up and stop it" > $OUT/words; qa hear open_settings.wav; waitlog "rooster: that was the song" 25; check "the song cannot stop its own alarm" $?; rm -f $OUT/words; sleep 1; qa hear yes.wav; waitlog "rooster: the alarm is off" 150; check "he can" $?
  waitlog "we shall see whether he is up" 15; check "a word is not yet a man on his feet" $?; quiet_now; clear; qa vigil; waitlog "rooster: is he up?" 12; check "so he asks" $?; waitlog "talk: listening" 20; quiet_now 40; sleep 1
  clear; qa vigil; waitlog "rooster: no sign of life: the alarm rings again" 60; check "without an answer the alarm gets another turn" $?; logs | grep "rooster:" | cut -c40-240 | tee -a $OUT/rings_rooster.txt; clear
  waitlog "rooster: the alarm is ringing" 140; check "and it does ring" $?; waitlog "talk: listening" 45; sleep 0.5; qa hear yes.wav; waitlog "rooster: the alarm is off" 40; quiet_now; clear; qa vigil; waitlog "talk: listening" 30; sleep 0.5; qa hear yes.wav; waitlog "rooster: he is up" 25; check "one yes and he is left in peace" $?
  logs | grep "rooster:" | cut -c40-240 | tee -a $OUT/rings_rooster.txt; quiet_now
  $A shell input keyevent 224; $A shell input keyevent 82; sleep 1; $A shell input text 1234; $A shell input keyevent 66; sleep 1; $A shell locksettings clear --old 1234 >/dev/null 2>&1; sleep 1; $A shell input keyevent 3; sleep 1; quiet_now

  begin "who is calling"
  $A shell input keyevent 3; sleep 1; V=$(ring_volume); clear; $A emu gsm call 0888765001 >/dev/null; waitlog "call: somebody is calling" 20; check "hears the call" $?; waitlog "call: the ringtone steps back" 10; check "the ringtone steps back" $?
  waitlog "ms of speech" 20; check "says who it is" $?; sleep 1; shot call; waitlog "talk: listening" 20; sleep 0.5; qa hear yes.wav; waitlog "call: answered" 20; check "answers when told to" $?; sleep 2; shot call_answered
  $A shell dumpsys telecom | grep -qE "state=ACTIVE|: ACTIVE|ACTIVE,"; check "the line is open" $?; logs | grep "call:" | cut -c40-220 | tee -a $OUT/rings_calls.txt; $A emu gsm cancel 0888765001 >/dev/null; sleep 3
  [ "$(ring_volume)" = "$V" ]; check "the ringtone is as loud as it was ($V)" $?
  $A shell input keyevent 3; sleep 2; clear; $A emu gsm call 0888765001 >/dev/null; waitlog "talk: listening" 40; sleep 0.5; qa hear no.wav; waitlog "call: declined" 20; check "declines when told to" $?; logs | grep "call:" | cut -c40-220 | tee -a $OUT/rings_calls.txt; $A emu gsm cancel 0888765001 >/dev/null; sleep 3; quiet_now; [ "$(ring_volume)" = "$V" ]; check "and the ringtone comes back" $?
  $A shell input keyevent 3; sleep 2; clear; $A emu gsm call 0888765001 >/dev/null; waitlog "talk: listening" 40; tap_text "Откажи" 1; waitlog "call: declined" 15; check "a finger will do too" $?; $A emu gsm cancel 0888765001 >/dev/null; sleep 2; quiet_now
  $A shell input keyevent 3; sleep 2; clear; $A emu gsm call 0888765001 >/dev/null; waitlog "talk: listening" 40; $A emu gsm cancel 0888765001 >/dev/null; sleep 3; qa ping; sleep 0.5; logs | grep "qa: ping" | tail -1 | grep -qE "phase=(IDLE|OFF)"; check "falls silent when the caller gives up" $?

  begin "a call inside another app"
  app_calls() { $A shell am broadcast -f 0x20 -n com.viber.voip/bg.gerdjika.stub.Ringer --es who "'Рени Вайбър'" >/dev/null; }
  $A shell input keyevent 3; sleep 2; clear; app_calls; waitlog "call: somebody is calling, in Viber" 15; check "hears a call in Viber" $?; waitlog "talk: listening" 40; shot app_call; sleep 0.5; qa hear yes.wav
  waitlog "call: answered" 25; check "answers it through the button of the app itself" $?; stublog | grep -q "app call: answered"; check "and the app was allowed to open its screen" $?; sleep 1; shot app_call_open; logs | grep "call:" | cut -c40-220 | tee -a $OUT/rings_calls.txt
  $A shell input keyevent 4; sleep 1; $A shell am force-stop com.viber.voip; sleep 2; $A shell input keyevent 3; sleep 1; quiet_now
  clear; app_calls; waitlog "talk: listening" 40; sleep 0.5; qa hear no.wav; waitlog "call: declined" 20; stublog | grep -q "app call: declined"; check "and declines one" $?; sleep 2; quiet_now

  begin "the small orb"
  $A shell input keyevent 3; sleep 3; shot orb; on_screen "Джарвис"; check "it is there above other apps" $?; $A shell cmd notification list 2>/dev/null | tr -d '\r' > $OUT/rings_notes.txt; logs | grep "notes: put" | cut -c40-160 | tee -a $OUT/rings_notes.txt; ! grep "AlertWindow" $OUT/rings_notes.txt; check "and Android makes no remark about it" $?; clear; tap_text "Джарвис" 1; waitlog "orb: touched" 5; check "one touch" $?; waitlog "talk: listening" 15; check "and he listens" $?; qa stop; sleep 3
  $A shell monkey -p bg.gerdjika.stub.bank 1 >/dev/null 2>&1; sleep 4; ! on_screen "Джарвис"; check "not in a bank" $?; shot orb_bank; $A shell input keyevent 3; sleep 3; on_screen "Джарвис"; check "and back outside of it" $?
  Y=$(ui | python3 ci/qa/where.py "Джарвис"); clear; $A shell input swipe $Y $Y 900; waitlog "orb: held" 6; waitlog "page: the writing field is open" 15; check "held a little longer it lets one write" $?; sleep 2; shot orb_write; clear; $A shell input text "hello"; sleep 1; $A shell input tap 974 1420; waitlog "talk: written" 25; check "and he answers in writing" $?; sleep 1; ! logs | grep -q "speed: first sound"; check "without a sound" $?; shot orb_written; $A shell input keyevent 4; sleep 1; $A shell input keyevent 3; sleep 3
  Y=$(ui | python3 ci/qa/where.py "Джарвис"); H=$($A shell wm size | grep -oE "[0-9]+x[0-9]+" | tail -1 | cut -dx -f2); clear; $A shell input swipe $Y 300 1100 600; sleep 2; shot orb_moved; X=$(ui | python3 ci/qa/where.py "Джарвис" | cut -d" " -f1); echo "pulled from $Y to ${X:-nowhere}"; [ "${X:-999}" -lt 540 ]; check "goes where a finger pulls it, and the phone does not take it for a step back" $?
  $A shell input swipe $(ui | python3 ci/qa/where.py "Джарвис") 540 $((H - 315)) 900; waitlog "orb: put away" 6; check "and away on the cross" $?; sleep 2; ! on_screen "Джарвис"; check "it is gone" $?
  clear; qa text "Покажи кълбото"; waitlog "tool: adjust_jarvis ok" 15; quiet_now; sleep 1; on_screen "Джарвис"; check "and comes back when called" $?

  begin "where he has left it"
  clear; qa text "Ключовете са в синьото яке"; waitlog "tool: things ok" 15; check "notes where the keys are" $?; sleep 1; shot thing; quiet_now
  clear; qa text "Къде са ми ключовете?"; waitlog "tool: things ok" 15; check "and tells him" $?; sleep 1.5; shot thing_found; quiet_now
  clear; qa text "Къде е паспортът?"; waitlog "tool: things ok" 15; check "admits what he was never told" $?; quiet_now

  begin "names, and his character"
  clear; qa say "Рени Петрова is calling, sir."; waitlog "ms of speech" 20; M=$(logs | grep "ms of speech" | tail -1 | grep -oE "[0-9]+ ms of speech" | grep -oE "^[0-9]+"); echo "a Bulgarian name takes $M ms" | tee -a $OUT/rings_names.txt; [ "${M:-9999}" -gt 1100 ] && [ "$M" -lt 3600 ]; check "a Bulgarian name is said and not spelled out" $?
  clear; qa text "Бъди по-саркастичен"; waitlog "tool: adjust_jarvis ok" 15; check "sharpens his tongue when asked" $?; quiet_now 30
  open_app --es page SETTINGS; sleep 4; tap_text "Характер" 6; shot character
}

skills() {
  open_app; sleep 2; rights; ready calm; stubs
  begin "answers with something to look at"
  open_app; sleep 6
  clear; qa text "Какво е времето?"; waitlog "tool: weather ok" 30; check "weather" $?; waitlog "speed: first sound" 15; check "the weather is said aloud without a second question to the model" $?
  sleep 1.5; shot weather; quiet_now
  clear; qa text "Как ще е тази седмица?"; waitlog "tool: weather ok" 20; check "weather for the week" $?; waitlog "speed: first sound" 15; sleep 2; shot week; quiet_now
  qa refused; clear; qa text "Как ще е тази седмица?"; waitlog "the weather comes from Norway" 25; check "asks elsewhere when the first source refuses" $?; waitlog "tool: weather ok" 10; check "and that will do" $?; waitlog "speed: first sound" 15; sleep 2; shot week_norway; quiet_now
  clear; qa text "Колко е 20 процента от 1450?"; waitlog "tool: calculate ok" 15; check "arithmetic" $?; sleep 2; shot sum; quiet_now
  clear; qa text "Кога е златният час днес?"; waitlog "tool: golden_hour ok" 20; check "golden hour" $?; sleep 2; shot golden; quiet_now
  clear; qa text "За колко време се стига до Бургас?"; waitlog "tool: places ok" 30; check "travel time" $?; logs | grep "places: way" | grep -qE "(1[89]|2[0-4])[0-9] km"; check "Burgas is the town by the sea and not a street round the corner" $?; sleep 2; shot travel; quiet_now
  clear; qa text "Къде е най-близката бензиностанция?"; waitlog "tool: places ok" 30 || logs | grep -q "places FAILED: The map service did not answer"; check "nearest places, or why not" $?; sleep 2; shot nearest; quiet_now
  qa nomaps 60000; clear; qa text "За колко време се стига до Бургас?"; waitlog "tool: places ok" 30; check "finds a town also when the maps keep silent" $?; logs | grep "places: way" | grep -qE "(1[89]|2[0-4])[0-9] km"; check "and the right one" $?; qa nomaps 0; quiet_now
  $A shell input keyevent 3; sleep 1
  clear; qa text "Покажи QR код за Instagram"; waitlog "tool: show_qr ok" 15; check "QR code" $?; sleep 2; shot qr; quiet_now
  clear; qa text "Какви са новини за горивата?"; waitlog "tool: web_search ok" 40; check "web search without Google's own" $?; logs | grep "world:" | tail -3; quiet_now

  begin "a lecture"
  open_app; sleep 1; clear; qa text "Запиши лекцията"; waitlog "tape: recording" 15; check "starts recording" $?; quiet_now
  qa hear speech.wav; sleep 9; shot recording; notes_of | grep -q "|$P|1|"; check "a recording is always shown" $?; sleep 12
  clear; qa text "Спри записа"; waitlog "tape: stopped" 15; check "stops recording" $?
  waitlog "tape: notes ready" 60; check "writes up the notes" $?; quiet_now; sleep 1
  $A shell am start -n $P/.ui.MainActivity --es page NOTES >/dev/null; sleep 3; shot notes; $A shell input tap 540 420; sleep 2; shot note; $A shell input keyevent 4; $A shell input keyevent 4
  clear; qa text "Какво пише в последния конспект?"; waitlog "tool: recorder ok" 15; check "answers from the notes" $?; quiet_now

  begin "studying in peace"
  clear; qa text "Искам да уча 25 минути"; waitlog "modes: focus for 25" 15; check "focus mode starts" $?; sleep 2; shot focus; quiet_now
  $A shell pm grant com.google.android.youtube android.permission.POST_NOTIFICATIONS 2>/dev/null      # or it asks for that first, and the question stands in front of it
  $A shell input keyevent 3; sleep 1; clear; $A shell monkey -p com.google.android.youtube 1 >/dev/null 2>&1; waitlog "modes: sent" 20; check "YouTube is turned away" $?; sleep 2.5; shot turned_away; front; quiet_now
  clear; qa text "Спри режима за учене"; waitlog "tool: mode ok" 15; check "focus mode ends" $?; quiet_now

  begin "when something happens"
  clear; qa text "Щом включа зарядното, кажи ми, че кафето е готово"; waitlog "tool: when_happens ok" 15; check "keeps a rule" $?; sleep 1; shot rule; quiet_now
  $A shell cmd battery unplug; sleep 4; clear; $A shell cmd battery set ac 1; waitlog "when: charger_on" 20; check "the charger wakes it" $?; waitlog "ms of speech" 20; check "and he says what he was told to" $?; $A shell cmd battery reset; sleep 9; qa stop; sleep 1
  clear; qa text "Когато ми пише Димитър, пресметни ми процентите"; waitlog "tool: when_happens ok" 15; quiet_now; clear; $A shell am broadcast -n bg.gerdjika.stub.music/bg.gerdjika.stub.Friend --es text "'Тук съм'" >/dev/null
  waitlog "when: message" 25; check "a message wakes a rule" $?; waitlog "tool: calculate ok" 25; check "and its command is carried out" $?; quiet_now
  clear; qa text "Какви правила имам?"; waitlog "tool: when_happens ok" 15; logs | grep -q "tool: when_happens ok"; check "lists the rules" $?; sleep 1; shot rules; quiet_now
  clear; qa text "Запомни, че тук е вкъщи"; waitlog "tool: places ok" 15; check "knows where home is" $?; quiet_now
  clear; qa text "Махни всички правила"; waitlog "tool: when_happens ok" 15; check "and forgets the rules when told" $?; quiet_now

  begin "interpreting"
  clear; qa text "Превеждай ми"; waitlog "modes: interpreting en" 15; check "interpreter starts" $?; waitlog "talk: listening" 20; sleep 1
  clear; qa hear open_settings.wav; waitlog "speed: first sound" 25; check "the translation is spoken" $?; sleep 1.5; shot interpreting; waitlog "talk: listening" 15; check "and he goes on listening" $?; qa stop; sleep 2

  begin "a message on the road"
  $A shell input keyevent 3; clear; qa text "Режим шофиране"; waitlog "road: driving mode on" 15; check "driving mode starts" $?; quiet_now
  clear; $A shell am broadcast -n bg.gerdjika.stub.music/bg.gerdjika.stub.Friend >/dev/null; waitlog "talk: listening for the answer" 40; check "reads the message and asks" $?; shot message; qa stop; sleep 1
  clear; qa text "Отговори на Димитър"; waitlog "guard: waiting" 15; waitlog "talk: listening for the answer" 20; qa hear yes.wav; waitstub "answer received: Идвам след десет минути" 25; check "the answer reaches the friend" $?; sleep 2; quiet_now

  begin "a call in Viber"
  $A shell content insert --uri content://com.android.contacts/raw_contacts --bind account_type:n: --bind account_name:n: >/dev/null
  RID=$($A shell content query --uri content://com.android.contacts/raw_contacts --projection _id | tail -1 | sed 's/.*_id=//' | tr -d '\r')
  $A shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$RID --bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:'"Рени"' >/dev/null
  $A shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$RID --bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:0888765432 --bind data2:i:2 >/dev/null
  $A shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$RID --bind mimetype:s:vnd.android.cursor.item/vnd.com.viber.voip.viber_out_call_viber --bind data1:s:+359888765432 >/dev/null
  $A shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$RID --bind mimetype:s:vnd.android.cursor.item/vnd.com.viber.voip.viber_number_call --bind data1:s:+359888765432 >/dev/null
  clear; qa text "Обади се на Рени по Viber"; waitlog "guard: waiting" 20; check "asks before a call in Viber" $?; ! stublog | grep -q "viber call"; check "and does not call before the yes" $?
  waitlog "talk: listening for the answer" 20; qa hear yes.wav; waitstub "viber call to" 25; check "calls in Viber after the yes" $?; sleep 1; quiet_now

  begin "radio, a page that somebody has shared"
  $A shell input keyevent 3; clear; qa text "Пусни БГ радио"; waitlog "radio: playing" 60; check "Bulgarian radio without an app" $?; logs | grep "radio:" | cut -c40-160; sleep 2; shot radio; quiet_now
  $A shell dumpsys media_session | grep -A 14 "bg.gerdjika.jarvis" | grep -q "state=PLAYING"; check "the station plays on after the conversation" $?
  clear; qa text "Спри радиото"; waitlog "radio: off" 20; check "and stops when told" $?; quiet_now
  $A shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "'https://bg.wikipedia.org/wiki/Пловдив'" -n $P/.ui.ShareActivity >/dev/null; waitlog "talk: listening" 25; check "asks what to do with a shared page" $?; sleep 1; shot handed
  qa hear open_settings.wav; waitlog "tool: read_page ok" 40; check "reads the page" $?; logs | grep "read_page"; sleep 3; quiet_now

  begin "good morning"
  open_app; sleep 1; clear; qa morning; waitlog "herald: good morning" 15; check "the morning greeting" $?; waitlog "ms of speech" 20; sleep 2; shot morning; logs | grep "voice:" | tail -3; sleep 8
  $A shell am start -n $P/.ui.MainActivity --es page GUIDE >/dev/null; sleep 3; shot guide
  python3 ci/qa/adts.py $OUT/tape_*.aac | tee $OUT/skills_tape.txt; [ "${PIPESTATUS[0]}" = 0 ]; check "the recording is a sound file others can read" $?; rm -f $OUT/tape_*.aac
}

tongue() { # what he can do from the words alone, what happens when nobody at Google answers, and his other language
  open_app; sleep 2; rights; ready calm; stubs; eyes_on; person "Рени" 0888111222; $A shell input keyevent 3; sleep 1
  posts() { grep -c POST $OUT/server.log; }

  begin "simple things, without asking anybody"
  P0=$(posts); clear; T0=$(date +%s%N); qa text "Отвори Spotify"; waitlog "tool: open_app ok" 8; check "opens an app whose name leaves no doubt" $?; echo "$(( ($(date +%s%N)-T0)/1000000 )) ms, from the words to the app" | tee -a $OUT/tongue_speed.txt; sleep 2; front | grep -q com.spotify; check "and it is the right one" $?; quiet_now
  clear; qa text "Начален екран"; waitlog "tool: phone_button ok" 8; check "the button for the home screen" $?; quiet_now
  clear; qa text "Пусни фенерчето"; waitlog "tool: flashlight ok" 8; check "the torch" $?; quiet_now
  clear; qa text "Намали яркостта"; waitlog "tool: brightness" 8; check "the brightness" $?; quiet_now
  clear; qa text "Таймер за 40 минути"; waitlog "tool: set_timer ok" 12; check "a timer" $?; quiet_now          # a shorter one would ring in the middle of what follows, and then everything he says is about that
  clear; qa text "Колко е часът?"; waitlog "no need to think" 5; waitlog "ms of speech" 10; check "the time" $?; quiet_now
  clear; qa text "Обади се на Рени"; waitlog "guard: waiting for his yes" 10; check "a call still waits for his yes" $?; waitlog "talk: listening for the answer" 20; reply no.wav "tool: confirm ok"; quiet_now
  clear; qa text "Благодаря"; waitlog "a courtesy" 5; check "a thank you" $?; sleep 5; ! logs | grep -q "talk: listening"; check "ends the conversation" $?
  echo "$(( $(posts) - P0 )) questions to the models meanwhile, for the one word no" | tee -a $OUT/tongue_speed.txt; [ $(( $(posts) - P0 )) -le 3 ]; check "nobody had to be asked for any of it" $?
  misheard "Джарвис, отвори настройките" alarm; waitlog "no need to think: open_app" 8; check "the same when it is spoken" $?; waitlog "tool: open_app ok" 8; logs | grep "speed:\|ears:\|no need" | cut -c30-200 | tee -a $OUT/tongue_speed.txt; as_usual; $A shell input keyevent 3; sleep 1

  begin "a slow day at Google"
  echo "gemini-3.1-flash-lite 6" > $OUT/slow; misheard "Светни ми малко" torch; waitlog "his words are there, gemini-3.5-flash-lite gets them" 8; check "whoever is quicker at reading gets his words" $?; waitlog "tool: flashlight ok" 4; check "and it is done before the other one has finished listening" $?; quiet_now; qa fresh; sleep 0.5
  echo "gemini-3.1-flash-lite,gemini-3.5-flash-lite 9 gemini-3.8-flash 1.2" > $OUT/slow; misheard "Светни ми малко" torch; waitlog "talk: one moment" 8; check "asks him for a moment" $?; waitlog "keeps him waiting, asking gemini-3" 6; check "asks a third one" $?; waitlog "tool: flashlight ok" 6; check "and the command is carried out" $?; logs | grep "gemini:\|talk:" | cut -c30-190 | tee -a $OUT/tongue_slow.txt; quiet_now; qa fresh; sleep 0.5
  echo "all 9" > $OUT/slow; misheard "Светни ми малко" torch; waitlog "talk: one moment" 10; sleep 1.2; clear; qa hear jarvis1.wav; waitlog "the last command is still being worked on" 8; check "he calls again, and the command is not lost" $?; waitlog "only his name: the work goes on" 6; check "he is told that it goes on" $?; waitlog "tool: flashlight ok" 14; check "and it is done in the end" $?; logs | grep "talk:\|wake:\|tool:" | cut -c30-190 | tee -a $OUT/tongue_slow.txt; quiet_now; qa fresh; sleep 0.5
  echo "all 12" > $OUT/slow; misheard "Светни ми малко" torch; waitlog "talk: one moment" 10; rm -f $OUT/words $OUT/brain; sleep 1; clear; qa hear one_breath.wav; waitlog "he wants something else" 8; check "another command after his name takes the place of the first" $?; rm -f $OUT/slow; waitlog "tool: weather ok" 25; check "and is carried out" $?; ! logs | grep -q "tool: flashlight"; check "instead of it" $?; quiet_now; qa fresh; sleep 0.5
  echo "all 40" > $OUT/slow; misheard "Светни ми малко" torch; waitlog "nobody answered in time" 30; check "after a while he admits it" $?; rm -f $OUT/slow; clear; waitlog "talk: listening" 20; echo "Пробвай пак" > $OUT/words; echo ignore > $OUT/brain; sleep 0.6; qa hear yes.wav; waitlog "what nobody has answered before" 12; check "try again is enough" $?; waitlog "tool: flashlight ok" 10; check "and this time it is done" $?; as_usual

  begin "Bulgarian"
  $A shell input keyevent 3; sleep 1; clear; qa text "Говори на български"; waitlog "tool: adjust_jarvis ok" 8; check "one sentence and he changes his language" $?; waitlog "voice: Bulgarian loaded in" 30; check "his Bulgarian voice loads" $?; waitlog "letters in Bulgarian" 10; check "and speaks" $?; logs | grep "voice:" | cut -c30-200 | tee -a $OUT/tongue_voice.txt; quiet_now
  waitlog "lines at hand" 90; check "the ready lines are prepared" $?; sleep 2; clear; qa say "Часът е седем и половина, сър."; waitlog " 30 letters in Bulgarian" 15; M=$(logs | grep " 30 letters in Bulgarian" | tail -1 | grep -oE "[0-9]+ ms of speech" | grep -oE "^[0-9]+"); echo "$M ms, and 2320 where it comes from" | tee -a $OUT/tongue_voice.txt; [ "${M:-0}" -gt 2240 ] && [ "$M" -lt 2400 ]; check "to the hundredth of a second as its author has made it" $?; quiet_now
  open_app; sleep 2; clear; qa text "Пусни фенерчето"; waitlog "tool: flashlight ok" 8; sleep 2; on_screen "Да бъде светлина"; check "the ready lines are Bulgarian too" $?; shot bulgarian; quiet_now
  clear; qa text "Какво е времето?"; waitlog "tool: weather ok" 25; waitlog "letters in Bulgarian" 15; check "and so is the weather" $?; sleep 1.5; shot bulgarian_weather; quiet_now
  clear; qa text "Обади се на Рени"; waitlog "guard: waiting for his yes" 10; sleep 1.5; on_screen "Да звънна ли на Рени, сър"; check "and what he asks before he calls" $?; shot bulgarian_call; waitlog "talk: listening for the answer" 20; reply no.wav "tool: confirm ok"; quiet_now
  clear; qa text "Какво можеш?"; waitlog "ms of speech" 20; quiet_now; tail -1 $OUT/requests.jsonl | grep -q "Always reply in Bulgarian"; check "the model is told to answer in Bulgarian" $?
  $A shell input keyevent 3; sleep 1; clear; qa hear quiet.wav; sleep 3; qa hear jarvis1.wav; waitlog "wake: heard" 12; check "he hears his name as before" $?; waitlog "talk: listening" 12; check "and answers to it" $?; sleep 1; shot bulgarian_yes; qa stop; sleep 1
  $A shell dumpsys meminfo $P | grep -E "TOTAL PSS|Native Heap" | head -2 | tee -a $OUT/tongue_voice.txt; $A exec-out tar c -C /data/data/$P/files said > $OUT/tongue_said.tar 2>/dev/null; ls -la $OUT/tongue_said.tar
  clear; restart; open_app; waitlog "all of them from the shelf" 40; check "after a restart the ready lines come from the shelf" $?; logs | grep "voice:" | cut -c30-160 | tail -3
  clear; qa text "Говори на английски"; waitlog "tool: adjust_jarvis ok" 8; check "and back to English" $?; sleep 6; quiet_now; clear; qa text "Пусни фенерчето"; waitlog "ms of speech" 20; ! logs | grep -q "letters in Bulgarian"; check "with the British voice" $?; quiet_now
  $A shell input keyevent 3; sleep 1; qa drive 1; clear; $A shell am broadcast -n bg.gerdjika.stub.music/bg.gerdjika.stub.Friend >/dev/null; waitlog "letters in Bulgarian" 40; check "a Bulgarian message is read in Bulgarian all the same" $?; qa stop; qa drive 0; sleep 1
  open_app --es page NEWS; sleep 4; shot news; open_app --es page SETTINGS; sleep 3; tap_text "Говори на" 8; sleep 1; shot settings_voice
}

stage() { # the television, and the things for filming
  open_app; sleep 2; rights; ready calm
  begin "the television"
  pip install -q androidtvremote2 pyOpenSSL 2>/dev/null || pip install -q --break-system-packages androidtvremote2 pyOpenSSL
  ( cd $OUT && exec python3 ../ci/qa/tv.py > stage_tv.txt 2>&1 < /dev/null ) & TV=$!
  waittv() { local end=$(( $(date +%s) + $2 )); while [ $(date +%s) -le $end ]; do grep -qF -- "$1" $OUT/stage_tv.txt && return 0; sleep 0.4; done; return 1; }
  waittv "TV ready" 20; check "the test television is up" $?
  $A shell input keyevent 3; qa tv 10.0.2.2; clear; qa text "Пусни Back in Black на телевизора"; waittv "CODE" 40; check "finds the television and asks to be let in" $?
  sleep 4; shot tv_code; C=$(cat $OUT/tv_code.txt); $A shell input text "$(printf '%02X%s' $(( (0x${C:0:2} + 1) % 256 )) "${C:2}")"; sleep 3; shot tv_wrong; ! grep -q "PAIRED" $OUT/stage_tv.txt; check "a wrong code is noticed" $?
  $A shell input text "$(cat $OUT/tv_code.txt)"; waittv "PAIRED" 15; check "the code from the screen is accepted" $?; sleep 6; shot tv_remote; quiet_now
  clear; qa text "Пусни Back in Black на телевизора"; waittv "LINK https://www.youtube.com/watch?v=" 40; check "plays a video on the television" $?; sleep 1.5; shot tv_playing; quiet_now
  clear; qa text "Отвори Netflix на телевизора"; waittv "LINK https://www.netflix.com" 20; check "opens an app on the television" $?; quiet_now
  clear; qa text "Телевизорът на 30"; waitlog "tool: tv ok" 25; sleep 1; [ $(grep -c "KEY KEYCODE_VOLUME_UP" $OUT/stage_tv.txt) = 10 ]; check "sets its volume to an exact number" $?; quiet_now
  clear; qa text "Изключи телевизора"; waittv "KEY KEYCODE_POWER" 20; check "turns it off" $?; waitlog "tool: tv ok" 10; check "and the television confirms it" $?; quiet_now
  eyes_on; python3 ci/qa/taps.py $OUT/stage_taps.txt TV:260; check "every button of its remote control can be pressed" $?; grep -c "KEY" $OUT/stage_tv.txt
  ! grep "PROBLEM" $OUT/stage_tv.txt; check "the television understood every message" $?; kill $TV 2>/dev/null; rm -f $OUT/tv_code.txt


  begin "the clapperboard"
  $A shell input keyevent 3; sleep 1; clear; qa text "Клапа, сцена 3, дубъл 2"; waitlog "slate: beep in" 40; check "claps after calling the scene" $?; sleep 0.5; shot slate_clap
  waitlog "slate: scene 3 take 2" 10; check "writes the take down" $?; logs | grep "slate:" | tail -4 | tee -a $OUT/stage_sync.txt; sleep 4; shot slate
  clear; qa text "Последният дубъл беше добър"; waitlog "tool: slate ok" 15; check "marks the good take" $?; quiet_now
  clear; qa text "Покажи дублите"; waitlog "tool: slate ok" 15; check "lists the takes" $?; sleep 1.5; shot slate_list; quiet_now
  $A emu rotate >/dev/null; sleep 3; shot slate_wide; for _ in 1 2 3; do $A emu rotate >/dev/null; sleep 1; done; sleep 2

  begin "the teleprompter"
  clear; qa text "Пусни го на суфльора"; waitlog "tool: prompter ok" 20; check "puts the text on the prompter" $?; quiet_now; sleep 1; shot prompter; front | tail -1; logs | grep "page closed" | cut -c1-900 | tee -a $OUT/stage_sync.txt
  $A shell input tap 540 700; sleep 1; shot prompter_count; sleep 7; shot prompter_rolling; $A shell input tap 540 700; sleep 1; $A shell input keyevent 4; sleep 1; $A shell input keyevent 4; sleep 1

  begin "a look at himself"
  $A shell input keyevent 3; sleep 1; clear; qa text "Провери се"; waitlog "tool: self_check ok" 40; check "self-check" $?; sleep 1.5; shot check; logs | grep "health:" | cut -c1-300; quiet_now
  open_app --es page SETTINGS; sleep 4; for i in 1 2 3; do $A shell input swipe 540 1800 540 450 500; sleep 1.5; done; shot settings
}

taps() { # every single thing that can be pressed, on a phone that has just met him and on one that knows him
  begin "a stranger's phone: nothing is allowed yet"
  $A uninstall $P >/dev/null; $A install -g out/stub-film.apk >/dev/null; $A install out/qa.apk >/dev/null; check "installs without a single permission" $?
  eyes_on; $A shell settings put global jarvis_calm 1; open_app; sleep 9; shot stranger
  python3 ci/qa/taps.py $OUT/taps.txt SETUP:420; check "nothing on the first page makes him fall" $?; shot stranger_after
  $A install -r -g out/qa.apk >/dev/null
  begin "every page"
  open_app; sleep 2; rights; ready calm; stubs; eyes_on
  python3 ci/qa/taps.py $OUT/taps.txt HOME:400 SLATE:300 SHELF:200 PROMPTER:300 NOTES:120 TV:200 TEACH:120 CLAPS:160 BOARD:240 SETUP:400 NEWS:500 PANEL:60 ASSIST:40; check "nothing at all makes him fall" $?
}

guide() { # every line of the page that says what he can do; touching it is the same as saying it
  open_app; sleep 2; rights; ready calm; stubs; eyes_on
  begin "everything that he can do"
  python3 ci/qa/taps.py $OUT/guide.txt GUIDE:2700 NOTES:240; check "every line can be pressed, to the very last" $?
}

press() { # everything on the settings page, to the very last: it is by far the longest one
  open_app; sleep 2; rights; ready calm; stubs; eyes_on
  begin "everything on the settings page"
  python3 ci/qa/taps.py $OUT/press.txt SETTINGS:3000; check "every setting can be pressed, to the very last" $?
}

alive() { $A shell dumpsys activity services $P | grep -q "ServiceRecord.*JarvisService"; }
gone() { local i; for i in $(seq 1 ${1:-10}); do alive || return 0; sleep 0.5; done; return 1; }
came() { local i; for i in $(seq 1 ${1:-20}); do alive && return 0; sleep 0.5; done; return 1; }
ears() { $A shell dumpsys audio | tr -d '\r' | sed -n '/RecordActivityMonitor dump/,/Events log/p' | grep -c "$P" || true; }          # how many recordings of his the phone itself counts

seen_by() { # words seconds: until they are on the screen, however long this slow phone takes to draw it
  local end=$(( $(date +%s) + $2 )); while [ $(date +%s) -le $end ]; do on_screen "$1" && return 0; sleep 0.7; done; echo "never on the screen: $1"; return 1; }

off() { # the red button at the end of the settings
  open_app; sleep 2; rights; ready calm; stubs; eyes_on; $A shell input keyevent 3; sleep 2
  begin "the red button"
  came; check "he is at work" $?; [ "$(ears)" -ge 1 ]; check "and his ear is open ($(ears))" $?
  clear; qa text "Напомни ми след четири минути да пия вода"; waitlog "tool: set_reminder ok" 20; check "a reminder is set" $?; quiet_now
  open_app --es page SETTINGS; sleep 5; for _ in $(seq 1 16); do $A shell input swipe 540 1800 540 450 260; sleep 0.5; done; sleep 2; shot end
  clear; tap_text "Спри Джарвис напълно" 4; check "the button is there" $?; sleep 0.8; shot stopped
  on_screen "Джарвис е спрян"; check "it says that he is stopped" $?
  gone; check "and he really is" $?; sleep 1.5; [ "$(ears)" = 0 ]; check "his ear is closed ($(ears))" $?
  [ -z "$(notes_of)" ]; check "no notification is left" $?; notes_of
  $A shell input keyevent 3; sleep 3; shot home_screen; ! $A shell dumpsys window windows | grep -q "Jarvis orb"; check "nor the orb" $?
  begin "nothing brings him back by itself"
  open_app --es page HOME; sleep 4; shot page; ! alive; check "opening the app does not" $?; on_screen "Джарвис е спрян"; check "and the first page says so" $?
  $A shell input keyevent 3; sleep 1; $A shell am broadcast -a android.intent.action.BOOT_COMPLETED -n $P/.service.WakeReceiver >/dev/null; sleep 4; ! alive; check "nor does a restart of the phone" $?
  $A shell input keyevent 219; sleep 4; ! alive; check "nor the button of the assistant" $?; shot assistant; front | grep -q "MainActivity"; check "which shows how to bring him back" $?
  $A shell input keyevent 3; sleep 1; $A shell am start -n $P/.ui.AssistActivity >/dev/null; sleep 3; ! alive; check "nor the tile and the widget" $?; $A shell input keyevent 3
  restart; sleep 8; ! alive; check "nor the phone, when it starts his other parts again" $?
  for _ in $(seq 1 130); do notes_of | grep -q . && break; sleep 2; done; notes_of; [ -n "$(notes_of)" ]; check "but a reminder still shows" $?; ! alive; check "without him" $?; [ "$(ears)" = 0 ]; check "and without his ear ($(ears))" $?
  begin "his owner does"
  settle 25                                                              # the reminder has woken half of this slow phone
  open_app --es page HOME; seen_by "Пусни Джарвис" 25; sleep 1; clear; tap_text "Пусни Джарвис" 1; check "the big button is there" $?; came; check "and brings him back" $?; waitlog "mic: open" 20; check "with an open ear" $?; sleep 3; shot back
  $A shell input keyevent 3; waitlog "loaded in" 40; sleep 4; clear; qa hear jarvis1.wav; waitlog "wake: heard" 12; check "he answers to his name again" $?; quiet_now
  open_app --es page SETTINGS; sleep 4; clear; tap_text "Спри Джарвис напълно" 26; check "stopped once more" $?; gone; check "he goes" $?; sleep 1; tap_text "Джарвис е спрян" 2; check "the same place brings him back" $?; came; check "and he comes" $?; sleep 2; shot same_place
  open_app --es page SETTINGS; sleep 4; tap_text "Спри Джарвис напълно" 26; gone; $A shell input keyevent 3; sleep 1; open_app --es page HOME; sleep 3; clear; tap_text "Напишете" 1; sleep 2; $A shell input text "hello"; sleep 1; $A shell input tap 974 1420; came; check "whoever writes to him in the app gets an answer" $?; waitlog "ms of speech" 25; check "and he says it" $?
  begin "the old button"
  quiet_now; $A shell input keyevent 3; $A shell am force-stop $P; sleep 1
  cat > $OUT/old.sh <<'S'
cd /data/data/bg.gerdjika.jarvis/shared_prefs || exit 1
sed -e 's#<boolean name="offKnown" value="[a-z]*" />##' -e 's#<boolean name="off" value="[a-z]*" />##' -e 's#<boolean name="listening" value="[a-z]*" />##' -e 's#</map>#<boolean name="listening" value="false" /></map>#' jarvis.xml > /data/local/tmp/j.xml
cat /data/local/tmp/j.xml > jarvis.xml; grep -E '"off|"listening' jarvis.xml
S
  $A push $OUT/old.sh /data/local/tmp/old.sh >/dev/null
  # the phone starts his other parts again at once, and they would write over it: so it is changed under their feet, and they are stopped before they notice
  for _ in 1 2 3; do $A shell am force-stop $P; $A shell sh /data/local/tmp/old.sh; $A shell am force-stop $P; sleep 3; $A shell cat /data/data/$P/shared_prefs/jarvis.xml | grep -q 'name="off" value="true"' && break; done
  eyes_on; open_app --es page HOME; seen_by "Джарвис е спрян" 25; ! alive; check "whoever had pressed it finds him stopped" $?; on_screen "Джарвис е спрян"; check "and is told so" $?; tap_text "Пусни го" 1; came; check "one touch, and he is there" $?; sleep 3; clear; qa ping; sleep 1; logs | grep "qa: ping" | grep -q "phase=IDLE"; check "listening for his name" $?
}

bar_there() { $A shell dumpsys window windows | tr -d '\r' | grep -q "Jarvis bar"; }          # its window, whatever is in it
where() { ui | python3 ci/qa/where.py "$1"; }
face() { qa bar "$2"; sleep "${3:-1.7}"; shot "$1"; }
bar_gone() { for _ in $(seq 1 ${1:-8}); do bar_there || return 0; sleep 1; done; return 1; }       # seconds; with something to look at it stays for a while after the last word
in_front() { for _ in $(seq 1 ${2:-8}); do $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -q "$1" && return 0; sleep 1; done; return 1; }

island() { # the black bar at the top of the screen
  open_app; sleep 2; rights; ready calm; eyes_on; qa calm 0
  begin "every face of it"
  $A shell am start -a android.settings.SETTINGS >/dev/null; sleep 5
  face listening "LISTENING||||0.7"; bar_there; check "the bar has a window" $?; $A shell dumpsys window windows | tr -d '\r' | grep -A 6 "Jarvis bar" | head -14 > $OUT/island_window.txt; grep -q "ty=2032\|ACCESSIBILITY_OVERLAY" $OUT/island_window.txt; check "it belongs to his hands, and Android trusts it" $?
  P1=$(where "Слушам Ви"); echo "at ${P1:-nowhere}"; [ -n "$P1" ] && [ "${P1#* }" -lt 330 ]; check "it stands right under the camera ($P1)" $?
  face heard "THINKING|Какво ще е времето утре в Пловдив?|||0" 0.9; on_screen "Какво ще е времето утре"; check "shows what it has heard" $?
  face working "THINKING|||Проверявам времето|0"; on_screen "Проверявам времето"; check "and what it is doing" $?
  face speaking "SPEAKING||Rain tomorrow, sir. I would take an umbrella, and low expectations.||0.8"; on_screen "Rain tomorrow, sir"; check "and what it answers" $?
  face after "LISTENING||||0.1"; on_screen "Rain tomorrow, sir"; check "which stays while it waits for the next word" $?
  qa bar off; sleep 0.8; shot tick; sleep 3.2; ! bar_there; check "and then it goes back into the camera" $?; shot gone
  face trouble "ERROR||Няма интернет. Основните команди работят и без него.||0"; qa bar off; sleep 2.5; ! bar_there; check "after trouble too" $?
  $A shell cmd uimode night yes >/dev/null; sleep 3; face dark "LISTENING||||0.5"; qa bar off; $A shell cmd uimode night no >/dev/null; sleep 4

  begin "a finger beside it"
  $A shell am force-stop com.android.settings; $A shell am start -a android.settings.SETTINGS >/dev/null; sleep 5; quiet_now
  clear; qa talk; waitlog "talk: listening" 20; sleep 0.5; tap_text "Network" 1; sleep 1.5; bar_there; check "he goes on listening" $?; in_front SubSettings; check "and it reaches the app beneath" $?; shot beneath; quiet_now

  begin "a real conversation"
  $A shell input keyevent 3; sleep 1.5; $A shell "screenrecord --time-limit 22 --size 720x1600 --bit-rate 8000000 /sdcard/bar.mp4" & REC=$!
  sleep 1.5; clear; qa talk; waitlog "talk: listening" 20; sleep 0.4; qa hear one_breath.wav; waitlog "tool: weather ok" 25; check "hears him" $?; waitlog "ms of speech" 20; sleep 1; shot real_card; quiet_now 30; bar_gone 14; check "and is gone when all is said" $?
  wait $REC; $A pull /sdcard/bar.mp4 $OUT/island_bar.mp4 >/dev/null 2>&1; ls -la $OUT/island_bar.mp4 | tee -a $OUT/island_window.txt; qa calm 1

  begin "a finger"
  # held still for its picture; a real conversation ends by itself when nobody speaks, and this phone is slow
  $A shell input keyevent 3; sleep 2; clear; qa bar "LISTENING||||0.4"; sleep 1.5; tap_text "Слушам Ви" 1; sleep 1.2; on_screen "Отвори Джарвис"; check "a touch unfolds it" $?; shot unfolded; qa bar off; sleep 2.5
  clear; qa talk; waitlog "talk: listening" 20; sleep 0.4; tap_text "Слушам Ви" 1; sleep 0.8; tap_text "Спри" 1; waitlog "island: sent away" 4; check "one button stops him" $?; sleep 1.5; ! bar_there; check "without a tick" $?; quiet_now
  clear; qa talk; waitlog "talk: listening" 20; sleep 0.6; S=$(where "Слушам Ви"); $A shell input swipe $S ${S% *} 40 160; waitlog "island: sent away" 4; check "a push upwards sends it away" $?; quiet_now
  face long "SPEAKING|Разкажи ми за „Черният бар“|There was once a bar, sir, black as a winter night over Пловдив, and it sat right under the camera. It said little, and what it said was true. When it had nothing more to say it went back where it came from.||0.5"
  tap_text "There was once" 1; sleep 1.3; shot unfolded_long; tap_text "Джарвис" 1; sleep 1.2; ! on_screen "Отвори Джарвис"; check "and a touch on its head folds it again" $?; shot folded; qa bar off; sleep 3

  begin "when he has to be asked"
  person "Мария Иванова" 0888123456; $A shell input keyevent 3; sleep 1
  clear; qa text "Обади се на Мария"; waitlog "guard: waiting for his yes" 25; sleep 1.6; shot question; on_screen "Да, давай"; check "the question unfolds by itself" $?
  tap_text "Не" 1; waitlog "guard: he says no with a finger" 6; check "and a finger answers it" $?; quiet_now; sleep 2

  begin "something to look at"
  clear; qa text "Какво е времето?"; waitlog "tool: weather ok" 30; sleep 2; shot weather; quiet_now 30; sleep 2
  clear; qa text "Какво има на екрана?"; waitlog "tool: look_at_screen ok" 25; check "looks at the screen" $?; quiet_now 30; ls $OUT/screen_*.jpg >/dev/null 2>&1; check "and there is a picture of what he has seen" $?

  begin "lying on its side"
  $A shell am start -a android.settings.SETTINGS >/dev/null; sleep 3; $A shell settings put system accelerometer_rotation 0; $A shell settings put system user_rotation 1; sleep 4; face side "SPEAKING||A mixed week, sir.||0.6"
  P1=$(BETWEEN="20 1060" where "A mixed week"); echo "at ${P1:-nowhere}"; [ -n "$P1" ] && [ "${P1% *}" -gt 1000 ] && [ "${P1% *}" -lt 1400 ]; check "in the middle there as well (${P1:-nowhere})" $?; qa bar off; $A shell settings put system user_rotation 0; sleep 4

  begin "a notification drops in"
  $A shell input keyevent 3; sleep 1; clear; qa text "Напомни ми след минута да пия вода"; waitlog "tool: set_reminder ok" 20; quiet_now; clear; waitlog "remind: reminder due" 95; waitlog "island: something has dropped in" 8; check "he sees that something has dropped in" $?; sleep 0.8
  ui > $OUT/island_notification.xml; shot notification; P1=$(python3 ci/qa/where.py "Напомняне: " < $OUT/island_notification.xml); P2=$(python3 ci/qa/where.py "Напомняне" < $OUT/island_notification.xml); echo "the bar at ${P1:-nowhere}, the notification at ${P2:-nowhere}"
  [ -n "$P1" ] && [ "${P1#* }" -gt 380 ]; check "he moves out of its way (${P1:-nowhere})" $?; sleep 5; P1=$(where "Напомняне: "); [ -z "$P1" ] || [ "${P1#* }" -lt 330 ]; check "and back when it has gone (${P1:-nowhere})" $?; shot notification_gone; quiet_now 20

  begin "while the phone rings"
  $A emu gsm call 0888123456 >/dev/null; waitlog "talk: listening" 40; sleep 1; ! bar_there; check "a call is not covered by it" $?; shot call; $A emu gsm cancel 0888123456 >/dev/null; sleep 3; quiet_now 20

  begin "the old way"
  $A shell input keyevent 3; sleep 1; qa island 0; face orb "LISTENING||||0.5" 4; ! bar_there; check "whoever likes the large orb better can have it" $?; qa bar off; sleep 2; qa island 1

  begin "without hands"
  $A shell settings put secure enabled_accessibility_services $EYES; sleep 3; clear; qa bar "LISTENING||||0.4"; sleep 2; bar_there; check "it is there all the same" $?; $A shell dumpsys window windows | tr -d '\r' | grep -A 6 "Jarvis bar" | head -8 | tee -a $OUT/island_window.txt | grep -q "APPLICATION_OVERLAY"; check "as an ordinary floating window" $?; shot tight
  tap_text "Слушам Ви" 1; sleep 1.4; shot tight_unfolded; on_screen "Отвори Джарвис"; check "and unfolds" $?; tap_text "Спри" 1; waitlog "island: sent away" 4; check "and can be stopped" $?; sleep 2; ! bar_there; check "and goes" $?
}

claudes() { grep -c "^CLAUDE $1" $OUT/server.log || true; }
googled() { grep -c "^POST gemini" $OUT/server.log || true; }

claude() { # Claude for a mind: a key of his own, what he costs, and who stands in for him
  local K=sk-ant-api03-TEST-0123456789abcdefghijklmnopqrstuvwxyz M G T0          # N counts the pictures
  open_app; sleep 2; rights; ready calm; eyes_on
  begin "a place for his key on the first page as well"
  qa key ""; open_app --es page HOME; sleep 2; open_app --es page SETUP; sleep 6; shot first_page; tap_text android.widget.EditText 4; sleep 1.5; $A shell input text "$K"; sleep 1; tap_text "Провери" 2; sleep 3
  on_screen "Това е ключ за Claude и работи"; check "the right key at the wrong door is let in all the same" $?; shot wrong_door; $A shell input keyevent 4; sleep 1; $A shell input swipe 540 1700 540 700 500; sleep 1.5; shot first_page_claude; on_screen "Claude ключ"; check "it has a card of its own there" $?
  open_app --es page SETTINGS; sleep 5; on_screen "Отговаря Claude Haiku 5.5"; check "and has found its place" $?; qa claude ""; qa key $KEY; sleep 1; open_app --es page HOME; sleep 2

  begin "the key"
  open_app --es page SETTINGS; sleep 6; shot no_key; on_screen "Claude Haiku 5.5"; check "there is a place for it in the settings" $?
  on_screen "Поставете ключа тук"; check "the field says what it wants, also to somebody who cannot see it" $?
  tap_text android.widget.EditText 1; sleep 1.5; $A shell input text "hello-this-is-not-a-key"; sleep 1; tap_text "Провери" 2; sleep 1; on_screen "Това не прилича на ключ за Claude"; check "knows what a key looks like" $?; shot not_a_key
  $A shell input keyevent $(printf '67 %.0s' $(seq 1 30)); sleep 1; $A shell input text "sk-ant-api03-wrong-0123456789012345678901234567890"; sleep 1; clear; tap_text "Провери" 2; waitlog "claude: key check 401" 10; check "asks those who have given it" $?; sleep 1; on_screen "Anthropic не приема този ключ"; check "and says when it is wrong" $?; shot wrong_key
  $A shell input keyevent 4; sleep 1; qa claude $K; open_app --es page HOME; sleep 2; clear; open_app --es page SETTINGS; sleep 5; on_screen "Отговаря Claude Haiku 5.5"; check "says who answers" $?; shot key

  begin "he thinks"
  $A shell input keyevent 3; sleep 2; G=$(googled); clear; qa text "Светни ми малко"; waitlog "tool: flashlight ok" 20; check "does what Claude says" $?; quiet_now; logs | grep "claude:" | cut -c40-220 | tee -a $OUT/claude_log.txt
  [ "$(claudes low)" -ge 1 ]; check "Claude has been asked, and not to think too hard" $?; [ "$(googled)" = "$G" ]; check "and nobody else" $?
  clear; qa text "Стига толкова светлина"; waitlog "tool: flashlight ok" 20; quiet_now; logs | grep "claude:" | cut -c40-220 | tee -a $OUT/claude_log.txt | grep -q "knew [1-9]"; check "the second time he knows the rules by heart" $?
  G=$(googled); echo "Светни ми, че нищо не виждам" > $OUT/words; clear; qa talk; waitlog "talk: listening" 20; sleep 0.4; T0=$(date +%s%N); qa hear yes.wav; waitlog "tool: flashlight ok" 20; check "a spoken command as well" $?; echo "$(( ($(date +%s%N)-T0)/1000000 )) ms after the sound" | tee -a $OUT/claude_log.txt
  grep -q "^CLAUDE .*Светни ми, че нищо" $OUT/server.log; check "he is given the words" $?; [ "$(googled)" = "$G" ]; check "and Gemini only its ears" $?; quiet_now; rm -f $OUT/words; logs | grep -E "claude:|speed:|mind:" | cut -c40-220 | tee -a $OUT/claude_log.txt
  $A shell am force-stop com.android.settings; clear; qa text "Влез в настройките за мрежата"; waitlog "tool: tap ok" 40; check "goes on for several steps" $?; waitlog "looked again: it is finished" 30; check "until it is finished" $?; quiet_now; [ "$(claudes medium)" -ge 1 ]; check "and thinks harder when it takes several" $?; shot steps
  $A shell input keyevent 3; sleep 1; clear; qa text "Какво има на екрана?"; waitlog "tool: look_at_screen ok" 25; check "looks at a picture" $?; quiet_now; grep -q "^CLAUDE .*with a picture" $OUT/server.log; check "that has gone to Claude" $?

  begin "who stands in for him"
  echo busy > $OUT/claude; clear; T0=$(date +%s%N); qa text "Светни ми малко"; waitlog "tool: flashlight ok" 15; check "he is overrun, and Gemini does it" $?; echo "$(( ($(date +%s%N)-T0)/1000000 )) ms with Claude overrun" | tee -a $OUT/claude_log.txt; logs | grep "mind:" | cut -c40-220 | tee -a $OUT/claude_log.txt | grep -q "no use"; check "without a word about it" $?; quiet_now; rm -f $OUT/claude; sleep 9
  echo "slow 9" > $OUT/claude; clear; T0=$(date +%s%N); qa text "Стига толкова светлина"; waitlog "tool: flashlight ok" 15; check "he is slow, and Gemini does it" $?; echo "$(( ($(date +%s%N)-T0)/1000000 )) ms with Claude asleep" | tee -a $OUT/claude_log.txt; logs | grep "mind:" | cut -c40-220 | tee -a $OUT/claude_log.txt | grep -q "keeps him waiting"; check "after a moment of patience" $?; quiet_now; rm -f $OUT/claude; sleep 7
  echo half > $OUT/claude; clear; qa text "Разкажи ми нещо весело"; waitlog "agent: failed" 15; check "a line that breaks in the middle is noticed" $?; quiet_now 30; rm -f $OUT/claude
  clear; qa text "Светни ми малко"; waitlog "tool: flashlight ok" 20; check "and forgotten the next time" $?; logs | grep -q "claude:"; check "he is asked again" $?; quiet_now

  begin "no money"
  echo broke > $OUT/claude; clear; qa text "Стига толкова светлина"; waitlog "tool: flashlight ok" 20; check "Gemini works for nothing" $?; quiet_now; sleep 1; $A shell dumpsys notification --noredact | grep -q "Парите за Claude свършиха"; check "he is told once" $?; $A shell cmd statusbar expand-notifications; sleep 2; shot no_money; $A shell cmd statusbar collapse; sleep 1
  M=$(claudes ""); clear; qa text "Светни ми малко"; waitlog "tool: flashlight ok" 20; quiet_now; [ "$(claudes "")" = "$M" ]; check "and Claude is not asked in vain" $?; rm -f $OUT/claude
  open_app --es page SETTINGS; sleep 5; on_screen "Парите при Anthropic са свършили"; check "the settings say why" $?; shot no_money_page; tap_text "Опитай пак" 3; sleep 1.5; on_screen "Отговаря Claude Haiku 5.5"; check "and give him another chance" $?

  begin "the limit"
  $A shell input keyevent 3; sleep 1; qa book 5353250000; clear; qa text "Стига толкова светлина"; waitlog "the limit of 5 euro is reached" 20; check "he stops at five euro" $?; quiet_now
  M=$(claudes ""); clear; qa text "Светни ми малко"; waitlog "tool: flashlight ok" 20; check "Gemini goes on" $?; quiet_now; [ "$(claudes "")" = "$M" ]; check "and not a cent more is spent" $?
  open_app --es page SETTINGS; sleep 5; on_screen "Таванът от 5 € е достигнат"; check "the settings say so" $?; shot limit; tap_text "10 €" 3; sleep 1.5; on_screen "Отговаря Claude Haiku 5.5"; check "a higher one brings him back" $?; shot limit_ten; tap_text "Започни сметката отначало" 3; sleep 1.5; on_screen "Похарчени 0,00 €"; check "and the book can be begun anew" $?

  begin "one without the other"
  $A shell input keyevent 3; sleep 1; qa key ""; sleep 0.5; clear; qa text "Светни ми малко"; waitlog "tool: flashlight ok" 20; check "Claude alone will do" $?; quiet_now; qa key $KEY
  clear; qa text "Мисли с Gemini"; waitlog "tool: adjust_jarvis ok" 20; check "a word is enough to change it" $?; quiet_now; M=$(claudes ""); clear; qa text "Стига толкова светлина"; waitlog "tool: flashlight ok" 20; quiet_now; [ "$(claudes "")" = "$M" ]; check "then Claude is left in peace" $?
  clear; qa text "Мисли с Claude"; waitlog "tool: adjust_jarvis ok" 20; quiet_now; clear; qa text "Светни ми малко"; waitlog "claude:" 20; check "and back again" $?; quiet_now
  clear; qa text "Провери се"; waitlog "health: ill" 40; check "he examines both of them" $?; sleep 2; shot health; quiet_now 30
  bar_gone 16; check "what there was to see is put away after a while" $?; open_app --es page NEWS; sleep 5; shot news

  begin "nothing that he would have refused"
  ! grep "PROBLEM" $OUT/server.log; check "both understand each other's history" $?
  $A shell cat /data/data/$P/files/jarvis.log > $OUT/claude_diary.txt; ! grep -q "sk-ant-api" $OUT/claude_diary.txt; check "and the key is not in the diary" $?; grep -c "claude: .*€" $OUT/claude_diary.txt; $A shell cat /data/data/$P/shared_prefs/vault.xml | grep -q "sk-ant"; [ $? = 1 ]; check "nor lies about in the clear" $?
}

$PART
finish
exit 0
