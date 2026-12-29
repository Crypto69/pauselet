# Releasing Pauselet

One tag releases every platform. Pushing `v1.0.0` builds, tests and
publishes a Mac app, a Windows app, an Android app and an iOS archive as a
single GitHub Release, and builds the bundle for Google Play, so a change to the
shared core cannot reach Mac users while quietly missing everyone else.

## Cutting a release

1. Bump `VERSION` at the repository root — the one place the number lives
   (and the local-build floor in `Windows/Directory.Build.props`, which
   should track it).
2. Write what changed in `docs/release-notes/<version>.md`. The release
   workflow puts it above the install instructions; without it the release
   has only GitHub's generated commit list.
3. Commit both.
4. Tag and push:

   ```sh
   git tag v1.0.0
   git push origin v1.0.0
   ```

5. Watch it at <https://github.com/Crypto69/pauselet/actions>. It takes roughly
   ten minutes, most of it Apple's notary service.

The tag is authoritative: if `VERSION` disagrees, the tag wins and the run logs
a warning. The version reaches each platform from `scripts/version.sh` —
`build_app.sh`'s Info.plist on macOS, `MARKETING_VERSION` on iOS, `-p:Version=`
on Windows, and `Android/app/build.gradle.kts` runs the script itself.

## What a release contains

| Asset | What it is |
|---|---|
| `Pauselet-<v>.zip` | macOS 13+, Developer ID signed and notarized |
| `Pauselet-<v>-windows-x64.zip` | Windows 10 1809+, self-contained — no .NET to install |
| `Pauselet-<v>-ios-archive.zip` | An unsigned `.xcarchive`, proof the iPhone build is good |
| `Pauselet-<v>-android.apk` | Android 8+, signed. Only when the [Android key](#the-android-key) is set; without it the release has no APK |
| `Pauselet-macOS.zip`, `Pauselet-Windows-x64.zip`, `Pauselet-Android.apk` | Copies of the three apps under names that never change |

The website's download buttons use the fixed names:

- <https://github.com/Crypto69/pauselet/releases/latest/download/Pauselet-macOS.zip>
- <https://github.com/Crypto69/pauselet/releases/latest/download/Pauselet-Windows-x64.zip>
- <https://github.com/Crypto69/pauselet/releases/latest/download/Pauselet-Android.apk>
  (works from the first release that carries an APK)

GitHub resolves `latest` to the newest release that is not a prerelease, so
those links follow each new release without the site changing. A tag with a
suffix (`v0.0.1-test`, `v1.5.0-rc1`) is published as a prerelease for that
reason. Do not rename the fixed-name copies: every download link out there
would break.

**The apps' update check depends on them too.** The direct-download Mac app
and the Windows zip build read
`https://api.github.com/repos/Crypto69/pauselet/releases/latest` at launch and
every 12 hours. When the tag is newer than the running copy, the quick menu
shows **Update to x.y.z…** under Settings. It downloads `Pauselet-macOS.zip` or
`Pauselet-Windows-x64.zip` by that exact name and checks the SHA-256 that GitHub
publishes for it. On the Mac it also checks that the app inside carries a
Developer ID signature from the same team. Every copy already installed looks
for these names, so renaming them would leave every user without updates, and
the error would be invisible. The rest of the contract:

- The tag is the version (`v1.4.0`), compared number by number.
- Drafts and prereleases are never offered; `latest` leaves them out.
- A release whose file has not finished uploading is skipped until the next
  check, so there is no harm in a release existing for a minute without assets.
- The window shows the section under `## What's new…` in the release notes
  (`docs/release-notes/<v>.md`), up to the next `##` heading.
- The App Store and Microsoft Store builds have no update check; the stores
  update them.
- The Android app has none either, wherever it came from: someone who installed
  the APK has to come back for the next one.

`SIGN_IDENTITY=<Developer ID hash> ./scripts/update_check.sh` runs the Mac
path end to end against made-up feeds, offline: a signed 99.0.0 is accepted, a
wrong checksum and an ad-hoc signed impostor are refused. `REAL_FEED=1` adds a
copy stamped 1.0.0 reading the real feed, which downloads and checks the newest
real release.

Each platform runs its own suite before building — `swift test`, `dotnet test`,
`PauseletTests` on a simulator and Gradle's — and the release job needs all four, so a
red suite anywhere means no release rather than a partial one.

The iOS archive is deliberately not installable: Apple only allows that through
TestFlight or the App Store. It ships so the iPhone build is never silently
skipped, and so the exact binary and its symbols can be inspected.

### Why the Windows build looks the way it does

It is a **self-contained** publish, so the .NET runtime travels inside the zip
and the app runs on a machine with nothing installed:

```sh
dotnet publish Windows/Pauselet.App/Pauselet.App.csproj \
  --configuration Release --runtime win-x64 --self-contained true \
  -p:Version=1.0.0 -p:DebugType=none --output publish/win-x64
```

That is ~188 MB unpacked, ~75 MB zipped — the price of no runtime
prerequisite. Two options deliberately left off:

- **`PublishSingleFile`** — WPF's native DLLs (`wpfgfx_cor3`,
  `PresentationNative_cor3` and three others) stay loose beside the exe
  regardless, so it is not really one file. It saves about 4 MB of download and
  is the most likely thing to disturb the unpackaged toast COM registration.
