# Pauselet for Android: full parity with iOS

## Context

Pauselet ships on macOS, iOS and Windows (1.4.1). There is no Android version. The goal is an Android app that does everything the iPhone app does, with the same wording and rules, and reads the same `data.json` format.

**Your decisions (28 Dec 2026):** native Android look (Material 3), Google Play only, no Play developer account yet, no Android phone yet.

**Approach:** a Kotlin and Jetpack Compose app in a new `Android/` folder. The engine is a line-for-line Kotlin port of `ReminderCore`, with its tests ported too. This is how Windows was done, and it worked: the tests are the specification. The Swift, iOS and Windows code is not changed.

**Two long waits to start now, both yours:**
1. **Play organization account.** Google requires one for health apps, and Pauselet is listed under Health & Fitness on the App Store. It needs a D-U-N-S number, which reportedly takes up to 30 days. Register it as MyAccessibility.ai or Collectaeon.
2. **A physical phone.** Phases 0 to 6 can be built on emulators. Release cannot happen without a real phone, ideally a Pixel, plus a Samsung through a tester.

## What "100%" means on Android

| iOS feature | Android version |
|---|---|
| Four tabs: Reminders, History, Settings, About | Same tabs and copy, bottom navigation bar |
| List: next-up header, live countdowns, enable switch, pause menu (30 min, 1 h, 2 h, until resumed), swipe Done / Edit / Delete, long-press Duplicate | Same |
| Editor: every field, validation, quiet-hours and warning cautions, Preview | Same, with Material time pickers |
| Subtle: silent notification, or in-app card | Low-importance channel, or same card |
| Normal: banner, no sound | High-importance channel with no sound |
| Important: time-sensitive notification with sound | High-importance channel, reminder category. Do Not Disturb override is the user's choice per channel |
| Critical: AlarmKit alarm with Done / Open, pierces Silent | Exact alarm, plus full-screen notification that rings on the **alarm** volume |
| Critical in-app takeover, countdown, auto-finish, snooze-only / locked levels, hand-off to Lock Screen | Same, in its own activity, shown directly over the lock screen |
| Warning before a takeover ("Got it") | Same, as a notification that only clears itself |
| Exercises: list, reorder, text import, AI import, voice coach, Start All | Same |
| Quiet hours, snooze length, sounds, permissions screen | Same, plus rows for full-screen access and battery limits |
| App Store rating request | Play In-App Review, same `RatingPrompt` rule |
| Live Activity widget | Not needed: the iOS app only uses its alert state, which the ringing notification covers |
| Music / Spotify | Absent on iOS too. The setting is still kept in the file |
| iPad layouts | Adaptive layouts for tablets and foldables |

### Deliberate differences (please check these)

- **History is more accurate.** Android runs Pauselet's own code at every fire, so nothing is guessed. The iOS "what it could witness" footnote is replaced.
- **An ignored Critical interval reminder rings again** at its next interval, like the Mac. On iOS it stays quiet until you respond or open the app.
- **Sound "None" is truly silent**, with no vibration. iOS cannot promise that.
- **The ringing goes quiet after 10 minutes**, but the notification stays.
- **The screen stays on while the coach is running.** iOS has no such code, so auto-lock pauses the coach mid-exercise.
- **Swiping away a ringing alarm** counts as dismissed. If the takeover is locked, a silent copy returns.

## Architecture

```
Android/
  core/   plain Kotlin module, no Android imports; tests run on the Mac in seconds
  app/    Compose UI, alarms, notifications, speech, Keystore
```

