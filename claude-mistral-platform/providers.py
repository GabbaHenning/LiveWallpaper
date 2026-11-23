"""Anbindung an die Anthropic- und Mistral-API (nur Standardbibliothek).

Jeder Anbieter wird über eine Fabrik mit explizitem Schlüssel erzeugt (make_claude,
make_mistral). Die Funktionen claude() und mistral() lesen zusätzlich die Umgebung,
das brauchen Server und CLI.
"""

from __future__ import annotations

import json
import os
import urllib.error
import urllib.request
from typing import Callable

ANTHROPIC_URL = "https://api.anthropic.com/v1/messages"
MISTRAL_URL = "https://api.mistral.ai/v1/chat/completions"
ANTHROPIC_VERSION = "2023-06-01"

DEFAULT_CLAUDE_MODEL = "claude-sonnet-5-5"
DEFAULT_MISTRAL_MODEL = "mistral-large-latest"

Provider = Callable[..., str]


class ProviderError(RuntimeError):
    """Fehler bei einem Modellaufruf, mit für den Nutzer lesbarer Meldung."""


def claude_model() -> str:
    return os.environ.get("CLAUDE_MODEL", DEFAULT_CLAUDE_MODEL)


def mistral_model() -> str:
    return os.environ.get("MISTRAL_MODEL", DEFAULT_MISTRAL_MODEL)


def _post_json(url: str, headers: dict[str, str], body: dict, timeout: float = 180) -> dict:
    data = json.dumps(body).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=data,
        headers={"Content-Type": "application/json", **headers},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        detail = exc.read().decode("utf-8", errors="replace")[:500]
        raise ProviderError(f"HTTP {exc.code} von {url}: {detail}") from exc
    except urllib.error.URLError as exc:
        raise ProviderError(f"Verbindung zu {url} fehlgeschlagen: {exc.reason}") from exc


def make_claude(key: str, model: str | None = None) -> Provider:
    def call(system: str, user: str, max_tokens: int = 4096) -> str:
        if not key.strip():
            raise ProviderError("ANTHROPIC_API_KEY ist nicht gesetzt.")
        data = _post_json(
            ANTHROPIC_URL,
            {"x-api-key": key.strip(), "anthropic-version": ANTHROPIC_VERSION},
            {
                "model": model or claude_model(),
                "max_tokens": max_tokens,
                "system": system,
                "messages": [{"role": "user", "content": user}],
            },
        )
        text = "".join(
            block.get("text", "") for block in data.get("content", []) if block.get("type") == "text"
        )
        if not text:
            raise ProviderError(f"Leere Antwort von Claude: {str(data)[:300]}")
        return text

    return call


def make_mistral(key: str, model: str | None = None) -> Provider:
    def call(system: str, user: str, max_tokens: int = 4096) -> str:
        if not key.strip():
            raise ProviderError("MISTRAL_API_KEY ist nicht gesetzt.")
        data = _post_json(
            MISTRAL_URL,
            {"Authorization": f"Bearer {key.strip()}"},
            {
                "model": model or mistral_model(),
                "max_tokens": max_tokens,
                "messages": [
                    {"role": "system", "content": system},
                    {"role": "user", "content": user},
                ],
            },
        )
        try:
            text = data["choices"][0]["message"]["content"]
        except (KeyError, IndexError, TypeError) as exc:
            raise ProviderError(f"Unerwartetes Antwortformat von Mistral: {str(data)[:300]}") from exc
        if not text:
            raise ProviderError("Leere Antwort von Mistral.")
        return text

    return call


def claude(system: str, user: str, max_tokens: int = 4096) -> str:
    """Variante für Server und CLI: Schlüssel aus der Umgebung."""
    return make_claude(os.environ.get("ANTHROPIC_API_KEY", ""))(system, user, max_tokens)


def mistral(system: str, user: str, max_tokens: int = 4096) -> str:
    """Variante für Server und CLI: Schlüssel aus der Umgebung."""
    return make_mistral(os.environ.get("MISTRAL_API_KEY", ""))(system, user, max_tokens)
