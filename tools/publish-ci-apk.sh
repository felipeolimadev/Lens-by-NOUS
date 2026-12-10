#!/usr/bin/env bash
set -euo pipefail
app="${1:?app name required}"
apk="${2:?APK required}"
[[ "$GITHUB_REF" == refs/heads/main ]] || { echo "::error::CI releases require main"; exit 1; }
[[ "$(gh repo view "$GITHUB_REPOSITORY" --json isPrivate --jq .isPrivate)" == true ]] || { echo "::error::Refusing CI release in a non-private repository"; exit 1; }
test -s "$apk"
sha="$(git rev-parse HEAD)"
tag="ci-$GITHUB_RUN_NUMBER-$GITHUB_RUN_ATTEMPT"
out="$(mktemp -d "$RUNNER_TEMP/nous-release.XXXXXX")"
trap 'rm -rf -- "$out"' EXIT
cp -- "$apk" "$out/$app.apk"
apksigner="$(find "$ANDROID_HOME/build-tools" -name apksigner -type f | sort -V | tail -1)"
test -n "$apksigner"
"$apksigner" verify --verbose --print-certs "$out/$app.apk" > "$out/signing.txt"
(cd "$out" && sha256sum "$app.apk" > SHA256SUMS.txt)
export RELEASE_SHA="$sha" RELEASE_APP="$app" RELEASE_OUT="$out"
python3 - <<'PY'
import json, os, pathlib
out = pathlib.Path(os.environ["RELEASE_OUT"])
lock = pathlib.Path("gradle/nous-design-system.lock.json")
info = {"app": os.environ["RELEASE_APP"], "commit": os.environ["RELEASE_SHA"], "run_id": os.environ["GITHUB_RUN_ID"], "run_number": os.environ["GITHUB_RUN_NUMBER"], "run_attempt": os.environ["GITHUB_RUN_ATTEMPT"], "design_system": json.loads(lock.read_text()) if lock.is_file() else None, "variant": "debug", "validation": "configured CI gates passed"}
(out / "build-info.json").write_text(json.dumps(info, indent=2) + "\n")
PY
printf "Automated debug prerelease; configured build, unit tests and lint passed.\n\nSource: %s\n\nWorkflow: %s/%s/actions/runs/%s\n\nSee build-info.json, signing.txt and SHA256SUMS.txt. Not a stable or device-approved release.\n" "$sha" "$GITHUB_SERVER_URL" "$GITHUB_REPOSITORY" "$GITHUB_RUN_ID" > "$out/notes.md"
gh release create "$tag" "$out/$app.apk" "$out/SHA256SUMS.txt" "$out/build-info.json" "$out/signing.txt" --repo "$GITHUB_REPOSITORY" --target "$sha" --prerelease --latest=false --title "$app — Build $GITHUB_RUN_NUMBER.$GITHUB_RUN_ATTEMPT" --notes-file "$out/notes.md"
