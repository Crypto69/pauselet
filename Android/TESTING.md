# Checking Pauselet for Android by hand

The unit tests hold the rules and the device tests hold the screens. Neither can
say whether an alarm wakes a sleeping phone. This page is for that.

## On emulators

Use Google APIs images for API 26, 34, 36 and 37. Install the debug build, allow
notifications, and **reboot a new emulator once**: Android 8 mutes every
notification until its first restart. Start them with `-no-audio`; the checks
read whether something is sounding and do not need it to be heard.

```sh
sh Android/scripts/check_delivery.sh emulator-5554 critical
sh Android/scripts/check_delivery.sh emulator-5554 again
sh Android/scripts/check_delivery.sh emulator-5554 doze
sh Android/scripts/check_delivery.sh emulator-5554 restart
sh Android/scripts/check_delivery.sh emulator-5554 during
```

| Check | Expect |
|---|---|
| `critical`, when due | `sounding: 1`, screen `TakeoverActivity`, one notification on `critical.submarine` |
| … 20 seconds on | still `sounding: 1` |
| … volume key | `sounding: 0`, the takeover still up, no notification |
| … Home | a silent copy, on `critical.silent` |
| … back in the app | the takeover again, and no copy |
| `again`, power button | `sounding: 0`, `Asleep`, a copy on `critical.silent` |
| … due again | as `critical`, when due, and `Awake` |
| `doze`, when due | Doze is `IDLE`, a notification on `normal.silent` |
| `restart`, not unlocked | `sounding: 1`, a notification called `before-unlock` (not on API 26 images, which are not encrypted, so the reminder itself shows) |
| `during`, not unlocked | the same, though it fell due before the phone had started |
| … unlocked, 10 seconds on | `sounding: 0`, the reminder by name |
| History, every time | `fired` on the second it was due |

Then, by hand:

- [ ] With another app open, a Critical reminder is a heads-up that rings. Swiping
      it away stops it; with a locked takeover a silent copy comes back.
- [ ] Change the time zone: a daily reminder moves to the same time there.
- [ ] Turn off, one at a time, notifications, full-screen alarms and (in a build
      with `-Ppauselet.alarmApp=false`) exact alarms. Settings › Permissions says
      so in orange, and each row opens the right page.
- [ ] Text at 200%, dark mode, a tablet, and landscape: nothing cut off.

## On a real phone, before a release

An emulator has no maker's battery saver, no speaker and no pocket. None of this
has been done yet.

- [ ] Overnight, screen off, on battery: a Critical reminder every 20 minutes.
      Every one rings, and History has them all to the second.
- [ ] The same on a Samsung, whose battery saver is the strictest.
- [ ] On Silent, and with Do Not Disturb on: it can be heard.
- [ ] Locked with a PIN: the takeover shows over the lock screen, and Done works
      without unlocking.
- [ ] Judge the alarm icon in the status bar and "next alarm" on the lock screen,
      which are there almost all the time. Is that helpful or a nuisance?
- [ ] A whole spoken exercise session with music playing: the music dips and
      comes back; a call pauses it.
- [ ] TalkBack: read the list, add a reminder, answer a takeover while it rings.
- [ ] Switch Access: the same three.
- [ ] A copy from Play's internal test asks for a rating after Done.
