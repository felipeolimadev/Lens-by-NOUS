# GitHub-hosted Android APK builds

The Android APK workflow uses GitHub-hosted Ubuntu runners for trusted main pushes and manual main dispatches. No self-hosted runner registration or private VM is required. Java, Android SDK, CMake and NDK are installed by the workflow.

## One-time setup

1. In https://github.com/felipeolimadev/Lens-by-NOUS/settings/secrets/actions
   create NOUS_PACKAGES_TOKEN with authorized access to the private Design-System-NOUS
   repository (including Actions read) and Maven Packages read. A classic PAT with
   repo and read:packages scopes can satisfy both; scope and expire it appropriately.
   Never paste the token into chat. The workflow uses the repository owner as username.
   Signing uses the persistent repository secret ANDROID_CI_SIGNING_BUNDLE (JSON fields
   password and keystore_base64, PKCS12 alias nous-ci-debug), or the legacy pair
   ANDROID_CI_KEYSTORE_BASE64 and ANDROID_CI_KEYSTORE_PASSWORD. The owner authorized
   one initial new key. A specifically named initialization push may create the bundle
   once using the existing authorized PAT if it has secret-management permission.
   Never overwrite an existing signing secret, commit key material, or automatically
   generate replacement keys on regular builds. Future APKs must reuse the stored key.
   If initialization lacks permission, create and store the bundle via authenticated gh CLI.
   Existing installs signed with a different key require migration; do not uninstall
   or clear data without the owner's separate authorization.
2. Allow the workflow's sync job to push a normal lockfile commit on main using
   GITHUB_TOKEN contents:write. Do not bypass branch protections; resolve policy conflicts
   with the repository owner. All other jobs use read-only permissions.
3. Once the Design System publication succeeds, use
   https://github.com/felipeolimadev/Lens-by-NOUS/actions/workflows/android-apk.yml
   and Run workflow on main. Subsequent main pushes run automatically; newer runs
   cancel older ones. The sync job checks the exact current upstream main, newest
   publication, Maven metadata and POM source SHA before committing a changed pin.
   GitHub-token lockfile commits do not recursively trigger another workflow.

## Artifact and verification

The GitHub-hosted runner checks out the sync job's exact committed SHA, runs unit tests and assembleDebug
with refresh-dependencies, verifies the APK signature and uploads a private artifact
named lens-debug-<build SHA>. The artifact includes Lens-debug.apk, SHA256SUMS.txt,
commit.txt, design-system.json and signing.txt. Artifacts are retained for up to 90 days
subject to repository policy. Use the latest successful run, compare commit.txt with
main, and state explicitly if a more recent run failed or is pending. Verify the APK
digest after download. Install only as an update with adb install -r; never clear data.

Manual builds: authenticate via global gpr.user/gpr.key or NOUS_PACKAGES_USER and
NOUS_PACKAGES_TOKEN. Run python3 tools/sync_design_system.py --write, commit the lock,
synchronize the exact commit to the chosen build host, and run
bash ./gradlew --no-daemon --refresh-dependencies :app:testDebugUnitTest :app:assembleDebug.
The settings guard checks upstream again. Missing credentials or publication blocks
the build; no offline or stale library fallback.

## Current constraints

The shared AAR requires minSdk 31; Lens previously declared 26. The dependency integration
raises the app minimum to Android 12. The Poco (API 37) is unaffected. Existing local
product-specific UI is not yet migrated to the central library APIs; that is a separate
visual migration task. No APK has been validated by this setup until an actual run succeeds.
