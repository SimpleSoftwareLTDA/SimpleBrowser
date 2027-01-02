# Releasing Simple Browser

Releases are built, signed, and published through `.github/workflows/release.yml`, with `scripts/release.sh` wrapping the repeatable steps so `protect-master` and the protected `release` environment stay enforced.

## Standard release flow

1. **Prepare the version bump and release notes**

   ```bash
   ./scripts/release.sh prepare 1.2.8
   ```

   This creates `chore/prepare-release-v1.2.8` from an up-to-date `master`, increments `versionCode` in `app/build.gradle.kts`, sets `versionName`, and adds stub `## <version> (<date>)` sections to:
   - `CHANGELOG.md` (technical notes, English)
   - `app/src/main/assets/notices/WHATS_NEW.md` (short, user-facing, English)
   - `app/src/main/assets/notices/WHATS_NEW.<lang>.md` (`pt`, `es`, etc.)
   - `metadata/en-US/changelogs/<versionCode>.txt` (F-Droid style, max 500 characters)

2. **Fill in the notes, check, and merge via PR**

   ```bash
   ./scripts/release.sh check 1.2.8
   ```

   Open a PR from `chore/prepare-release-v1.2.8`, wait for `check` CI to pass, and merge into `master`.

3. **Build, sign, publish, and sync `latest_version.json`**

   ```bash
   git checkout master && git pull --ff-only origin master
   ./scripts/release.sh publish 1.2.8
   ```

   This runs the validation check, dispatches `.github/workflows/release.yml` on `master`, waits for completion (prompting with the run URL when the `release` environment awaits approval), and for stable releases automatically runs:

   ```bash
   ./scripts/release.sh sync-latest 1.2.8
   ```

   `sync-latest` downloads the `latest_version.json` asset generated from the signed APK checksum and attached to the GitHub Release, verifies its schema and SHA-256, opens a PR against `master`, waits for `check`, and merges it.

## Pre-releases and manual triggers

- For a pre-release (`1.2.9-rc1`), run `./scripts/release.sh prepare 1.2.9-rc1`, merge the PR, and run `./scripts/release.sh publish 1.2.9-rc1 --prerelease`. Pre-releases skip `WHATS_NEW*.md`, store changelogs, and `latest_version.json`.
- If you dispatched `Release` from the GitHub Actions UI instead of `scripts/release.sh publish`, run `./scripts/release.sh sync-latest <version>` once the workflow finishes.
- Check the current repo version, latest GitHub releases, and live `origin/master` update channel anytime with `./scripts/release.sh status`.

## Why `latest_version.json` goes through a PR

- `master` is protected by the `protect-master` ruleset, and GitHub Actions (`GITHUB_TOKEN`) intentionally has no bypass so write collaborators cannot bypass branch protection through a workflow.
- The signing keystore secrets live exclusively inside the `release` GitHub environment (`master` branch policy, required reviewer).
- The app reads `latest_version.json` directly from `master` on GitHub, so merging the sync PR publishes the update live to users (with mandatory `sha256` verification on 1.2.8+).