- **IDs and versions:** `com.pauselet.pauselet`; minSdk 26, targetSdk 36 (Play's current minimum), compileSdk 37. Version name and code come from `scripts/version.sh` (`APP_VERSION`, `BUILD_NUMBER`).
- **Tools:** AGP 9.5, Kotlin 2.5, Compose BOM 2026.12.00. No Hilt, no Room, no OkHttp: one JSON file and one HTTPS call do not need them.

### How reminders are delivered

This is simpler than iOS, because an Android alarm wakes our code:

1. `WakePlan` (a pure function, like `iOS/PauseletiOS/AlarmPlan.swift`) lists the next wake-ups from `Scheduler.projectedFires` and `projectedWarnings`.
2. Critical, Important and warnings use `setAlarmClock`, which Doze never delays. These are armed **two fires deep**, so one crash cannot break the chain. Subtle and Normal use `setExactAndAllowWhileIdle`.
3. The receiver calls `engine.tick()`, which decides and records everything, then re-arms.
4. One presenter routes the result: app in front means takeover or card; otherwise a notification.
5. Everything re-arms after reboot, app update, clock or time-zone change, and exact-alarm permission change. An hourly WorkManager job is a backstop.
6. `absorbBacklogFromDowntime()` runs only after reboot or a cold app launch, never in an alarm receiver. Otherwise a Doze-delayed reminder would be recorded as missed.

**Ringing:** the notification itself loops the sound (`FLAG_INSISTENT`, alarm audio usage). This should avoid a foreground service, its Play declaration, and Android 17's background-audio limits. Phase 0 proves it; the fallback is a `systemExempted` foreground service.

**Channels:** Android fixes a channel's sound once created, so each tier-and-sound pair gets its own channel, created on first use.

**Lock screen privacy:** `TakeoverActivity` is separate from `MainActivity`, so the rest of the app is never visible without unlocking.

### Porting traps already known

- **Clock changes:** Apple returns the *end* of a daylight-saving gap; `java.time` shifts by the gap's length. Port `SlotAt` from `Windows/Pauselet.Core/Scheduler.cs`.
- **JSON:** hand-write the encoder from `Windows/Pauselet.Core/Json.cs` (key order, `" : "` spacing, `\/`, uppercase UUIDs, whole-second dates).
- **Regex:** Android and desktop Java use different regex engines, so importer tests must run on both.
- **Voices:** hide voices that need the network, or cue text would leave the phone.
- **Silent Important reminders:** use `playsSound(for: reminder)`, not the tier version (see "iOS bug found").

## Phases

Each phase ends with its tests green and a commit on the `android-port` branch.

**0. Setup and alarm proof**
- Install SDK command-line tools and API 26, 34, 36 and 37 emulator images. Put the emulators on ExternalHD; the internal disk has only 31 GB free.
- Gradle skeleton, and `.github/workflows/android.yml` modelled on `windows.yml`.
- Throwaway spike: alarm to lock-screen takeover to looping sound, with the app killed, in Doze, on Silent and in Do Not Disturb.
- **Gate:** choose notification ringing or the foreground service before building on it.

**1. Core port**
- Translate `Sources/ReminderCore` and `Sources/ReminderAI`, using the C# port as a second reference. Leave out `UpdateFeed`.
- Translate the matching test suites one for one, including the golden files from `Windows/Pauselet.Core.Tests/Fixtures`.
- **Gate:** golden files match byte for byte; `AdvanceStepTests` passes.

**2. Delivery**
- `WakePlan`, receivers, channels, notifications and actions, permission handling with fallbacks.
- `AppModel` equivalent: takeover queue, hand-off, 5-second foreground tick.
- After a reboot, before first unlock, a minimal snapshot (times and sound only) lets Critical alarms still ring with a generic "unlock to see" message.
- Port the scenarios in `NotificationPlanTests`, `AlarmPlanTests` and `TakeoverLockTests`.

**3. Everyday screens**
- Theme, tier colours, icons (Material Symbols, mapped as in `Windows/Pauselet.App/SymbolMap.cs`), and the four iOS sounds converted to OGG.
- List, editor, History, Settings, About, subtle card.

**4. Takeover**
- Same colours, glow, ring, lock hints and pinned buttons as `TakeoverView.swift`.
- Back gesture blocked; Home hands the reminder to a notification.

**5. Exercises**
- Editor rows, reorder, import sheet, AI settings. The API key is encrypted with Android Keystore and excluded from backups.
- Port `ExerciseCoach.swift` and its 25 tests. Speech uses Android `TextToSpeech`, ducking other audio, and pauses when you leave the app.

**6. Finish**
- Rating request, app icon, tablet layouts, TalkBack, Switch Access, 200% text, 48 dp touch targets.
- Backup includes `data.json` only, matching iOS.
- Update `PARITY.md` (new column), `README.md`, `docs/releasing.md`, and add `Android/README.md` and `Android/TESTING.md`.

**7. Release**
- `release.yml` gains an Android job: tests, then a signed bundle kept as a workflow artifact and uploaded to Play by hand at first. It is not attached to the GitHub release; a signed APK is.
- Store listing from `docs/app-store-listing.md`, screenshots, health and data-safety forms (AI import sends text to OpenAI), and declarations for exact alarms and full-screen notifications.
- Internal test, then closed test with real users, then production. The pauselet.com privacy and download pages need an Android update in their own repo.

## Main risks

| Risk | Plan |
|---|---|
| Google may not accept Pauselet as an "alarm app", so it would lose automatic exact-alarm and full-screen permission | The code handles both cases from Phase 2: the user is asked, sees an orange status row, and gets a heads-up alert as fallback. The listing leads with the alarm function |
| Samsung, Xiaomi and others stop background apps | Battery row in Settings with a direct link; real-phone tests before release |
| Force-stopping the app cancels all alarms | Android allows no way round this. Re-arm on next open, and say so in the README |
| `setAlarmClock` shows an alarm icon and next-alarm time almost constantly | Judge it on a real phone; arguably useful here |

## Verification

- **Core:** `./gradlew :core:test` on the Mac and in CI; importer and JSON suites also on an emulator.
- **Cross-platform:** a `data.json` from the Mac app loads on Android and re-saves identically.
- **App:** Compose UI tests matching the six flows in `PauseletUITests.swift`, plus coach and lock tests.
- **Delivery on emulators (API 26, 34, 36, 37):** force Doze with `adb shell dumpsys deviceidle force-idle`, kill the process, reboot, change time zone, deny each permission. Check that every tier still arrives and History is right.
- **Side by side:** Android and the iOS simulator on every screen, comparing copy and options.
- **Real phone, required before release:** an overnight run with a 20-minute Critical reminder, Silent, Do Not Disturb, lock screen, TalkBack, and a full spoken exercise session.

## iOS bug found while planning (not part of this work)

On iOS, an Important reminder with its sound set to **None** still plays the default notification sound. `iOS/PauseletiOS/NotificationPlan.swift:144` and `NotificationScheduler.swift:314` check the tier, not the reminder. I found this by reading the code and have not run it. It also affects Critical reminders when alarms are not allowed. It is a two-line fix plus tests, best done as a separate change.
