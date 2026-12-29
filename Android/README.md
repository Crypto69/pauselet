# Pauselet for Android

The Android port of Pauselet, at parity with the iPhone app. Kotlin and Jetpack
Compose, for Android 8.0 (API 26) and later, phones and tablets.

| Path | What lives there |
|---|---|
| `core/` | A plain Kotlin port of `ReminderCore` and `ReminderAI`: scheduling, the engine, the data file, the exercise timeline, the text importer. No Android in it |
| `app/` | The app: alarms and notifications (`delivery/`), the voice coach (`coach/`), the screens (`ui/`), and `AppModel`, which joins them |
| `scripts/` | Fetches icons, builds the launcher icon, checks delivery on an emulator |
| `store/` | Images for the Google Play listing |

`data.json` is byte-for-byte the same file the Mac, iPhone and Windows apps
write; golden files in the tests hold it there.

## Building

You need JDK 21 and an Android SDK. Point Gradle at the SDK with `ANDROID_HOME`
or a `local.properties` file; it downloads the platform it needs.

```sh
cd Android
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug
./gradlew :app:installDebug         # onto a connected phone or emulator
```

A signed release APK, the one on GitHub, needs the key:
[docs/releasing.md](../docs/releasing.md#the-android-key).

The version comes from `scripts/version.sh` like every other platform's: the
name from `VERSION` or the tag, the version code from the commit count.

| Switch | What it does |
|---|---|
| `-Ppauselet.alarmApp=false` | Builds without the permission reserved for alarm apps, in case Google Play refuses it. The user is then asked to allow exact alarms, and Settings shows whether they did |
| `-Ppauselet.rating=always` | Asks for a rating after every Done on a takeover; `off` never asks |

## Testing

```sh
./gradlew :core:test :app:testDebugUnitTest   # no device needed
./gradlew :app:lintRelease
./gradlew :app:connectedDebugAndroidTest      # emulators only: it resets the app's data
```

The device tests also run the core suites from `core/src/sharedTest`, because
Android's regular expressions, dates and files are not the desktop JVM's.
[TESTING.md](TESTING.md) covers what has to be checked by hand.

## How delivery works

An Android alarm runs Pauselet's own code, which makes this simpler than the
iPhone app. There is nothing to plan ahead beyond the next wake-up, and nothing
to reconcile afterwards.

- **Alarms carry no content.** `WakePlan` arms the next two moments anything is
  due. The alarm wakes the app, `ReminderEngine.tick()` decides what fires, and
  the next ones are armed. Critical reminders use `setAlarmClock`, which Android
  never delays; the others use `setExactAndAllowWhileIdle`. An hourly job is a
  backstop for phones that drop alarms.
- **One question decides how a fire is shown:** is the app on screen? If so it
  appears in the app. If not it is a notification, and a Critical one rings on
  the alarm volume, on Silent and through Do Not Disturb's usual setting, and
  takes over the lock screen.
- **After a restart or a change of clock** what fell due meanwhile is written off
  as missed, as on the iPhone. A clock set back takes the reminders' own times
  back with it, so none of them waits for the clock to catch up.
- **Ringing** is the notification's own sound, repeated by Android, so it goes
  on even if the app's process ends. It stops at a touch, a key, an answer, or
  after ten minutes; the notification stays.
- **After a restart, before the first unlock,** `data.json` is still encrypted.
  A small file with only times and sounds lets Critical reminders ring anyway,
  without saying what they are.

`AppModel` holds these rules and knows Android only through the `Platform`
interface, so they are tested without a phone.

## Where it differs from the iPhone app

- History is complete: every fire passes through the app, so nothing is guessed.
- An ignored repeating Critical reminder rings again at its next interval.
- Sound "None" is truly silent, with no vibration.
- The screen stays on while a countdown or the coach is running.
- Swiping a ringing alarm away dismisses it, unless its takeover is locked; then
  a silent copy comes back.
- A Critical reminder nobody answered is back in the shade after a restart.
- Some faults in the shared core are fixed here and not yet on the other
  platforms; [PARITY.md](../PARITY.md) lists them.

## What Android does not allow

- **Force stop** in the phone's settings cancels every alarm until Pauselet is
  opened again. No app can work round that.
- **"Total silence"** in Do Not Disturb, and a Do Not Disturb set to block
  alarms, silence Pauselet as well.
- Some makers (Samsung, Xiaomi and others) stop apps in the background on their
  own terms. Settings › Permissions shows when Android itself is restricting
  Pauselet, and links to where that is changed.

## Releasing

The release workflow attaches a signed APK to the GitHub Release and builds the
bundle for Google Play. See [docs/releasing.md](../docs/releasing.md#the-android-key).
