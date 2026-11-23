"""Kernlogik: Claude und Mistral erarbeiten eine Antwort gemeinsam und prüfen sich gegenseitig.

Ablauf:
  1. Runde 0: Beide Modelle schreiben unabhängig einen Entwurf.
  2. Pro Runde:
       - Claude prüft die Antwort von Mistral, Mistral prüft die Antwort von Claude.
       - Wenn alle Prüfungen "STATUS: OK" melden, endet die Schleife.
       - Sonst überarbeitet jedes Modell die eigene Antwort anhand der Kritik des anderen.
  3. Abschluss: Claude fasst die Antworten zur Endantwort zusammen.

Fällt ein Modell aus (ProviderError), läuft der Ablauf mit dem anderen weiter:
  - Das verbleibende Modell prüft die eigene Antwort selbst (Selbstprüfung).
  - Die Endantwort entsteht dann ohne Zusammenführung, bzw. vom verbleibenden Modell.
  - Alle Ausfälle stehen in Result.warnings, der Betriebsmodus in Result.mode.

Die Modelle werden über Callables (system, user) -> str injiziert. Dadurch ist die
Logik ohne echte API-Aufrufe testbar.
"""

from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor
from dataclasses import asdict, dataclass, field
from typing import Callable

from providers import ProviderError

Provider = Callable[[str, str], str]

