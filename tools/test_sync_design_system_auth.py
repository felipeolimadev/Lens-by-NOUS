import io
import os
import unittest
from unittest.mock import patch
from urllib.error import HTTPError, URLError
import sync_design_system as sync

class SyncAuthTest(unittest.TestCase):
    env = {"GITHUB_ACTIONS": "true", "NOUS_PACKAGES_USER": "example", "NOUS_PACKAGES_TOKEN": "ghp_dummy_test_value"}

    def test_missing_explicit_token(self):
        with patch.dict(os.environ, {"GITHUB_ACTIONS": "true", "GITHUB_TOKEN": "ghs_job"}, clear=True):
            with self.assertRaisesRegex(ValueError, "Missing NOUS_PACKAGES_USER or NOUS_PACKAGES_TOKEN"):
                sync.credentials()

    def test_installation_token_rejected(self):
        with patch.dict(os.environ, dict(self.env, NOUS_PACKAGES_TOKEN="ghs_job"), clear=True):
            with self.assertRaisesRegex(ValueError, "installation token"):
                sync.credentials()

    def test_http_error_is_safe(self):
        error = HTTPError("https://example.invalid/secret", 404, "secret", {}, io.BytesIO(b"secret"))
        with patch.dict(os.environ, self.env, clear=True), patch.object(sync.urllib.request, "urlopen", side_effect=error) as request:
            with self.assertRaisesRegex(ValueError, "GitHub API: upstream main: HTTP 404") as caught:
                sync.resolve()
            self.assertNotIn("secret", str(caught.exception))
            self.assertEqual(request.call_count, 1)

    def test_transient_retries(self):
        errors = [HTTPError("https://example.invalid/", 503, "unavailable", {}, io.BytesIO()) for _ in range(3)]
        with patch.dict(os.environ, self.env, clear=True), patch.object(sync.urllib.request, "urlopen", side_effect=errors) as request, patch.object(sync.time, "sleep") as sleep:
            with self.assertRaisesRegex(ValueError, "HTTP 503"):
                sync.resolve()
            self.assertEqual(request.call_count, 3)
            self.assertEqual(sleep.call_count, 2)

    def test_network_retries(self):
        with patch.dict(os.environ, self.env, clear=True), patch.object(sync.urllib.request, "urlopen", side_effect=URLError("private detail")) as request, patch.object(sync.time, "sleep"):
            with self.assertRaisesRegex(ValueError, "network request failed after 3 attempts"):
                sync.resolve()
            self.assertEqual(request.call_count, 3)

if __name__ == "__main__":
    unittest.main()
