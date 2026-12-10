#!/usr/bin/env bash
set -euo pipefail
app="${1:?app name required}"
apk="${2:?APK required}"
[[ "$GITHUB_REF" == refs/heads/main ]] || { echo "::error::CI releases require main"; exit 1; }
# Public CI prereleases are permitted only in this official repository.
[[ "${GITHUB_ACTIONS:-}" == true && "${GITHUB_SERVER_URL:-}" == https://github.com ]] || { echo "::error::CI releases require GitHub Actions on github.com"; exit 1; }
[[ "${GITHUB_REPOSITORY:-}" == felipeolimadev/Lens-by-NOUS ]] || { echo "::error::Refusing CI release outside the official NOUS repository"; exit 1; }
[[ "$app" == Lens ]] || { echo "::error::Unexpected application for this repository"; exit 1; }
case "${GITHUB_EVENT_NAME:-}" in
  push|workflow_dispatch|repository_dispatch) ;;
  *) echo "::error::Refusing CI release for untrusted event"; exit 1 ;;
esac
test -s "$apk" || { echo "::error::APK missing or empty"; exit 1; }
profile="${NOUS_VALIDATION_PROFILE:-validated}"
case "$profile" in
  fast) validation="APK built and signature verified; unit tests and lint pending or not run" ;;
  validated) validation="Unit tests and lint passed; device tests not run" ;;
  full) validation="Unit tests, lint and instrumentation APK compilation passed; device tests not run" ;;
  *) echo "::error::Unknown validation profile"; exit 1 ;;
esac
sha="$(git rev-parse HEAD)"
test "$(git ls-remote origin refs/heads/main | cut -f1)" = "$sha" || { echo "::error::main advanced; refusing stale publication"; exit 1; }
tag="main"
out="$(mktemp -d "$RUNNER_TEMP/nous-release.XXXXXX")"
trap 'rm -rf -- "$out"' EXIT
cp -- "$apk" "$out/$app.apk"
apksigner="$(find "$ANDROID_HOME/build-tools" -name apksigner -type f | sort -V | tail -1)"
test -n "$apksigner"
"$apksigner" verify --verbose --print-certs "$out/$app.apk" > "$out/signing.txt"
(cd "$out" && sha256sum "$app.apk" > SHA256SUMS.txt)
export RELEASE_SHA="$sha" RELEASE_APP="$app" RELEASE_OUT="$out" RELEASE_VALIDATION="$validation" RELEASE_PROFILE="$profile"
python3 - <<'PY'
import json, os, pathlib
out = pathlib.Path(os.environ["RELEASE_OUT"])
lock = pathlib.Path("gradle/nous-design-system.lock.json")
info = {"app": os.environ["RELEASE_APP"], "commit": os.environ["RELEASE_SHA"], "run_id": os.environ["GITHUB_RUN_ID"], "run_number": os.environ["GITHUB_RUN_NUMBER"], "run_attempt": os.environ["GITHUB_RUN_ATTEMPT"], "design_system": json.loads(lock.read_text()) if lock.is_file() else None, "variant": "debug", "validation": os.environ["RELEASE_VALIDATION"], "profile": os.environ["RELEASE_PROFILE"]}
(out / "build-info.json").write_text(json.dumps(info, indent=2) + "\n")
PY
aapt="$(dirname "$apksigner")/aapt"
"$aapt" dump badging "$out/$app.apk" > "$out/badging.txt"
python3 - "$out" "$app" <<'PY'
import hashlib, json, os, pathlib, re, sys
out, app = pathlib.Path(sys.argv[1]), sys.argv[2]
badging = (out / "badging.txt").read_text()
m = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.M)
sdk = re.search(r"^sdkVersion:'(\d+)'", badging, re.M)
assert m and sdk, "Missing APK manifest metadata"
pkg, code, name = m.groups()
assert pkg == "com.nous.camera"
assert int(code) == int(os.environ["GITHUB_RUN_NUMBER"])*1000 + int(os.environ["GITHUB_RUN_ATTEMPT"])
report = (out / "signing.txt").read_text()
counts = re.findall(r"(?im)^\s*Number of signers:\s*(\d+)\s*$", report)
digests = re.findall(r"(?im)^\s*(?:V[1234](?:\.\d+)?\s+)?Signer(?:\s+#\d+)?\s*:?\s*certificate SHA-?256 digest:\s*([0-9a-f: ]+)\s*$", report)
cert = sorted({re.sub(r"[: ]", "", d).lower() for d in digests})
assert counts and set(counts) == {"1"} and cert == ["ef38920d1edc0ac610bc25a12f5acda280dcf36fcc94f7255268f8ab1283f587"], "Unexpected unified signing certificate"
apk = out / (app+".apk")
with apk.open("rb") as f: digest = hashlib.file_digest(f, "sha256").hexdigest()
data = dict(schemaVersion=1, appName=app, packageName=pkg, versionCode=int(code), versionName=name, minSdk=int(sdk[1]), apkName=apk.name, sha256=digest, signingSha256=cert[0], channel="main")
(out / "update.json").write_text(json.dumps(data, indent=2)+"\n")
PY
printf "Automated debug prerelease; %s.\n\nSource: %s\n\nWorkflow: %s/%s/actions/runs/%s\n\nSee build-info.json, signing.txt and SHA256SUMS.txt. Not a stable or device-approved release.\n" "$validation" "$sha" "$GITHUB_SERVER_URL" "$GITHUB_REPOSITORY" "$GITHUB_RUN_ID" > "$out/notes.md"
# Rolling channel: only verified APKs with monotonic version codes may replace it.
title="$app — main · Build $GITHUB_RUN_NUMBER.$GITHUB_RUN_ATTEMPT"
if gh release view "$tag" --repo "$GITHUB_REPOSITORY" --json assets,isDraft > "$out/existing.json" 2>/dev/null; then
  mkdir -p "$out/previous"
  if jq -e '.assets | any(.name=="update.json")' "$out/existing.json" >/dev/null; then
    gh release download "$tag" --repo "$GITHUB_REPOSITORY" --pattern update.json --dir "$out/previous"
    decision="$(python3 - "$out/previous/update.json" "$out/update.json" <<'PY'
