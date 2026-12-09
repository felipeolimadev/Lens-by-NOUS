#!/usr/bin/env python3
"""Resolve the current published NOUS main artifact; fail closed on any ambiguity."""
import argparse
import base64
import json
import os
from pathlib import Path
import re
import sys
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
    if not user or not token:
        raise ValueError("Missing authorized NOUS package credentials")
    return user, token

def resolve():
    user, token = credentials()
    basic = base64.b64encode((user + ":" + token).encode()).decode()
    def request(url, maven=False):
        headers = {"Authorization": ("Basic " + basic) if maven else ("Bearer " + token),
                   "User-Agent": "nous-build-sync", "Accept": "application/vnd.github+json" if not maven else "*/*"}
        with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=25) as response:
            return response.read()
    def api(path):
        return json.loads(request(API + path))
    sha = api("/branches/main")["commit"]["sha"]
    runs = api("/actions/workflows/publish-dev.yml/runs?branch=main&head_sha=" + sha + "&per_page=100")["workflow_runs"]
    matching = [r for r in runs if r["head_sha"] == sha and r["head_branch"] == "main"]
    if not matching:
        raise ValueError("No development publication for current upstream main")
    run = max(matching, key=lambda r: (r["run_number"], r["run_attempt"]))
    if run["status"] != "completed" or run["conclusion"] != "success":
        raise ValueError("Latest upstream publication is not successful: run " + str(run["id"]))
    properties = base64.b64decode(api("/contents/gradle.properties?ref=" + sha)["content"]).decode()
    base = re.search(r"^nousVersion=(\d+\.\d+\.\d+)\s*$", properties, re.M)
    if not base:
        raise ValueError("Invalid upstream base version")
    version = f"{base.group(1)}-dev.{run['run_number']}.{run['run_attempt']}"
    metadata = ET.fromstring(request(MAVEN + "maven-metadata.xml", True))
    if version not in [e.text for e in metadata.findall("./versioning/versions/version")]:
        raise ValueError("Exact development version absent from Maven metadata")
    pom = ET.fromstring(request(MAVEN + version + "/designsystem-" + version + ".pom", True))
    source = pom.find("./{*}properties/{*}nous.source.sha")
    if source is None or source.text != sha:
        raise ValueError("Published POM source SHA does not match main")
    if api("/branches/main")["commit"]["sha"] != sha:
        raise ValueError("Upstream main moved during synchronization; retry")
    return {"version": version, "source_sha": sha, "publication_run_id": run["id"],
            "publication_run_attempt": run["run_attempt"]}

def main():
    parser = argparse.ArgumentParser()
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--write", action="store_true")
    group.add_argument("--verify", action="store_true")
    args = parser.parse_args()
    expected = resolve()
    if args.write:
        LOCK.write_text(json.dumps(expected, indent=2) + "\n", encoding="utf-8")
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
