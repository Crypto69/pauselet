#!/bin/sh
#
# Proves on an emulator what no unit test can: that a reminder still arrives
# when Android has every excuse not to deliver it. Prints what happened; read
# it against Android/TESTING.md.
#
# Usage:  sh Android/scripts/check_delivery.sh <serial> critical|again|doze|restart|during
#
#   critical  a Critical reminder with the app ended, the screen off, the ringer
#             on Silent and Do Not Disturb on, then every way of answering it
#   again     a Critical reminder left unanswered, which rings a second time
#   doze      a Normal reminder with the app ended and the phone in deep Doze
#   restart   a Critical reminder after a restart, before the first unlock
#   during    the same, but it falls due while the phone is still starting up
#
# Emulators only: it replaces Pauselet's data and sets a PIN (1234), and `run-as`
# needs the debug build. Reboot a new emulator once before trusting it about
# sound; Android 8 keeps every notification silent until then. Start emulators
# with -no-audio: "sounding" is still reported, and nobody has to listen to it.
set -eu
[ $# -eq 2 ] || { sed -n '3,21s/^# \{0,1\}//p' "$0"; exit 2; }
SERIAL=$1
case $SERIAL in emulator-*) ;; *) echo "emulators only: $SERIAL" >&2; exit 2;; esac
APP=com.pauselet.pauselet
ID=65F7CA16-C052-4A87-AF5C-05E79D3EAABB
a() { adb -s "$SERIAL" shell "$@"; }
# Whatever happens, no alarm is left ringing or armed, and no PIN is left set.
HAS_PIN=
trap 'a am force-stop $APP; [ -z "$HAS_PIN" ] || a locksettings clear --old 1234' EXIT
trap 'exit 130' INT TERM

# seed <seconds until due> <priority> [minutes between]: one repeating reminder,
# then the app opened (which arms it), left, and its process ended the way
# Android ends one. Sets `due`.
seed() {
  a am force-stop $APP
  a input keyevent WAKEUP; a wm dismiss-keyguard; sleep 1
  every=${3:-60}
  due=$(($(date +%s) + $1))
  a "run-as $APP mkdir -p files; run-as $APP sh -c 'cat > files/data.json'" <<JSON
{"events":[],"reminders":[{"createdAt":$((due - every * 60)),"id":"$ID","isEnabled":true,
"message":"Tilt your chair back.","music":{"none":{}},"priority":"$2",
"schedule":{"interval":{"minutes":$every}},"symbolName":"figure.seated.side","title":"Tilt Back"}],
"schemaVersion":1,"settings":{"aiImportEnabled":false,"isPaused":false,"launchAtLogin":false,
"musicEnabled":true,"musicVolume":55,"quietHours":{"allowsCritical":true,"endHour":7,"endMinute":0,
"isEnabled":false,"startHour":22,"startMinute":0},"showsNextReminderInMenuBar":true,"snoozeMinutes":5,
"soundEnabled":true,"subtleDisplaySeconds":8,"voiceCoachEnabled":false,"voiceCoachRate":45}}
JSON
  a am start -n $APP/.MainActivity > /dev/null
  wait_for is_armed; sleep 1 # A slow machine needs longer to get this far.
  a input keyevent HOME; sleep 2
  a "run-as $APP kill -9 \$(pidof $APP)" || true
  sleep 1
  echo "due at $(date -r $due +%T 2> /dev/null || date -d @$due +%T); app process: [$(a pidof $APP || true)]"
}
# until <epoch seconds>
until_time() { while [ "$(date +%s)" -lt "$1" ]; do sleep 1; done; }
wait_for() { for _ in $(seq 60); do ! "$@" || return 0; sleep 2; done; echo "gave up: $*"; }
# This very alarm: the dump also lists alarms that were taken away.
is_armed() { a dumpsys alarm | grep -qE "RTC_WAKEUP #.*[wW]hen ${due}000 .*$APP"; }
is_sounding() { a dumpsys audio | grep -q 'type:.*state:started'; }
has_started() { [ "$(a getprop sys.boot_completed)" = 1 ]; }
is_unlocked() { a dumpsys user | grep -q 'State: RUNNING_UNLOCKED'; }
unlock() {
  a input keyevent WAKEUP; a wm dismiss-keyguard; sleep 2
  a input text 1234; a input keyevent ENTER; sleep 3
  is_unlocked
}
report() {
  echo "--- $1 ($(date +%T))"
  echo "sounding: $(a dumpsys audio | grep -c 'type:.*state:started' || true)" \
    "| screen: $(a dumpsys activity activities | grep -m1 -oE 'ResumedActivity[:=].*' | grep -oE '[A-Za-z]+Activity ' | tail -1)" \
    "| $(a dumpsys power | grep -oE 'mWakefulness=[A-Za-z]+' | head -1 | cut -d= -f2)"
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
    a input keyevent SLEEP; until_time $((due + 6)); report "due: rings, takeover up"
    sleep 20; report "20 s on: still ringing"
    a input keyevent VOLUME_DOWN; sleep 2; report "volume key: silent, takeover stays"
    a input keyevent HOME; sleep 2; report "Home: a silent copy"
    a am start -n $APP/.MainActivity > /dev/null; sleep 3; report "back in the app: takeover, no copy"
    history
    a cmd notification set_dnd off > /dev/null 2>&1 || true ;;
  again)
    seed 40 critical 2
    a input keyevent SLEEP; until_time $((due + 6)); report "due: rings, takeover up"
    a input keyevent POWER; sleep 3; report "power button: a silent copy, asleep"
    until_time $((due + 126)); report "due again: rings, awake, takeover up"; history ;;
  doze)
    seed 70 normal
    a input keyevent SLEEP; sleep 5; a dumpsys battery unplug; a dumpsys deviceidle force-idle
    until_time $((due + 6)); report "due, Doze is $(a dumpsys deviceidle get deep 2> /dev/null || true)"; history
    a dumpsys deviceidle unforce > /dev/null 2>&1 || true; a dumpsys battery reset ;;
  restart|during)
    if [ "$2" = restart ]; then seed 120 critical; else seed 31 critical; fi
    a locksettings set-pin 1234; HAS_PIN=yes
    # `adb reboot` does not wait for Android to save that the app is no longer
    # force-stopped, and a stopped app is woken for nothing.
    sleep 15
    adb -s "$SERIAL" reboot; sleep 5; adb -s "$SERIAL" wait-for-device
    wait_for has_started; echo "started at $(date +%T)"
    until_time $((due + 6)); sleep 12
    wait_for is_sounding # A slow machine is still starting up.
    report "due, not unlocked: rings without saying what"
    wait_for unlock; sleep 10; report "unlocked: quiet, and named"; history ;;
  *) echo "unknown check: $2" >&2; exit 2 ;;
esac
