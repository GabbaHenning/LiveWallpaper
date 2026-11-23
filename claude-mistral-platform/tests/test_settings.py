"""Tests für lokale Einstellungen und die Schlüssel-Fabriken (keine Netzwerkaufrufe)."""

import os
import stat
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

import providers  # noqa: E402
import settings_store as ss  # noqa: E402


class SettingsStoreTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self._tmp.name) / "cm"

    def tearDown(self):
        self._tmp.cleanup()

    def test_roundtrip(self):
        ss.save({"anthropic_api_key": " A ", "mistral_api_key": "M", "claude_model": "c", "mistral_model": "m"}, self.dir)
        data = ss.load(self.dir)
        self.assertEqual(data["anthropic_api_key"], "A")  # Leerzeichen entfernt
        self.assertEqual(data["mistral_model"], "m")

    def test_file_permissions_are_owner_only(self):
        path = ss.save({"anthropic_api_key": "x"}, self.dir)
        mode = stat.S_IMODE(os.stat(path).st_mode)
        self.assertEqual(mode, 0o600)

    def test_existing_file_with_loose_permissions_is_tightened(self):
        path = ss.save({"anthropic_api_key": "x"}, self.dir)
        os.chmod(path, 0o644)
        ss.save({"anthropic_api_key": "y"}, self.dir)
        self.assertEqual(stat.S_IMODE(os.stat(path).st_mode), 0o600)

    def test_unknown_fields_are_not_written(self):
        path = ss.save({"anthropic_api_key": "x", "evil": "y"}, self.dir)
        self.assertNotIn("evil", path.read_text(encoding="utf-8"))

    def test_load_missing_or_corrupt_returns_empty(self):
        self.assertEqual(ss.load(self.dir), {})
        self.dir.mkdir(parents=True)
        ss.settings_path(self.dir).write_text("{kaputt", encoding="utf-8")
        self.assertEqual(ss.load(self.dir), {})

    def test_delete_is_idempotent(self):
        ss.save({"anthropic_api_key": "x"}, self.dir)
        ss.delete(self.dir)
        ss.delete(self.dir)
        self.assertEqual(ss.load(self.dir), {})


class ResolveTests(unittest.TestCase):
    def test_stored_beats_env_and_defaults_apply(self):
        out = ss.resolve({"anthropic_api_key": "stored"}, {"ANTHROPIC_API_KEY": "env", "MISTRAL_API_KEY": "envm"})
        self.assertEqual(out["anthropic_api_key"], "stored")
        self.assertEqual(out["mistral_api_key"], "envm")
        self.assertEqual(out["claude_model"], "claude-sonnet-5-5")
        self.assertEqual(out["mistral_model"], "mistral-large-latest")

    def test_empty_everything(self):
        out = ss.resolve({}, {})
        self.assertEqual(out["anthropic_api_key"], "")


class ProviderFactoryTests(unittest.TestCase):
    def test_missing_key_raises_without_network(self):
        with self.assertRaises(providers.ProviderError) as c:
            providers.make_claude("")("s", "u")
        self.assertIn("ANTHROPIC_API_KEY", str(c.exception))
        with self.assertRaises(providers.ProviderError) as c:
            providers.make_mistral("   ")("s", "u")
        self.assertIn("MISTRAL_API_KEY", str(c.exception))


if __name__ == "__main__":
    unittest.main()
