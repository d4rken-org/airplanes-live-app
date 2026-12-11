# Development Commands

## Build

```bash
# Compile (local testing - use FOSS debug flavor)
./gradlew :app:compileFossDebugKotlin --no-daemon

# Build APKs
./gradlew app:assembleFossDebug
./gradlew app:assembleGplayRelease
# assembleGplayRelease/assembleGplayBeta also write a Play-signed APK to app/build/outputs/apk_gplay_signed/<buildType>/,
# skipped when ~/.config/projects/eu.darken.apl/signing-gplay.properties is absent

# Verify R8 obfuscation (after touching any ProGuard/R8 rule file)
./gradlew :app:assembleGplayRelease :app:assembleFossRelease :app:bundleGplayRelease -x signGplayReleaseApk
bash tools/check-obfuscation.sh
```

## Test

```bash
# Unit tests
./gradlew testFossDebugUnitTest
./gradlew testGplayDebugUnitTest
```

## Lint

```bash
./gradlew lintVitalFossBeta
./gradlew lintVitalGplayRelease
```

## Install

- Observation: `./gradlew :app:installFossDebug` installed on every connected device and emulator. Only
  `ANDROID_SERIAL=<serial>` restricted it; `-Pandroid.injected.device.serial` was ignored. Prefer
  `assembleFossDebug` plus `adb -s <serial> install -r <apk>`.

## Debugging

```bash
adb logcat -v time | grep "APL:"  # Filter app logs (add -d for a dump)
```

Tags are `APL:<Area>:<Sub>` (`logTag()` in `common/debug/logging/LogExtensions.kt`), so `-s APL:V` matches no tag.

## Local build pitfalls

Environment problems seen locally, not code issues:

- Android Studio can write an untracked `gradle/gradle-daemon-jvm.properties` when it opens a checkout
  (seen with `toolchainVersion=25`; the file isn't in `.gitignore`). On JDK 25 Robolectric tests failed
  en masse (`Unsupported class file major version 69`, `NoClassDefFoundError android/webkit/RoboCookieManager`).
  Move the file aside for test runs.
- Kotlin compile OOM (`Not enough memory to run compilation`): the Kotlin daemon inherits the 2 GB
  `org.gradle.jvmargs` from `gradle.properties` and can be shared with other builds.
  `-Pkotlin.daemon.jvmargs=-Xmx6g` starts a separate daemon with more heap without editing tracked config.
  `--max-workers` alone didn't help.
- CI dependency downloads failing with HTTP 429: re-run the failed jobs first (`gh run rerun <id> --failed`).
  Every Gradle job sets up through the shared action `d4rken-org/.github/actions/android-setup`. Each job
  restores its own `gradle/actions/setup-gradle` entry, and only `main` writes them, so a dependency that only
  a PR adds is fetched on each PR run until `main` has cached it. Release jobs run on tags with a read-only
  cache: they restore an entry written by a dispatch on `main`, or else the most recent entry for the same OS.
  Google's Maven Central mirror sits ahead of Maven Central. It's probed at setup and skipped with a warning when
  unreachable, and the build then goes straight to Central. If the mirror itself answers 429 or 5xx, the build
  fails rather than falling through to Central. Robolectric downloads its android-all jars from the mirror on
  every unit test run, uncached, and from Central only when the mirror probe failed.

## Build Variants

- **Flavors:** `foss` (F-Droid), `gplay` (Google Play)
- **Build types:** `debug`, `beta`, `release`
- **Min SDK:** 26 | **Target SDK:** 36 | **Compile SDK:** 37

## Commit Messages

Format: `<area>: <description>` (user-friendly for changelogs)
Areas: Map, Search, Feeder, Watch, Common, UI, Build

## Important Locations

- Database schemas: `app/schemas/`
- ProGuard rules: `app/proguard/`
- CI/CD: `.github/workflows/`
- Version config: `version.properties`

## Pull requests

- Changes land through a PR to `main`; never push to `main` directly.
- GitHub's rebase-merge re-applies the PR onto the current `main`, and nothing re-validates that
  combination before it lands. Directly before `gh pr merge` (after any approval wait), `git fetch` and
  run `git merge-base --is-ancestor origin/main origin/<branch>` as its own command and read the result.
  Merge only if it succeeds and CI is green for that exact head; otherwise update the branch and wait for
  CI. A race remains between the check and the merge.
- To bring an open PR onto a moved `main`, prefer `gh pr update-branch <n> --rebase` over a local rebase
  plus force-push. Check `git merge-tree --write-tree origin/main origin/<branch>` for conflicts first
  (update-branch can't resolve them), then re-point the local branch to the remote one.