OK_MARKER = "STATUS: OK"
CLAUDE = "claude"
MISTRAL = "mistral"
NAMES = {CLAUDE: "Claude", MISTRAL: "Mistral"}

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
SYSTEM_SELF_REVIEW = (
    "Du bist ein strenger Fachprüfer. Du bekommst eine Aufgabe und eine Antwort. Prüfe die Antwort "
    "kritisch wie ein Zweitgutachter auf sachliche Fehler, fehlende Punkte, Unklarheiten und "
    "Widersprüche. Die erste Zeile ist exakt '"
    f"{OK_MARKER}' wenn die Antwort korrekt und vollständig ist, sonst exakt 'STATUS: MÄNGEL'. "
    "Danach eine nummerierte Liste konkreter Mängel mit kurzer Begründung. Keine Einleitung, kein Lob."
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
SYSTEM_SYNTH_SINGLE = (
    "Du bekommst eine Aufgabe, eine Antwort und offene Kritik aus einer Prüfung. Überarbeite die "
    "Antwort so, dass berechtigte Kritik eingearbeitet ist. Gib NUR die vollständige Endantwort aus. "
    "Antworte in der Sprache der Aufgabe."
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
    converged: bool = False  # alle Prüfungen in einer Runde mit "STATUS: OK"
    mode: str = "dual"       # "dual" | "claude-only" | "mistral-only"
    warnings: list[str] = field(default_factory=list)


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


def _single_prompt(task: str, answer: str, open_critiques: str) -> str:
    return (
        f"AUFGABE:\n{task}\n\nANTWORT:\n{answer}\n\n"
        f"OFFENE KRITIK:\n{open_critiques}"
    )


def _ordered(texts: dict[str, str]) -> list[str]:
    """Feste Reihenfolge (Claude, dann Mistral), damit das Protokoll deterministisch ist."""
    return [n for n in (CLAUDE, MISTRAL) if n in texts]


def is_ok(review: str) -> bool:
    """True, wenn die erste nicht-leere Zeile der Prüfung 'STATUS: OK' ist."""
    for line in review.splitlines():
        if line.strip():
            return line.strip().upper().startswith(OK_MARKER)
    return False


def _attempt(fn: Provider, system: str, user: str) -> tuple[str | None, str | None]:
    try:
        return fn(system, user), None
    except ProviderError as exc:
        return None, str(exc)


def _batch(
    pool: ThreadPoolExecutor,
    fns: dict[str, Provider],
    texts: dict[str, str],
    result: Result,
    jobs: list[tuple[str, str, str]],
) -> dict[str, str]:
    """Führt Aufrufe parallel aus. Ein Modell, das fehlschlägt, scheidet für den Rest des Laufs aus."""
    futures = {name: pool.submit(_attempt, fns[name], system, user) for name, system, user in jobs}
    out: dict[str, str] = {}
    failed: list[tuple[str, str]] = []
    for name, fut in futures.items():
        text, err = fut.result()
        if err is None and text is not None:
            out[name] = text
        else:
            failed.append((name, err or "unbekannter Fehler"))
    # Erst alle Ausfälle dieses Schritts verbuchen, dann die Hinweise schreiben.
    for name, _ in failed:
        fns.pop(name, None)
        texts.pop(name, None)
    for name, err in failed:
        note = f"{NAMES[name]} ist ausgefallen ({err})."
        if fns:
            note += f" Der Ablauf läuft mit {NAMES[next(iter(fns))]} weiter."
        result.warnings.append(note)
    return out


def run(
    task: str,
    claude: Provider,
    mistral: Provider,
    rounds: int = 2,
    on_step: Callable[[Step], None] | None = None,
) -> Result:
    """Führt die Zusammenarbeit aus und gibt das vollständige Protokoll zurück.

    Raises:
        ValueError: leere Aufgabe oder rounds < 1.
        ProviderError: wenn beide Modelle ausfallen.
    """
    if not task.strip():
        raise ValueError("Leere Aufgabe")
    if rounds < 1:
        raise ValueError("rounds muss mindestens 1 sein")

    result = Result(task=task, rounds_requested=rounds)
    fns: dict[str, Provider] = {CLAUDE: claude, MISTRAL: mistral}
    texts: dict[str, str] = {}

    def emit(step: Step) -> None:
        result.steps.append(step)
        if on_step:
            on_step(step)

    def other(name: str) -> str:
        return MISTRAL if name == CLAUDE else CLAUDE

    with ThreadPoolExecutor(max_workers=2) as pool:
        # Runde 0: unabhängige Entwürfe
        drafts = _batch(pool, fns, texts, result, [
            (CLAUDE, SYSTEM_DRAFT, task),
            (MISTRAL, SYSTEM_DRAFT, task),
        ])
        texts.update(drafts)
        if not texts:
            raise ProviderError("Beide Modelle sind ausgefallen: " + "; ".join(result.warnings))
        for name in (CLAUDE, MISTRAL):
            if name in texts:
                emit(Step(0, name, "draft", texts[name]))

        open_critiques = ""
        for r in range(1, rounds + 1):
            result.rounds_run = r

            # Prüfung: jedes verbleibende Modell prüft die Antwort des anderen,
            # bzw. die eigene, wenn das andere ausgefallen ist.
            review_jobs: list[tuple[str, str, str]] = []
            review_target: dict[str, str] = {}
            for target in _ordered(texts):
                reviewer = other(target) if other(target) in texts else target
                system = SYSTEM_REVIEW if reviewer != target else SYSTEM_SELF_REVIEW
                review_jobs.append((reviewer, system, _review_prompt(task, texts[target])))
                review_target[reviewer] = target
            reviewed = _batch(pool, fns, texts, result, review_jobs)

            reviews: dict[str, str] = {}      # target -> Prüfung
            reviewer_of: dict[str, str] = {}  # target -> prüfendes Modell
            for reviewer, review_text in reviewed.items():
                target = review_target[reviewer]
                reviews[target] = review_text
                reviewer_of[target] = reviewer
            for reviewer in _ordered(reviewed):  # Reihenfolge nach prüfendem Modell: Claude zuerst
                emit(Step(r, reviewer, "review", reviewed[reviewer], target=review_target[reviewer]))

            if texts and all(t in reviews and is_ok(reviews[t]) for t in texts):
                result.converged = True
                break

            if r == rounds:
                open_critiques = "\n\n".join(
                    f"Zu Antwort von {NAMES[t]}, geprüft von {NAMES[reviewer_of[t]]}:\n{reviews[t]}"
                    for t in reviews
                )
                break

            # Überarbeitung anhand der Kritik
            revise_jobs = [
                (t, SYSTEM_REVISE, _revise_prompt(task, texts[t], reviews[t]))
                for t in _ordered(texts) if t in reviews
            ]
            if revise_jobs:
                revised = _batch(pool, fns, texts, result, revise_jobs)
                texts.update(revised)
                for name, text in revised.items():
                    emit(Step(r, name, "revision", text))

            if not texts:
                raise ProviderError("Beide Modelle sind ausgefallen: " + "; ".join(result.warnings))

        # Zusammenfassung
        if len(texts) == 2:
            final_model = CLAUDE if CLAUDE in fns else MISTRAL
            final_fn = fns[final_model]
            prompt, system = _synth_prompt(task, texts[CLAUDE], texts[MISTRAL], open_critiques), SYSTEM_SYNTH
        else:
            (survivor,) = texts.keys()
            final_model = survivor
            final_fn = fns[survivor]
            if open_critiques:
                prompt, system = _single_prompt(task, texts[survivor], open_critiques), SYSTEM_SYNTH_SINGLE
            else:
                prompt, system = None, None

        if prompt is None:
            final = texts[final_model]
        else:
            final, err = _attempt(final_fn, system, prompt)
            if err is not None:
                result.warnings.append(f"Zusammenfassung fehlgeschlagen ({err}). Es wird die letzte Antwort verwendet.")
                final = texts.get(CLAUDE) or texts.get(MISTRAL) or ""

    result.final = final
    if CLAUDE in fns and MISTRAL in fns:
        result.mode = "dual"
    else:
        result.mode = "claude-only" if CLAUDE in fns else "mistral-only"
    emit(Step(result.rounds_run, final_model, "final", final))
    return result


def result_to_dict(result: Result) -> dict:
    return asdict(result)
