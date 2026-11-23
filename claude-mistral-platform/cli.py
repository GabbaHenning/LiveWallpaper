"""Kommandozeilen-Programm: Aufgabe eingeben, Claude und Mistral erarbeiten die Antwort.

Beispiele:
  python3 cli.py "Erkläre die Unterschiede zwischen TCP und UDP"
  python3 cli.py --rounds 3 --verbose "Frage ..."
  echo "Frage" | python3 cli.py
"""

from __future__ import annotations

import argparse
import sys

import config
import orchestrator
import providers

LABELS = {"draft": "Entwurf", "review": "Prüfung", "revision": "Überarbeitung", "final": "Endantwort"}


def _print_step(step: orchestrator.Step) -> None:
    who = "Claude" if step.author == orchestrator.CLAUDE else "Mistral"
    extra = ""
    if step.kind == "review" and step.target:
        extra = f" → Antwort von {'Claude' if step.target == orchestrator.CLAUDE else 'Mistral'}"
    print(f"\n--- Runde {step.round} · {who} · {LABELS.get(step.kind, step.kind)}{extra} ---")
    print(step.content)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Claude und Mistral erarbeiten gemeinsam eine Antwort.")
    parser.add_argument("task", nargs="?", help="Aufgabe. Ohne Angabe wird stdin gelesen.")
    parser.add_argument("--rounds", type=int, default=2, help="Anzahl Prüfrunden (1-3, Standard 2)")
    parser.add_argument("--verbose", action="store_true", help="Alle Zwischenschritte anzeigen")
    args = parser.parse_args(argv)

    config.load_env()
    task = args.task if args.task is not None else sys.stdin.read()
    if not task.strip():
        parser.error("Keine Aufgabe angegeben.")
    rounds = max(1, min(3, args.rounds))

    try:
        result = orchestrator.run(
            task,
            providers.claude,
            providers.mistral,
            rounds=rounds,
            on_step=_print_step if args.verbose else None,
        )
    except providers.ProviderError as exc:
        print(f"Fehler: {exc}", file=sys.stderr)
        return 1

    for warning in result.warnings:
        print(f"Warnung: {warning}", file=sys.stderr)
    if not args.verbose:
        print(result.final)
    status = "Einigung nach Prüfung" if result.converged else "keine vollständige Einigung, offene Punkte eingearbeitet"
    mode = "" if result.mode == "dual" else f", Modus: {result.mode}"
    print(f"\n[{result.rounds_run} Prüfrunde(n), {status}{mode}]", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
