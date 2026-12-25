# Baseline Profile and Startup Profile

See [AGENTS.md](../../AGENTS.md) for the rules.

## What is set up

- `:app` applies the `androidx.baselineprofile` plugin and depends on `androidx.profileinstaller`, which
  installs the bundled profile on sideloaded installs (GitHub releases, F-Droid) and after updates.
- `baselineProfile` in `app/build.gradle.kts`:
  - `dexLayoutOptimization = true`: R8 lays out the code of the Startup Profile first in the DEX files;
  - `automaticGenerationDuringBuild = false`: release builds, CI included, never start an emulator;
  - `mergeIntoMain = true` and `saveInSrc = true`: one profile in `app/src/main/generated/baselineProfiles/`
    serves the `generic`, `google` and `foss` flavors, and it is committed with the sources.
- `:baselineprofile` (`com.android.test`) holds the generators:
  - `StartupProfileGenerator`: cold start of `MainActivity` until the first frame and the browser UI
    (`includeInStartupProfile = true`), written to `startup-prof.txt`;
  - `BaselineProfileGenerator`: the critical journeys (`includeInStartupProfile = false`), written to
    `baseline-prof.txt`: cold start with the saved tabs restored, the TV bar (Back on the remote) and the tab
    strip, the bookmarks panel and the history screen scrolled, a local page opened through a VIEW intent,
    and its video played in the built-in player, with the player menu.
  - The pages come from `LocalVideoServer`, an HTTP server on `127.0.0.1` inside the test APK that serves
    `assets/sample.mp4`, so generation needs no network. The videos of a page are only detected when their
    address is http or https.
  - The journeys follow the interface on screen: the TV interface on TVs and on screens of 600dp or more,
    the phone interface on touch phones.
- Until the profiles are generated, release APKs only bundle the Baseline Profiles of the AndroidX libraries.

## Generating the profiles

Generation needs a device with Android 13 (API 33) or newer, or a rooted device, and a machine with KVM
for the emulator.

### Gradle Managed Device (default)

`:baselineprofile` defines the managed device `tabletApi34`: Pixel Tablet, API 34, AOSP image
(`system-images;android-34;default;x86_64`). A tablet is used because, on Auto, screens of 600dp or more
get the TV interface. `useConnectedDevices = false`, so no attached device is needed.

SDK packages needed (with `ANDROID_HOME` pointing at the SDK):

```bash
sdkmanager "platform-tools" "emulator" "platforms;android-37.1" "build-tools;37.0.0" \
    "system-images;android-34;default;x86_64"
```

Generate and commit:

```bash
./gradlew :app:generateBaselineProfile
ls app/src/main/generated/baselineProfiles/   # baseline-prof.txt and startup-prof.txt
git add app/src/main/generated/baselineProfiles
```

`generateBaselineProfile` runs the generators once per flavor (`generic`, `google`, `foss`) and merges the
results. The flavors share the same code, so the runs repeat the same journeys.

### Connected device

With an Android 13+ device or TV connected over ADB:

```bash
./gradlew :app:generateBaselineProfile -Pandroidx.baselineprofile.forceonlyconnecteddevices=true
```

## Checking the result

```bash
./gradlew :app:assembleGenericRelease
unzip -l app/build/outputs/apk/generic/release/app-generic-release-unsigned.apk | grep dexopt
```

`assets/dexopt/baseline.prof` grows once the generated profile is committed. Regenerate the profiles when
the startup path or the journeys above change.
