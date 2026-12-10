#!/usr/bin/env python3
"""Verify and materialize the NOUS signer without logging credentials."""
import base64
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile

def need(name):
    value = os.environ.get(name)
    if not value:
        raise SystemExit("Missing signing variable: " + name)
    return value

def fingerprint(name, length):
    value = re.sub(r"[:\s]", "", need(name)).lower()
    if not re.fullmatch("[0-9a-f]{" + str(length) + "}", value):
        raise SystemExit("Invalid fingerprint: " + name)
    return value

def run(args, stage):
    result = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if result.returncode:
        raise SystemExit(stage + " failed; check credentials and SDK tools")
    return result.stdout

def prepare(directory):
    expected = fingerprint("NOUS_SIGNING_SHA256", 64)
    expected_sha1 = fingerprint("NOUS_SIGNING_SHA1", 40)
    alias = need("NOUS_SIGNING_KEY_ALIAS")
    if not re.fullmatch(r"[A-Za-z0-9_.-]+", alias):
        raise SystemExit("Invalid signing alias")
    if need("NOUS_SIGNING_STORE_PASSWORD") != need("NOUS_SIGNING_KEY_PASSWORD"):
        raise SystemExit("PKCS12 requires matching store and key passwords")
    os.umask(0o077)
    directory.mkdir(mode=0o700, exist_ok=False)
    key = directory / "key.p12"
    try:
        key.write_bytes(base64.b64decode(need("NOUS_SIGNING_KEYSTORE_BASE64"), validate=True))
    except (ValueError, TypeError):
        raise SystemExit("Invalid keystore Base64") from None
    cert = run(["keytool", "-exportcert", "-storetype", "PKCS12", "-keystore", str(key),
                "-alias", alias, "-storepass:env", "NOUS_SIGNING_STORE_PASSWORD"], "Certificate export")
    if hashlib.sha256(cert).hexdigest() != expected or hashlib.sha1(cert).hexdigest() != expected_sha1:
        raise SystemExit("Keystore certificate does not match registered fingerprints")
    challenge = directory / "challenge.jar"
    with zipfile.ZipFile(challenge, "w") as archive:
        archive.writestr("challenge.txt", os.urandom(32))
    run(["jarsigner", "-storetype", "PKCS12", "-keystore", str(key),
         "-storepass:env", "NOUS_SIGNING_STORE_PASSWORD", "-keypass:env", "NOUS_SIGNING_KEY_PASSWORD",
         str(challenge), alias], "Private-key signing challenge")
    run(["jarsigner", "-verify", str(challenge)], "Signing challenge verification")
    challenge.unlink()
    (directory / "fingerprint").write_text(expected + "\n")
    print("NOUS keystore and private-key challenge verified")

def verify(apk, apksigner):
    expected = fingerprint("NOUS_SIGNING_SHA256", 64)
    report = run([apksigner, "verify", "--verbose", "--print-certs", str(apk)], "APK verification").decode(errors="replace")
    counts = re.findall(r"(?im)^\s*Number of signers:\s*(\d+)\s*$", report)
    digests = re.findall(r"(?im)^\s*(?:V[1234](?:\.\d+)?\s+)?Signer(?:\s+#\d+)?\s*:?\s*certificate SHA-?256 digest:\s*([0-9a-f: ]+)\s*$", report)
    if not counts or set(counts) != {"1"} or not digests or {re.sub(r"[: ]", "", d).lower() for d in digests} != {expected}:
        raise SystemExit("APK signer does not match registered universal certificate")
    print("APK signature and SHA-256 certificate verified")

if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "prepare":
        prepare(Path(sys.argv[2]))
    elif len(sys.argv) == 4 and sys.argv[1] == "verify":
        verify(Path(sys.argv[2]), sys.argv[3])
    else:
        raise SystemExit("Usage: nous_signing.py prepare DIR | verify APK APKSIGNER")
