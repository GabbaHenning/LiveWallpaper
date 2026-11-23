"""Tests der Ablauflogik mit Fake-Modellen (kein Netzwerk, keine API-Keys nötig)."""

import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

import orchestrator as o  # noqa: E402


class Fake:
    """Zeichnet alle Aufrufe auf und liefert je nach System-Prompt eine Antwort."""

    def __init__(self, name, review_ok_rounds=(), review_text=None):
        self.name = name
        self.calls = []
        self.review_ok_rounds = set(review_ok_rounds)  # Runden, in denen die Prüfung OK meldet
        self.review_count = 0
        self.review_text = review_text

    def __call__(self, system, user):
        self.calls.append((system, user))
        if system == o.SYSTEM_REVIEW:
            self.review_count += 1
            if self.review_text is not None:
                return self.review_text
            ok = self.review_count in self.review_ok_rounds
            return ("STATUS: OK\nKeine Mängel." if ok
                    else "STATUS: MÄNGEL\n1. Ungenau formuliert.")
        if system == o.SYSTEM_DRAFT:
            return f"{self.name}-Entwurf"
        if system == o.SYSTEM_REVISE:
            return f"{self.name}-überarbeitet"
        if system == o.SYSTEM_SYNTH:
            return f"{self.name}-FINAL"
        raise AssertionError("unbekannter System-Prompt")


class OrchestratorTests(unittest.TestCase):
    def test_single_round_without_convergence_runs_full_protocol(self):
        claude, mistral = Fake("C"), Fake("M")
        res = o.run("Frage", claude, mistral, rounds=1)
        kinds = [(s.round, s.author, s.kind) for s in res.steps]
        self.assertEqual(kinds, [
            (0, "claude", "draft"), (0, "mistral", "draft"),
            (1, "claude", "review"), (1, "mistral", "review"),
            (1, "claude", "final"),
        ])
        self.assertFalse(res.converged)
        self.assertEqual(res.final, "C-FINAL")
        self.assertEqual(res.rounds_run, 1)

    def test_reviews_cross_check_the_other_model(self):
        claude, mistral = Fake("C"), Fake("M")
        res = o.run("Frage", claude, mistral, rounds=1)
        reviews = [s for s in res.steps if s.kind == "review"]
        self.assertEqual(reviews[0].author, "claude")
        self.assertEqual(reviews[0].target, "mistral")
        self.assertEqual(reviews[1].author, "mistral")
        self.assertEqual(reviews[1].target, "claude")
        # Claude muss den Entwurf von Mistral prüfen, nicht den eigenen
        claude_review_prompt = [u for s, u in claude.calls if s == o.SYSTEM_REVIEW][0]
        self.assertIn("M-Entwurf", claude_review_prompt)
        self.assertNotIn("C-Entwurf", claude_review_prompt)

    def test_revision_of_claude_is_fed_by_mistral_review(self):
        # Mistral prüft Claude; nur diese Kritik darf in Claudes Überarbeitung landen
        claude = Fake("C")
        mistral = Fake("M", review_text="STATUS: MÄNGEL\nMISTRAL-KRITIK-AN-CLAUDE")
        o.run("Frage", claude, mistral, rounds=2)
        claude_revise = [u for s, u in claude.calls if s == o.SYSTEM_REVISE][0]
        self.assertIn("MISTRAL-KRITIK-AN-CLAUDE", claude_revise)

    def test_stops_early_when_both_reviews_ok(self):
        claude, mistral = Fake("C", review_ok_rounds={1}), Fake("M", review_ok_rounds={1})
        res = o.run("Frage", claude, mistral, rounds=3)
        self.assertTrue(res.converged)
        self.assertEqual(res.rounds_run, 1)
        self.assertFalse([s for s in res.steps if s.kind == "revision"])

    def test_one_side_ok_is_not_enough(self):
        claude = Fake("C", review_ok_rounds={1})
        mistral = Fake("M", review_ok_rounds=set())
        res = o.run("Frage", claude, mistral, rounds=1)
        self.assertFalse(res.converged)

    def test_open_critique_reaches_synthesis_in_last_round(self):
        claude = Fake("C")
        mistral = Fake("M", review_text="STATUS: MÄNGEL\nLETZTE-KRITIK")
        o.run("Frage", claude, mistral, rounds=1)
        synth_prompt = [u for s, u in claude.calls if s == o.SYSTEM_SYNTH][0]
        self.assertIn("OFFENE KRITIK", synth_prompt)
        self.assertIn("LETZTE-KRITIK", synth_prompt)

    def test_is_ok_parsing(self):
        self.assertTrue(o.is_ok("STATUS: OK\nalles gut"))
        self.assertTrue(o.is_ok("\n\n  status: ok"))
        self.assertFalse(o.is_ok("STATUS: MÄNGEL\n1. Fehler"))
        self.assertFalse(o.is_ok("Ich finde nichts zu bemängeln, STATUS: OK"))
        self.assertFalse(o.is_ok(""))

    def test_on_step_is_called_for_each_step(self):
        seen = []
        res = o.run("Frage", Fake("C"), Fake("M"), rounds=1, on_step=seen.append)
        self.assertEqual(len(seen), len(res.steps))

    def test_rejects_empty_task_and_bad_rounds(self):
        with self.assertRaises(ValueError):
            o.run("   ", Fake("C"), Fake("M"))
        with self.assertRaises(ValueError):
            o.run("x", Fake("C"), Fake("M"), rounds=0)


if __name__ == "__main__":
    unittest.main()
