# Google Play listing for Pauselet

What the Play Console asks for, ready to paste. The text is the App Store
listing's ([app-store-listing.md](app-store-listing.md)) with the iPhone wording
taken out. Google's rules were read on 28 December 2026; the page is linked
beside each one, and the ones marked **check** were not settled by it.

**Not done yet:** a developer account, the signing
key ([releasing.md](releasing.md#google-play)), the feature graphic, the
screenshots, the privacy page's Android edits, and the real-phone checks
([Android/TESTING.md](../Android/TESTING.md)).

## Store listing

| Field | Value |
|---|---|
| App name (30) | `Pauselet: Break Reminders` (25), or `Pauselet` |
| Package name | `com.pauselet.pauselet` (fixed for good by the first upload) |
| Default language | English (Australia) |
| App or game, free or paid | App, Free |
| Category | Health & Fitness |
| Website | `https://pauselet.com` |
| Email | `support@myaccessibility.ai` |
| Privacy policy | `https://pauselet.com/privacy.html` |

### Short description (80)

```
Reminders from a quiet nudge to a full-screen alarm, with a spoken physio coach.
```
(80 characters)

### Full description (4000)

```
Pauselet reminds you to move, stretch, drink water and work through the exercises a physiotherapist gave you, with as little ceremony as each reminder deserves.

It was built for a wheelchair user who needed pressure-relief reminders that could not be missed. It turned out to be useful for anyone who sits too long.

FOUR LEVELS OF INTERRUPTION
Every reminder has a priority, and the priority decides how loudly it arrives:
• Subtle: silent. A small card that fades on its own while the app is open, and a quiet notification otherwise.
• Normal: a standard notification.
• Important: a notification with sound that appears over what you are doing.
• Critical: a real alarm that rings on Silent and takes over the screen until you acknowledge it.

Each level has its own colour: teal, blue, orange or red. The reminder's icon wears it in the list and in History, so you can see at a glance what matters.

Use Subtle for the nudges you want ten times a day and Critical for the one thing that genuinely cannot wait.

SCHEDULES THAT MAKE SENSE
• Repeating: every 20 minutes, every 2 hours, measured from the last time it fired, or at set times through the day.
• Daily: at a fixed time, every day or every few days.
• Weekly: at a fixed time on the days you choose.

Mark a reminder done and it does what you would expect: a repeating reminder buys you a full interval of peace, and doing a daily task early uses up today's slot rather than firing again later.

EXERCISE PROGRAMMES WITH A VOICE COACH
A reminder can carry a whole exercise programme. Each exercise has sets, reps, a hold time and rest periods. Press Start and Pauselet counts each rep and rest for you, or Start All to run the whole programme with one tap. Turn on the voice coach and it speaks every cue aloud, "Set 1, rep 1. Hold for 5 seconds", so your eyes stay off the screen and your form stays intact.

Setting up a programme is fast: paste the text your physiotherapist wrote and Pauselet reads it into editable rows. Nothing is added until you confirm.

SEE WHETHER YOU ARE ACTUALLY DOING THEM
Every time a reminder fires, the outcome is recorded: done, snoozed, dismissed or missed. The History screen turns that into a per-reminder adherence summary over the last day, week or month.

QUIET WHEN YOU NEED IT
• Quiet hours silence reminders overnight, with an option to let critical ones through.
• Pause everything for 30 minutes, an hour, two hours, or until you say so. A timed pause lifts by itself without a pile-up of overdue reminders.
• A backlog from a night's sleep is absorbed, not replayed.

BUILT FOR ACCESSIBILITY
Every setting has a real explanation button, so it works with Switch Access and TalkBack. Times and counts can be typed as well as stepped.

PRIVATE BY DESIGN
There is no account and no tracking. Your reminders stay on your phone, and in your own Google backup if you have that turned on. The only optional network feature is interpreting pasted exercise text with AI, which uses your own OpenAI key and is off until you add one.

Pauselet is free, and its source is public. It is also available for Mac and Windows at pauselet.com.
```

### Release notes (500), first release

```
Pauselet's first release for Android.

• Four priority levels, from a quiet card to a real alarm that rings on Silent
• Repeating, daily and weekly schedules
• Exercise programmes with a spoken coach
• Paste a physiotherapist's handout to set up a programme in seconds
• History and adherence
• Quiet hours and pausing
```

### Images ([rules](https://support.google.com/googleplay/android-developer/answer/9866151))

| Image | Needs | Have |
|---|---|---|
| Icon | 512 × 512 PNG, up to 1 MB | `Android/store/icon-512.png` |
| Feature graphic | 1024 × 500, JPEG or PNG without alpha | **to make** |
| Phone screenshots | 2 to 8, 9:16 or 16:9, sides 320 to 3840 px | **to capture**, from a release build |
| Tablet screenshots, 7 and 10 inch | at least 4, 9:16 or 16:9, sides 1080 to 7680 px | **to capture** |

Take them in this order, as for the App Store: the takeover with a three-exercise
programme, the list, Import from Text with its rows, the editor, Settings,
History with real completions.

## App content

### Exact alarms

Pauselet asks for `USE_EXACT_ALARM`, which Google keeps for alarm clocks, timers
and calendars ([policy](https://support.google.com/googleplay/android-developer/answer/9888170);
**check** the wording of the form). Answer that it is an **alarm app**:

```
Pauselet is an alarm and reminder app. The user sets the times, and a Critical reminder is an alarm: it rings on the alarm volume and takes over the lock screen until it is answered. It was built for a wheelchair user's pressure-relief schedule, where a reminder that arrives late has failed.
```

If Google refuses, build with `-Ppauselet.alarmApp=false` and upload that. The
app then asks each user for permission instead.

### Full-screen notifications

Allowed without asking only for apps whose core purpose is alarms or calls, and
a declaration is needed
([rules](https://support.google.com/googleplay/android-developer/answer/13392821)).
Declare **setting an alarm**, with the same text. If refused, nothing needs
rebuilding: the alarm still rings, and Settings › Permissions tells the user how
to allow the full screen.

### Data safety

Google counts data as *collected* when the app sends it off the phone at all,
"irrespective of whether data is transmitted to you or a third-party server"
([rules](https://support.google.com/googleplay/android-developer/answer/10787469)).
Apple's label does not, so **the two answers differ**: "Data Not Collected" is
right there and wrong here. The rules do not mention an app that uses the user's
own OpenAI key. The careful answer is to declare it:

| Question | Answer |
|---|---|
| Collects or shares any of the listed data? | **Yes** |
| Types | **Health info** and **Fitness info**: the exercise text the user pastes |
| Collected | Yes, **optional**: only with the user's own key, when they press Interpret with AI |
| Shared | No, under the exemption for a transfer the user starts and expects. Settings says the text goes to OpenAI where the user enters their key, and the button does not exist until then |
| Purpose | App functionality |
| Processed ephemerally | No: what OpenAI keeps depends on the user's account with them |
| Encrypted in transit | Yes |
| Can users ask for deletion | We hold nothing. Deleting is between the user and OpenAI |

Google's own device backup is the user's, not the app's, and is not declared. The
backup holds `data.json` and never the OpenAI key.

### Health apps

Every app must fill this in
([rules](https://support.google.com/googleplay/android-developer/answer/14738291)).
Choose **Activity and Fitness**, and **Physical Therapy and Rehabilitation**. Do
not choose Medical Device Apps: Pauselet diagnoses and treats nothing, and it is
not regulated.

### The rest

| Form | Answer |
|---|---|
| Ads | No |
| App access | Everything is available without an account. Interpret with AI needs the user's own OpenAI key and is not needed for review |
| Content rating | No to every question |
| Target audience | 18 and over, which avoids the rules for children's apps |
| News, government, financial | No |
| Foreground services | None used |

## Getting to release

1. **Internal test:** upload the bundle, install it from Play, and run
   [Android/TESTING.md](../Android/TESTING.md) on real phones. The rating sheet
   can only be seen in a copy that came from Play.
2. **Closed test:** a personal developer account made after 13 November 2023
   needs 12 testers opted in for 14 days running before it can publish
   ([rules](https://support.google.com/googleplay/android-developer/answer/14151465);
   the page does not say whether an organisation's account is exempt).
3. **Production**, then add the link to `README.md`, the About screens and
   pauselet.com.
