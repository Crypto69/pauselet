#!/bin/sh
#
# Proves on an emulator what no unit test can: that a reminder still arrives
# when Android has every excuse not to deliver it. Prints what happened; read
# it against Android/TESTING.md.
#
# Usage:  sh Android/scripts/check_delivery.sh <serial> critical|doze|restart
#
#   critical  a Critical reminder with the app ended, the screen off, the ringer
#             on Silent and Do Not Disturb on, then every way of answering it
#   doze      a Normal reminder with the app ended and the phone in deep Doze
#   restart   a Critical reminder after a restart, before the first unlock
#
# Emulators only: it replaces Pauselet's data and sets a PIN (1234), and `run-as`
# needs the debug build. Reboot a new emulator once before trusting it about
# sound; Android 8 keeps every notification silent until then.
set -eu
[ $# -eq 2 ] || { sed -n '3,18s/^# \{0,1\}//p' "$0"; exit 2; }
SERIAL=$1
case $SERIAL in emulator-*) ;; *) echo "emulators only: $SERIAL" >&2; exit 2;; esac
APP=com.pauselet.pauselet
ID=65F7CA16-C052-4A87-AF5C-05E79D3EAABB
a() { adb -s "$SERIAL" shell "$@"; }

# seed <seconds until due> <priority>: one hourly reminder, then the app opened
# (which arms it), left, and its process ended the way Android ends one.
seed() {
  a am force-stop $APP
  a input keyevent WAKEUP; a wm dismiss-keyguard; sleep 1
  created=$(($(date +%s) + $1 - 3600))
  a "run-as $APP mkdir -p files; run-as $APP sh -c 'cat > files/data.json'" <<JSON
{"events":[],"reminders":[{"createdAt":$created,"id":"$ID","isEnabled":true,
"message":"Tilt your chair back.","music":{"none":{}},"priority":"$2",
"schedule":{"interval":{"minutes":60}},"symbolName":"figure.seated.side","title":"Tilt Back"}],
"schemaVersion":1,"settings":{"aiImportEnabled":false,"isPaused":false,"launchAtLogin":false,
"musicEnabled":true,"musicVolume":55,"quietHours":{"allowsCritical":true,"endHour":7,"endMinute":0,
"isEnabled":false,"startHour":22,"startMinute":0},"showsNextReminderInMenuBar":true,"snoozeMinutes":5,
"soundEnabled":true,"subtleDisplaySeconds":8,"voiceCoachEnabled":false,"voiceCoachRate":45}}
JSON
  a am start -n $APP/.MainActivity > /dev/null; sleep 3
  a input keyevent HOME; sleep 2
  a "run-as $APP kill -9 \$(pidof $APP)" || true
  sleep 1
  echo "due at $(date -r $((created + 3600)) +%T 2> /dev/null || date -d @$((created + 3600)) +%T); app process: [$(a pidof $APP || true)]"
}
report() {
  echo "--- $1 ($(date +%T))"
  echo "sounding: $(a dumpsys audio | grep -c 'type:.*state:started' || true)" \
    "| screen: $(a dumpsys activity activities | grep -m1 -oE 'ResumedActivity[:=].*' | grep -oE '[A-Za-z]+Activity ' | tail -1)"
  a dumpsys notification --noredact |
    grep -oE "NotificationRecord\(.*$APP.*tag=[a-z-]+[^ ]*.*channel=[a-z.]+" |
    sed -E 's/.*tag=([a-z]+-?[a-z]*).*channel=([a-z.]+).*/notification: \1 on \2/' | sort -u
}
history() {
  a run-as $APP cat files/data.json | tr -d ' \n' |
    grep -oE '"date":[0-9]+|"outcome":"[a-z]+"' | paste -sd' ' - | sed 's/^/history: /'
}

case $2 in
  critical)
    seed 60 critical
    a cmd audio set-ringer-mode SILENT > /dev/null 2>&1 || true
    a cmd notification set_dnd priority > /dev/null 2>&1 || true
    a input keyevent SLEEP; sleep 60; report "due: rings, takeover up"
    sleep 20; report "20 s on: still ringing"
    a input keyevent VOLUME_DOWN; sleep 2; report "volume key: silent, takeover stays"
    a input keyevent HOME; sleep 2; report "Home: a silent copy"
    a am start -n $APP/.MainActivity > /dev/null; sleep 3; report "back in the app: takeover, no copy"
    history
    a cmd notification set_dnd off > /dev/null 2>&1 || true ;;
  doze)
    seed 70 normal
    a input keyevent SLEEP; sleep 5; a dumpsys battery unplug; a dumpsys deviceidle force-idle
    sleep 65; report "due, Doze is $(a dumpsys deviceidle get deep 2> /dev/null || true)"; history
    a dumpsys deviceidle unforce > /dev/null 2>&1 || true; a dumpsys battery reset ;;
  restart)
    a locksettings set-pin 1234
    seed 120 critical
    adb -s "$SERIAL" reboot; sleep 5; adb -s "$SERIAL" wait-for-device
    sleep 115; report "due, not unlocked: rings without saying what"
    a input keyevent WAKEUP; a wm dismiss-keyguard; sleep 2
    a input text 1234; a input keyevent ENTER; sleep 12
    report "unlocked: quiet, and named"; history
    a locksettings clear --old 1234 ;;
  *) echo "unknown check: $2" >&2; exit 2 ;;
esac
