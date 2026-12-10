#!/usr/bin/env python3
"""Resolve the current published NOUS main artifact; fail closed on any ambiguity."""
import argparse
import base64
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
LOCK = ROOT / "gradle/nous-design-system.lock.json"
REPO = "felipeolimadev/Design-System-NOUS"
API = "https://api.github.com/repos/" + REPO
MAVEN = "https://maven.pkg.github.com/" + REPO + "/com/felipeserver/nous/designsystem/"

def credentials():
    props = {}
    home = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
    path = home / "gradle.properties"
    if path.exists():
        for line in path.read_text(encoding="utf-8").splitlines():
            key, sep, value = line.partition("=")
            if sep and key.strip() in ("gpr.user", "gpr.key"):
                props[key.strip()] = value.strip()
    user = os.environ.get("NOUS_PACKAGES_USER") or props.get("gpr.user") or os.environ.get("GITHUB_ACTOR")
    token = os.environ.get("NOUS_PACKAGES_TOKEN") or props.get("gpr.key") or os.environ.get("GITHUB_TOKEN")
    if os.environ.get("GITHUB_ACTIONS") == "true":
        user = os.environ.get("NOUS_PACKAGES_USER")
        token = os.environ.get("NOUS_PACKAGES_TOKEN")
        if not user or not token:
            raise ValueError("Missing NOUS_PACKAGES_USER or NOUS_PACKAGES_TOKEN: configure an authorized classic PAT with private upstream repo access and read:packages")
        if token.startswith("ghs_"):
            raise ValueError("NOUS_PACKAGES_TOKEN is an installation token; use an authorized classic PAT for private upstream and Maven access")
    if not user or not token:
        raise ValueError("Missing authorized NOUS package credentials")
    return user, token

class PendingPublication(ValueError):
    pass

def resolve(pin=None):
    user, token = credentials()
    basic = base64.b64encode((user + ":" + token).encode()).decode()
    def request(url, stage, maven=False):
        headers = {"Authorization": ("Basic " + basic) if maven else ("Bearer " + token),
                   "User-Agent": "nous-build-sync", "Accept": "application/vnd.github+json" if not maven else "*/*"}
        for attempt in range(3):
            try:
                with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=25) as response:
                    return response.read()
            except urllib.error.HTTPError as error:
                code = error.code
                limited = code == 403 and (
                    error.headers.get("X-RateLimit-Remaining") == "0" or
                    bool(error.headers.get("Retry-After"))
                )
                transient = limited or code in (408, 429, 500, 502, 503, 504)
                error.close()
                if transient and attempt < 2:
                    time.sleep(2 ** (attempt + 1))
                    continue
                hint = ("check classic PAT, private upstream repo access and read:packages"
                        if code in (401, 403, 404) and not limited
                        else "check service availability or rate limits" if transient
                        else "check upstream endpoint")
                raise ValueError(f"{stage}: HTTP {code}; {hint}") from None
            except (urllib.error.URLError, TimeoutError):
                if attempt < 2:
                    time.sleep(2 ** (attempt + 1))
                    continue
                raise ValueError(f"{stage}: network request failed after 3 attempts") from None
    def api(path, stage):
        return json.loads(request(API + path, stage))
    if pin is not None:
        return verify_pin(pin, api, request)
    sha = api("/branches/main", "GitHub API: upstream main")["commit"]["sha"]
    runs = api("/actions/workflows/publish-dev.yml/runs?branch=main&head_sha=" + sha + "&per_page=100", "GitHub API: publication workflow")["workflow_runs"]
    matching = [r for r in runs if r["head_sha"] == sha and r["head_branch"] == "main"]
    if not matching:
        raise PendingPublication("No development publication for current upstream main")
    run = max(matching, key=lambda r: (r["run_number"], r["run_attempt"]))
    if run["status"] != "completed":
        raise PendingPublication("Upstream publication is pending: run " + str(run["id"]))
    if run["conclusion"] != "success":
        raise ValueError("Latest upstream publication failed: run " + str(run["id"]))
    properties = base64.b64decode(api("/contents/gradle.properties?ref=" + sha, "GitHub API: upstream version")["content"]).decode()
    base = re.search(r"^nousVersion=(\d+\.\d+\.\d+)\s*$", properties, re.M)
    if not base:
        raise ValueError("Invalid upstream base version")
    version = f"{base.group(1)}-dev.{run['run_number']}.{run['run_attempt']}"
    metadata = ET.fromstring(request(MAVEN + "maven-metadata.xml", "Maven: version metadata", True))
    if version not in [e.text for e in metadata.findall("./versioning/versions/version")]:
        raise ValueError("Exact development version absent from Maven metadata")
    pom = ET.fromstring(request(MAVEN + version + "/designsystem-" + version + ".pom", "Maven: artifact POM", True))
    source = pom.find("./{*}properties/{*}nous.source.sha")
    if source is None or source.text != sha:
        raise ValueError("Published POM source SHA does not match main")
    if api("/branches/main", "GitHub API: upstream main")["commit"]["sha"] != sha:
        raise PendingPublication("Upstream main moved during synchronization; retry")
    return {"version": version, "source_sha": sha, "publication_run_id": run["id"],
            "publication_run_attempt": run["run_attempt"]}

