# Android VM build runner

The Android APK workflow builds only trusted main pushes and manual main dispatches.
It does not run pull requests on the persistent machine. Keep the repository private,
restrict write access and use an isolated non-root runner account.

## One-time setup

1. Open https://github.com/felipeolimadev/Lens-by-NOUS/settings/actions/runners/new
   and select Linux and the architecture of android-vm (run uname -m in the VM).
   Follow GitHub's current download and checksum instructions in a dedicated runner
   directory, outside the existing source clone. Append to the provided config command:
   --name lens-android-vm --labels android-vm --unattended
   Registration tokens expire; enter them on the VM, never in chat or repository files.
2. If the VM supports systemd, from the configured runner directory run
   sudo ./svc.sh install
   sudo ./svc.sh start
   sudo ./svc.sh status
   Otherwise use the platform's persistent supervisor to run ./run.sh as an unprivileged
   user. Keep the VM running. Confirm the runner is Idle on the repository settings page.
   Runner must see Java 17, /opt/android-sdk, the API 37 platform, CMake 3.22.1, NDK,
   git-lfs, python3 and sufficient disk space. Use the existing VM caches and signing
   identity; do not share unrelated secrets or other app workspaces with the runner.
3. In https://github.com/felipeolimadev/Lens-by-NOUS/settings/secrets/actions
   create NOUS_PACKAGES_TOKEN with authorized access to the private Design-System-NOUS
   repository (including Actions read) and Maven Packages read. A classic PAT with
   repo and read:packages scopes can satisfy both; scope and expire it appropriately.
   Never paste the token into chat. The workflow uses the repository owner as username.
   Keep ANDROID_CI_KEYSTORE_BASE64 and ANDROID_CI_KEYSTORE_PASSWORD as already configured.
   Use the original nous-ci-debug key; do not generate a new key for an installed app.
   If the app was signed with another key, verify compatibility first; do not uninstall.
4. Allow the workflow's sync job to push a normal lockfile commit on main using
   GITHUB_TOKEN contents:write. Do not bypass branch protections; resolve policy conflicts
   with the repository owner. All other jobs use read-only permissions.
5. Once the Design System publication succeeds, use
   https://github.com/felipeolimadev/Lens-by-NOUS/actions/workflows/android-apk.yml
   and Run workflow on main. Subsequent main pushes run automatically; newer runs
   cancel older ones. The sync job checks the exact current upstream main, newest
   publication, Maven metadata and POM source SHA before committing a changed pin.
   GitHub-token lockfile commits do not recursively trigger another workflow.

## Artifact and verification

The VM checks out the sync job's exact committed SHA, runs unit tests and assembleDebug
with refresh-dependencies, verifies the APK signature and uploads a private artifact
named lens-debug-<build SHA>. The artifact includes Lens-debug.apk, SHA256SUMS.txt,
commit.txt, design-system.json and signing.txt. Artifacts are retained for up to 90 days
subject to repository policy. Use the latest successful run, compare commit.txt with
main, and state explicitly if a more recent run failed or is pending. Verify the APK
digest after download. Install only as an update with adb install -r; never clear data.

Manual builds: authenticate via global gpr.user/gpr.key or NOUS_PACKAGES_USER and
NOUS_PACKAGES_TOKEN. Run python3 tools/sync_design_system.py --write, commit the lock,
synchronize the exact commit to android-vm, and run
bash ./gradlew --no-daemon --refresh-dependencies :app:testDebugUnitTest :app:assembleDebug.
The settings guard checks upstream again. Missing credentials or publication blocks
the build; no offline or stale library fallback.

## Current constraints

The shared AAR requires minSdk 31; Lens previously declared 26. The dependency integration
raises the app minimum to Android 12. The Poco (API 37) is unaffected. Existing local
product-specific UI is not yet migrated to the central library APIs; that is a separate
visual migration task. No APK has been validated by this setup until an actual run succeeds.
