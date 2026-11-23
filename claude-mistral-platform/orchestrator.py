"""Kernlogik: Claude und Mistral erarbeiten eine Antwort gemeinsam und prüfen sich gegenseitig.

Ablauf:
  1. Runde 0: Beide Modelle schreiben unabhängig einen Entwurf.
  2. Pro Runde:
       - Claude prüft die Antwort von Mistral, Mistral prüft die Antwort von Claude.
       - Wenn beide Prüfungen "STATUS: OK" melden, endet die Schleife.
       - Sonst überarbeitet jedes Modell die eigene Antwort anhand der Kritik des anderen.
  3. Abschluss: Claude fasst die (überarbeiteten) Antworten zur Endantwort zusammen.

Die Modelle werden über Callables (system, user) -> str injiziert. Dadurch ist die
Logik ohne echte API-Aufrufe testbar.
"""

from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor
from dataclasses import asdict, dataclass, field
from typing import Callable

Provider = Callable[[str, str], str]

OK_MARKER = "STATUS: OK"
CLAUDE = "claude"
MISTRAL = "mistral"

SYSTEM_DRAFT = (
    "Beantworte die Aufgabe des Nutzers so gründlich und korrekt wie möglich. "
    "Wenn du dir bei einem Punkt unsicher bist, sag das ausdrücklich. "
    "Antworte in der Sprache der Aufgabe."
)
SYSTEM_REVIEW = (
    "Du bist ein strenger Fachprüfer. Du bekommst eine Aufgabe und eine Antwort, die NICHT von dir stammt. "
    "Prüfe auf sachliche Fehler, fehlende Punkte, Unklarheiten und Widersprüche. "
    f"Die erste Zeile ist exakt '{OK_MARKER}', wenn die Antwort korrekt und vollständig ist, "
    "sonst exakt 'STATUS: MÄNGEL'. Danach eine nummerierte Liste konkreter Mängel mit kurzer Begründung. "
    "Keine Einleitung, kein Lob."
)
SYSTEM_REVISE = (
    "Du überarbeitest deine eigene Antwort. Du bekommst die Aufgabe, deine bisherige Antwort "
    "und die Prüfung durch einen anderen KI-Assistenten. Übernimm berechtigte Kritik, weise "
    "unberechtigte Kritik kurz zurück. Gib NUR die vollständige überarbeitete Antwort aus, "
    "ohne Kommentar zur Überarbeitung."
)
SYSTEM_SYNTH = (
    "Du fasst zwei geprüfte Antworten zu einer einzigen, bestmöglichen Endantwort zusammen. "
    "Übernimm nur, was du für korrekt hältst. Wenn sich die Antworten widersprechen, benenne "
    "den Widerspruch kurz und entscheide begründet. Antworte in der Sprache der Aufgabe."
)


@dataclass
class Step:
    round: int
    author: str   # wer hat den Text erzeugt: "claude" | "mistral"
    kind: str     # "draft" | "review" | "revision" | "final"
    content: str
    target: str | None = None  # bei "review": wessen Antwort geprüft wird


@dataclass
class Result:
    task: str
    steps: list[Step] = field(default_factory=list)
    final: str = ""
    rounds_requested: int = 0
    rounds_run: int = 0
    converged: bool = False  # beide Prüfungen in einer Runde mit "STATUS: OK"


def _review_prompt(task: str, answer: str) -> str:
    return f"AUFGABE:\n{task}\n\nZU PRÜFENDE ANTWORT:\n{answer}"


def _revise_prompt(task: str, own: str, critique: str) -> str:
    return (
        f"AUFGABE:\n{task}\n\nDEINE BISHERIGE ANTWORT:\n{own}\n\n"
        f"PRÜFUNG DURCH EINEN ANDEREN ASSISTENTEN:\n{critique}"
    )


def _synth_prompt(task: str, answer_a: str, answer_b: str, open_critiques: str = "") -> str:
    text = (
        f"AUFGABE:\n{task}\n\nANTWORT A (Claude):\n{answer_a}\n\n"
        f"ANTWORT B (Mistral):\n{answer_b}"
    )
    if open_critiques:
        text += f"\n\nOFFENE KRITIK AUS DER LETZTEN PRÜFUNG (noch nicht eingearbeitet):\n{open_critiques}"
    return text


def is_ok(review: str) -> bool:
    """True, wenn die erste nicht-leere Zeile der Prüfung 'STATUS: OK' ist."""
    for line in review.splitlines():
        if line.strip():
            return line.strip().upper().startswith(OK_MARKER)
    return False


def run(
    task: str,
    claude: Provider,
    mistral: Provider,
    rounds: int = 2,
    on_step: Callable[[Step], None] | None = None,
) -> Result:
    """Führt die Zusammenarbeit aus und gibt das vollständige Protokoll zurück."""
    if not task.strip():
        raise ValueError("Leere Aufgabe")
    if rounds < 1:
        raise ValueError("rounds muss mindestens 1 sein")

    result = Result(task=task, rounds_requested=rounds)

    def emit(step: Step) -> None:
        result.steps.append(step)
        if on_step:
            on_step(step)

    open_critiques = ""
    with ThreadPoolExecutor(max_workers=2) as pool:
        # Runde 0: unabhängige Entwürfe
        fa = pool.submit(claude, SYSTEM_DRAFT, task)
        fb = pool.submit(mistral, SYSTEM_DRAFT, task)
        a, b = fa.result(), fb.result()
        emit(Step(0, CLAUDE, "draft", a))
        emit(Step(0, MISTRAL, "draft", b))

        for r in range(1, rounds + 1):
            result.rounds_run = r

            # Gegenseitige Prüfung
            rc = pool.submit(claude, SYSTEM_REVIEW, _review_prompt(task, b))
            rm = pool.submit(mistral, SYSTEM_REVIEW, _review_prompt(task, a))
            review_of_b = rc.result()   # Claude prüft Mistrals Antwort
            review_of_a = rm.result()   # Mistral prüft Claudes Antwort
            emit(Step(r, CLAUDE, "review", review_of_b, target=MISTRAL))
            emit(Step(r, MISTRAL, "review", review_of_a, target=CLAUDE))

            if is_ok(review_of_a) and is_ok(review_of_b):
                result.converged = True
                break

            if r == rounds:
                # Letzte Runde: keine weitere Überarbeitung. Die offene Kritik
                # geht direkt in die Zusammenfassung ein.
                open_critiques = (
                    f"Zu Antwort A (Claude), geprüft von Mistral:\n{review_of_a}\n\n"
                    f"Zu Antwort B (Mistral), geprüft von Claude:\n{review_of_b}"
                )
                break

            # Überarbeitung anhand der Kritik des jeweils anderen Modells
            ra = pool.submit(claude, SYSTEM_REVISE, _revise_prompt(task, a, review_of_a))
            rb = pool.submit(mistral, SYSTEM_REVISE, _revise_prompt(task, b, review_of_b))
            a, b = ra.result(), rb.result()
            emit(Step(r, CLAUDE, "revision", a))
            emit(Step(r, MISTRAL, "revision", b))

    final = claude(SYSTEM_SYNTH, _synth_prompt(task, a, b, open_critiques))
    result.final = final
    emit(Step(result.rounds_run, CLAUDE, "final", final))
    return result


def result_to_dict(result: Result) -> dict:
    return asdict(result)