import json,sys
old,new = (json.load(open(p)) for p in sys.argv[1:])
assert old["packageName"] == new["packageName"] and old["signingSha256"] == new["signingSha256"]
if old["versionCode"] == new["versionCode"]:
    assert old["sha256"] == new["sha256"], "Same version, different APK"
print("stale" if old["versionCode"] > new["versionCode"] else "publish")
PY
)"
    if [[ "$decision" == stale ]]; then echo "Newer channel APK already published"; exit 0; fi
  else
    jq -e '.isDraft' "$out/existing.json" >/dev/null
  fi
  if jq -e '.assets | any(.name=="validation.json")' "$out/existing.json" >/dev/null; then
    gh release delete-asset "$tag" validation.json --repo "$GITHUB_REPOSITORY" --yes
  fi
else
  if gh api "repos/$GITHUB_REPOSITORY/git/ref/tags/$tag" > "$out/tag.json" 2>/dev/null; then
    [[ "$(jq -r .object.sha "$out/tag.json")" == "$sha" ]]
  else
    gh api --method POST "repos/$GITHUB_REPOSITORY/git/refs" -f ref="refs/tags/$tag" -f sha="$sha" >/dev/null
  fi
  gh release create "$tag" --repo "$GITHUB_REPOSITORY" --verify-tag --draft --prerelease --latest=false --title "$title" --notes-file "$out/notes.md"
fi
python3 tools/release_changelog.py "$out" "$tag" "$sha"
gh release upload "$tag" "$out/$app.apk" "$out/SHA256SUMS.txt" "$out/build-info.json" "$out/signing.txt" "$out/CHANGELOG.md" --repo "$GITHUB_REPOSITORY" --clobber
gh api --method PATCH "repos/$GITHUB_REPOSITORY/git/refs/tags/$tag" -f sha="$sha" -F force=true >/dev/null
# Metadata is the commit marker. Readers must check APK digest; concurrent reads fail closed.
gh release upload "$tag" "$out/update.json" --repo "$GITHUB_REPOSITORY" --clobber
gh release edit "$tag" --repo "$GITHUB_REPOSITORY" --title "$title" --notes-file "$out/notes.md" --draft=false --prerelease --latest=false