- **`PublishTrimmed`** — WPF is not trim-safe, and the app leans on
  reflection-driven XAML and SAPI COM interop. A trimmed build would pass CI
  and crash at launch.

`win-x64` only: Windows on ARM emulates x64, and a second RID would double the
size of every release. Adding `win-arm64` later is one more publish and zip
step.

## One-time signing setup

Notarization matters here for more than Gatekeeper warnings: macOS will not
grant notification authorization to an app it does not fully trust, so an
un-notarized build falls back to the app's own card instead of posting real
system notifications.

The workflow needs five secrets. Gather them into a folder:

| File | What it is |
|---|---|
| `cert.p12` | Developer ID Application certificate, exported from Keychain Access |
| `cert-password.txt` | the password chosen at export, one line |
| `AuthKey_<ID>.p8` | App Store Connect API key — App Store Connect → Users and Access → Integrations → App Store Connect API. The Developer role is enough. |
| `ids.txt` | two lines: `KEY_ID=<the key's ID>` and `ISSUER_ID=<uuid>` |

Then upload them and delete the folder:

```sh
sh scripts/set_github_secrets.sh ~/Desktop/pauselet-signing
rm -rf ~/Desktop/pauselet-signing
```

That sets `MACOS_CERT_P12`, `MACOS_CERT_PASSWORD`, `APPLE_API_KEY_ID`,
`APPLE_API_ISSUER_ID` and `APPLE_API_KEY_P8`. It is all five or none: a signed
but un-notarized app is still blocked by Gatekeeper, so a partial set would
produce a build that claims to be signed and still will not open. With none set
the workflow still runs and produces an ad-hoc signed Mac zip, and the release
notes say so honestly instead of promising notarization.

The certificate expires every few years; renewing it means re-exporting and
re-running the script.

## Signing and notarizing by hand

Still supported, and unchanged apart from `notarize.sh` now taking arguments:

```sh
SIGN_IDENTITY="Developer ID Application: Christian Venter (4R94388LH8)" ./scripts/build_app.sh
ditto -c -k --keepParent dist/Pauselet.app dist/Pauselet-1.0.0.zip
./scripts/notarize.sh dist/Pauselet.app dist/Pauselet-1.0.0.zip
```

This uses the `reminder-notary` keychain profile. If you have not set one up:

```sh
xcrun notarytool store-credentials "reminder-notary" \
  --apple-id "you@example.com" --team-id "4R94388LH8" \
  --password "xxxx-xxxx-xxxx-xxxx"
```

