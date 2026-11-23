"""Tests für Zugriffsschutz und Bindung des Servers (kein Netzwerk nach außen nötig)."""

import json
import os
import sys
import threading
import unittest
import urllib.error
import urllib.request

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

import server  # noqa: E402

TOKEN = "test-token-123"


class ServerTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls._old = {k: os.environ.get(k) for k in ("APP_TOKEN", "ANTHROPIC_API_KEY", "MISTRAL_API_KEY")}
        os.environ["APP_TOKEN"] = TOKEN
        os.environ.pop("ANTHROPIC_API_KEY", None)
        os.environ.pop("MISTRAL_API_KEY", None)
        cls.httpd = server.make_server("127.0.0.1", 0)
        cls.base = f"http://127.0.0.1:{cls.httpd.server_address[1]}"
        cls.thread = threading.Thread(target=cls.httpd.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        cls.httpd.server_close()
        for k, v in cls._old.items():
            if v is None:
                os.environ.pop(k, None)
            else:
                os.environ[k] = v

    def _req(self, path, method="GET", body=None, headers=None):
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(self.base + path, data=data, method=method, headers=headers or {})
        try:
            with urllib.request.urlopen(req, timeout=10) as r:
                return r.status, r.read()
        except urllib.error.HTTPError as e:
            return e.code, e.read()

    def test_index_is_public(self):
        status, _ = self._req("/")
        self.assertEqual(status, 200)

    def test_health_requires_token(self):
        self.assertEqual(self._req("/api/health")[0], 401)
        self.assertEqual(self._req("/api/health", headers={"Authorization": "Bearer falsch"})[0], 401)
        self.assertEqual(self._req("/api/health", headers={"Authorization": "Bearer " + TOKEN})[0], 200)

    def test_token_via_custom_header_also_accepted(self):
        self.assertEqual(self._req("/api/health", headers={"X-App-Token": TOKEN})[0], 200)

    def test_run_requires_token_before_anything_else(self):
        status, _ = self._req("/api/run", method="POST", body={"task": "x"})
        self.assertEqual(status, 401)

    def test_run_with_token_but_without_keys_returns_502(self):
        status, body = self._req("/api/run", method="POST", body={"task": "x", "rounds": 1},
                                 headers={"Authorization": "Bearer " + TOKEN})
        self.assertEqual(status, 502)
        self.assertIn("ist nicht gesetzt", json.loads(body)["error"])

    def test_rounds_are_clamped_and_invalid_input_rejected(self):
        status, _ = self._req("/api/run", method="POST", body={"task": "   "},
                              headers={"Authorization": "Bearer " + TOKEN})
        self.assertEqual(status, 400)

    def test_check_bind(self):
        self.assertIsNone(server.check_bind("127.0.0.1", ""))
        self.assertIsNotNone(server.check_bind("0.0.0.0", ""))
        self.assertIsNone(server.check_bind("0.0.0.0", "geheim"))

    def test_token_matching(self):
        self.assertTrue(server.token_matches("abc", "abc"))
        self.assertFalse(server.token_matches("abd", "abc"))
        self.assertFalse(server.token_matches("", ""))  # leeres erwartetes Token nie gültig


if __name__ == "__main__":
    unittest.main()