def verify_pin(pin, api, request):
    """Verify the committed immutable release without requiring upstream main."""
    if not isinstance(pin, dict) or set(pin) != {"version", "source_sha", "publication_run_id", "publication_run_attempt"}:
        raise ValueError("Invalid committed NOUS lock schema")
    version, sha = pin["version"], pin["source_sha"]
    run_id, attempt = pin["publication_run_id"], pin["publication_run_attempt"]
    if not isinstance(version, str) or not re.fullmatch(r"\d+\.\d+\.\d+-dev\.\d+\.\d+", version):
        raise ValueError("Invalid pinned version")
    if not isinstance(sha, str) or not re.fullmatch(r"[0-9a-f]{40}", sha):
        raise ValueError("Invalid pinned SHA")
    if type(run_id) is not int or run_id < 1 or type(attempt) is not int or attempt < 1:
        raise ValueError("Invalid publication run identity")
    run = api(f"/actions/runs/{run_id}/attempts/{attempt}", "GitHub API: pinned publication")
    if (run["id"] != run_id or run["run_attempt"] != attempt or
        run["head_sha"] != sha or run["head_branch"] != "main" or
        run["path"] != ".github/workflows/publish-dev.yml" or
        run["status"] != "completed" or run["conclusion"] != "success" or
        not version.endswith(f"-dev.{run['run_number']}.{attempt}")):
        raise ValueError("Pinned publication provenance mismatch")
    pom = ET.fromstring(request(MAVEN + version + "/designsystem-" + version + ".pom", "Maven: pinned POM", True))
    source = pom.find("./{*}properties/{*}nous.source.sha")
    published_version = pom.find("./{*}version")
    if source is None or source.text != sha or published_version is None or published_version.text != version:
        raise ValueError("Pinned POM provenance mismatch")
    return pin

def main():
    parser = argparse.ArgumentParser()
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--write", action="store_true")
    group.add_argument("--verify", action="store_true")
    group.add_argument("--verify-pinned", action="store_true")
    parser.add_argument("--wait-seconds", type=int, default=120)
    args = parser.parse_args()
    if args.verify_pinned:
        if not LOCK.is_file():
            raise ValueError("Missing committed NOUS lock; run manual synchronization")
        expected = resolve(json.loads(LOCK.read_text(encoding="utf-8")))
        print("Verified pinned NOUS " + expected["version"] + " @ " + expected["source_sha"])
        return
    deadline = time.monotonic() + max(0, args.wait_seconds)
    while True:
        try:
            expected = resolve()
            break
        except PendingPublication:
            if not args.write or time.monotonic() >= deadline:
                raise
            time.sleep(min(10, max(0, deadline - time.monotonic())))
    if args.write:
        LOCK.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=LOCK.parent, delete=False) as temporary:
            temporary.write(json.dumps(expected, indent=2) + "\n")
            name = temporary.name
        try:
            os.replace(name, LOCK)
        finally:
            Path(name).unlink(missing_ok=True)
        print("Updated exact pin. Commit gradle/nous-design-system.lock.json before build.")
    else:
        if not LOCK.exists() or json.loads(LOCK.read_text(encoding="utf-8")) != expected:
            raise ValueError("Missing or stale committed pin: run --write and commit the lock")
        print("Verified NOUS " + expected["version"] + " @ " + expected["source_sha"])

if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        # No URLs with credentials, request headers, or secret values are logged.
        if isinstance(error, ValueError):
            print("NOUS sync blocked: " + str(error), file=sys.stderr)
        else:
            print("NOUS sync blocked: " + type(error).__name__, file=sys.stderr)
        sys.exit(1)