(an app-specific password from <https://appleid.apple.com>). In CI the same
script takes an API key instead, picked up from the environment.

## Testing a change to the workflow

Two ways, neither of which publishes anything:

- **Run it without a tag** — the *Release* workflow has a manual trigger. It
  builds and checks every platform and skips the publishing step.
- **Use a throwaway tag** for a full rehearsal including the release itself:

  ```sh
  git tag v0.0.1-test && git push origin v0.0.1-test
  # inspect the release, then tear it down
  gh release delete v0.0.1-test --yes
  git push --delete origin v0.0.1-test
  git tag -d v0.0.1-test
  ```

  Assets come out named `Pauselet-0.0.1-test-*.zip`, so there is no mistaking
  one for real.

## Before the first real release

Download each asset and check it on the real thing:

- **macOS** — unzip, drag to Applications, confirm it opens with no Gatekeeper
  prompt and that notifications are granted.
- **Windows** — unzip and double-click `Pauselet.exe` on a machine with **no**
  .NET Desktop Runtime installed, and confirm toast notifications work. This is
  the least-proven claim in the pipeline: every previous Windows build was
  framework-dependent with the runtime installed machine-wide. `Windows/TESTING.md`
  has the notification matrix.
- **iOS** — the archive should open in Xcode's Organizer.
- **Android** — `Android/TESTING.md`, on a real phone, with the APK from the
  release. Then install the next release's APK over it: the reminders must stay.

## The Android key

An Android app is known by the key that signed it. A phone takes an update only
if it carries the same key as the copy installed; otherwise the user has to
uninstall first, and loses their reminders. So one key signs the APK on GitHub,
and Google Play is given a copy of the same key (below), so that a phone can
move between the two.

**Lose this key and nobody who installed the APK can ever be updated.** Nobody
can replace it, Google included. Keep the file and its password in a password
manager as well as here. `signing/` is ignored by git.

```sh
keytool -genkeypair -v -keystore signing/pauselet-android.keystore \
  -storetype PKCS12 -alias pauselet -keyalg RSA -keysize 4096 -validity 10000
base64 -i signing/pauselet-android.keystore | gh secret set ANDROID_KEYSTORE
gh secret set ANDROID_KEYSTORE_PASSWORD   # these three ask for the value
gh secret set ANDROID_KEY_ALIAS           # pauselet
gh secret set ANDROID_KEY_PASSWORD        # the same as the keystore's
```

It is all four or none. With none, the run warns, the release has no APK, and
the bundle is unsigned, which Play refuses. The run prints the certificate's
SHA-256; it must be the same for every release.

To build a signed APK by hand, set `PAUSELET_KEYSTORE` (a full path),
`PAUSELET_KEYSTORE_PASSWORD`, `PAUSELET_KEY_ALIAS` and `PAUSELET_KEY_PASSWORD`,
then run `./gradlew :app:assembleRelease` in `Android/`. It lands in
`app/build/outputs/apk/release/app-release.apk`. For the Play bundle, run
`:app:bundleRelease` instead.

**Google's developer verification.** Google plans during 2027 to make phones
everywhere warn about, and delay, apps from developers it has not verified,
downloaded APKs included. Registering the package name and this key avoids it;
an account in the Play Console covers apps distributed outside Play too
([Google's page](https://developer.android.com/developer-verification), read on
29 December 2026).

## Google Play

The bundle is not attached to the GitHub Release, because a phone cannot install
one. Each run keeps it as the workflow artifact
`android`, as `Pauselet-<v>-android.aab`. Download it from the run and upload it
in the Play Console. The version code is the commit count, so every upload's is
higher than the last.

**Signing, once, before the first public release there.** Google signs what Play
installs, by default with a key it makes itself, and then a copy from Play and a
copy from GitHub could not update each other. Instead choose **Change app
signing key** in the Play Console and upload the [Android key](#the-android-key).
It can be chosen only until the app reaches open testing or production
([rules](https://support.google.com/googleplay/android-developer/answer/9842756)).
The same key then signs the uploads too. Google would rather the upload key were
a separate one; that would need its own secrets and a second signing step here.

**Before the first upload:** the real-phone checks in
[Android/TESTING.md](../Android/TESTING.md), and the listing and declarations in
[play-store-listing.md](play-store-listing.md).

## Adding TestFlight later

The archive step is built so this is additive rather than a rewrite:

1. Drop the four `CODE_SIGN*` overrides from the archive step.
2. Import an Apple Distribution certificate into a throwaway keychain — the
   same step the macOS job already uses — and either keep automatic signing
   with `-allowProvisioningUpdates` (which the existing API key covers) or
   switch to manual signing with a downloaded profile.
3. Add `-exportArchive` with an `ExportOptions.plist` using
   `method: app-store-connect`, producing a `.ipa`.
4. Upload with `xcrun altool --upload-app`, using the same
   `APPLE_API_KEY_ID` / `APPLE_API_ISSUER_ID` secrets.

`CURRENT_PROJECT_VERSION` is already the commit count, which satisfies App Store
Connect's requirement that each upload's build number increase.

One thing still outstanding for a real iOS release: the time-sensitive
notification entitlement needs the capability enabled on the App ID
(`docs/BUG_REVIEW_2026-09-08.md`, N2).

## If a run stalls

The iOS job needs the `macos-26` runner for AlarmKit and the iOS 26 SDK. GitHub
retires runner image labels eventually, and a retired label leaves jobs queued
rather than failing. If the iOS job never starts, bump the label in
`.github/workflows/release.yml` (and `ci.yml`) to the current image and re-tag.
