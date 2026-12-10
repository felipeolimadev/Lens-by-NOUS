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

class PinnedPublicationTest(unittest.TestCase):
    def setUp(self):
        self.pin = {"version": "0.1.0-dev.12.2", "source_sha": "a"*40, "publication_run_id": 123, "publication_run_attempt": 2}
        self.run = {"id": 123, "run_attempt": 2, "head_sha": "a"*40, "head_branch": "main",
                    "path": ".github/workflows/publish-dev.yml", "status": "completed",
                    "conclusion": "success", "run_number": 12}

    def test_verified_pin(self):
        from unittest.mock import Mock
        api = Mock(return_value=self.run)
        request = Mock(return_value=b"<project><version>0.1.0-dev.12.2</version><properties><nous.source.sha>" + b"a"*40 + b"</nous.source.sha></properties></project>")
        self.assertEqual(sync.verify_pin(self.pin, api, request), self.pin)
        api.assert_called_once_with("/actions/runs/123/attempts/2", "GitHub API: pinned publication")

    def test_reject_wrong_commit(self):
        from unittest.mock import Mock
        self.run["head_sha"] = "b"*40
        request = Mock()
        with self.assertRaisesRegex(ValueError, "provenance mismatch"):
            sync.verify_pin(self.pin, Mock(return_value=self.run), request)
        request.assert_not_called()

    def test_reject_bad_pom(self):
        from unittest.mock import Mock
        with self.assertRaisesRegex(ValueError, "POM provenance mismatch"):
            sync.verify_pin(self.pin, Mock(return_value=self.run), Mock(return_value=b"<project/>"))

if __name__ == "__main__":
    unittest.main()
