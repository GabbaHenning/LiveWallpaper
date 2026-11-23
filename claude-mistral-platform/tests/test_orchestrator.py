"""Tests der Ablauflogik mit Fake-Modellen (kein Netzwerk, keine API-Keys nötig)."""

import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

import orchestrator as o  # noqa: E402
from providers import ProviderError  # noqa: E402

REVIEWS = (o.SYSTEM_REVIEW, o.SYSTEM_SELF_REVIEW)


class Fake:
    """Zeichnet Aufrufe auf, liefert je nach System-Prompt eine Antwort.

    fail_on: Menge von System-Prompts, bei denen ein ProviderError ausgelöst wird.
    """

    def __init__(self, name, review_ok_rounds=(), review_text=None, fail_on=()):
        self.name = name
        self.calls = []
        self.review_ok_rounds = set(review_ok_rounds)
        self.review_count = 0
        self.review_text = review_text
        self.fail_on = set(fail_on)

    def __call__(self, system, user):
        self.calls.append((system, user))
        if system in self.fail_on:
            raise ProviderError(f"{self.name} kaputt")
        if system in REVIEWS:
            self.review_count += 1
            if self.review_text is not None:
                return self.review_text
            ok = self.review_count in self.review_ok_rounds
            return "STATUS: OK\nKeine Mängel." if ok else "STATUS: MÄNGEL\n1. Ungenau formuliert."
        if system == o.SYSTEM_DRAFT:
            return f"{self.name}-Entwurf"
        if system == o.SYSTEM_REVISE:
            return f"{self.name}-überarbeitet"
        if system in (o.SYSTEM_SYNTH, o.SYSTEM_SYNTH_SINGLE):
            return f"{self.name}-FINAL"
        raise AssertionError("unbekannter System-Prompt")

    def systems(self):
        return [s for s, _ in self.calls]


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
        self.assertEqual(res.mode, "dual")
        self.assertEqual(res.warnings, [])

    def test_reviews_cross_check_the_other_model(self):
        claude, mistral = Fake("C"), Fake("M")
        res = o.run("Frage", claude, mistral, rounds=1)
        reviews = [s for s in res.steps if s.kind == "review"]
        self.assertEqual((reviews[0].author, reviews[0].target), ("claude", "mistral"))
        self.assertEqual((reviews[1].author, reviews[1].target), ("mistral", "claude"))
        claude_review_prompt = [u for s, u in claude.calls if s == o.SYSTEM_REVIEW][0]
        self.assertIn("M-Entwurf", claude_review_prompt)
        self.assertNotIn("C-Entwurf", claude_review_prompt)

    def test_revision_of_claude_is_fed_by_mistral_review(self):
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

    # --- Ausfall-Fälle -------------------------------------------------------

    def test_mistral_down_at_start_continues_with_claude_only(self):
        claude = Fake("C", review_ok_rounds={1})
        mistral = Fake("M", fail_on={o.SYSTEM_DRAFT})
        res = o.run("Frage", claude, mistral, rounds=2)
        self.assertEqual(res.mode, "claude-only")
        self.assertTrue(res.warnings)
        self.assertIn("Mistral ist ausgefallen", res.warnings[0])
        # Claude prüft nur die eigene Antwort
        self_reviews = [s for s in res.steps if s.kind == "review"]
        self.assertEqual([(s.author, s.target) for s in self_reviews], [("claude", "claude")])
        self.assertIn(o.SYSTEM_SELF_REVIEW, claude.systems())
        self.assertTrue(res.converged)
        self.assertEqual(res.final, "C-Entwurf")  # ohne offene Kritik kein Synthese-Aufruf

    def test_claude_down_at_start_continues_with_mistral_only(self):
        claude = Fake("C", fail_on={o.SYSTEM_DRAFT})
        mistral = Fake("M", review_ok_rounds={1})
        res = o.run("Frage", claude, mistral, rounds=2)
        self.assertEqual(res.mode, "mistral-only")
        self.assertEqual(res.final, "M-Entwurf")  # kein Synthese-Aufruf ohne offene Kritik
        self.assertNotIn(o.SYSTEM_SYNTH, mistral.systems())
        # Claude war nur beim Entwurf aktiv (dort ausgefallen), danach nie wieder
        self.assertEqual(claude.systems(), [o.SYSTEM_DRAFT])
        self.assertFalse([s for s in res.steps if s.author == "claude" and s.kind != "draft"])

    def test_claude_down_with_open_critique_uses_single_synthesis_by_mistral(self):
        claude = Fake("C", fail_on={o.SYSTEM_DRAFT})
        mistral = Fake("M", review_text="STATUS: MÄNGEL\nNOCH-OFFEN")
        res = o.run("Frage", claude, mistral, rounds=1)
        self.assertEqual(res.final, "M-FINAL")
        single = [u for s, u in mistral.calls if s == o.SYSTEM_SYNTH_SINGLE]
        self.assertTrue(single and "NOCH-OFFEN" in single[0])

    def test_both_down_raises_provider_error(self):
        with self.assertRaises(ProviderError) as ctx:
            o.run("Frage", Fake("C", fail_on={o.SYSTEM_DRAFT}),
                  Fake("M", fail_on={o.SYSTEM_DRAFT}), rounds=1)
        msg = str(ctx.exception)
        self.assertIn("Claude ist ausgefallen", msg)
        self.assertIn("Mistral ist ausgefallen", msg)
        self.assertNotIn("läuft mit", msg)  # kein irreführender Hinweis auf ein Ersatzmodell

    def test_failure_during_revision_drops_model_but_run_completes(self):
        claude = Fake("C", fail_on={o.SYSTEM_REVISE})
        mistral = Fake("M", review_text="STATUS: MÄNGEL\nX")
        res = o.run("Frage", claude, mistral, rounds=2)
        self.assertEqual(res.mode, "mistral-only")
        self.assertTrue(any("Claude ist ausgefallen" in w for w in res.warnings))
        self.assertTrue(res.final)

    def test_failed_synthesis_falls_back_to_available_answer(self):
        claude = Fake("C", fail_on={o.SYSTEM_SYNTH})
        mistral = Fake("M")
        res = o.run("Frage", claude, mistral, rounds=1)
        self.assertTrue(any("Zusammenfassung fehlgeschlagen" in w for w in res.warnings))
        self.assertTrue(res.final)


if __name__ == "__main__":
    unittest.main()
