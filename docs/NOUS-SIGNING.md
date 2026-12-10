# NOUS unified development signing

Owner-approved certificate reset: December 10, 2026. Bitwarden NOUS Signing is the canonical key for distributed NOUS development APKs. Previous installations signed with another certificate need a one-time reinstall; back up data and retain old keys offline. Do not rotate automatically.

Each authorized GitHub repository requires a read-only machine-account token in `BWS_ACCESS_TOKEN`. The official Bitwarden action retrieves secrets by UUID and masks values. No legacy signing fallback is permitted for distributed builds. Validate both fingerprints and the private key before building and verify the final APK before uploading. Never log or commit secrets. Keep an encrypted independent backup.

On a trusted local build host, retrieve the six signing variables securely from Bitwarden (web vault or bws CLI), then:

```bash
umask 077
signing_dir="$(mktemp -d)"
trap 'rm -rf -- "$signing_dir"' EXIT
python3 tools/nous_signing.py prepare "$signing_dir/key"
export NOUS_SIGNING_KEYSTORE_PATH="$signing_dir/key/key.p12"
unset NOUS_SIGNING_KEYSTORE_BASE64
# Run the repository's normal verified build.
python3 tools/nous_signing.py verify PATH_TO_APK PATH_TO_APKSIGNER
```

Never use a default debug key for a distributable APK. Internal non-distributed Design System validation may use ephemeral keys. Folio OAuth requires the Android client matching the new SHA-1. Keep production keys separate if introduced. The shared Python helper is canonical here. Only UUIDs, never values, belong in workflows.
