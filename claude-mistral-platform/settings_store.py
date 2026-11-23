"""Lokale Einstellungen für die Desktop-App.

Speicherort: ~/.claude_mistral/settings.json (Rechte 600, nur für deinen Benutzer lesbar).
Schlüssel werden nur gespeichert, wenn du das in der App ausdrücklich anhakst.
"""

from __future__ import annotations

import json
import os
from pathlib import Path

DEFAULT_DIR = Path.home() / ".claude_mistral"
FIELDS = ("anthropic_api_key", "mistral_api_key", "claude_model", "mistral_model")


def settings_path(directory: Path = DEFAULT_DIR) -> Path:
    return directory / "settings.json"


def load(directory: Path = DEFAULT_DIR) -> dict[str, str]:
    """Gibt gespeicherte Einstellungen zurück, sonst ein leeres Dict. Fehler werden nicht geworfen."""
    try:
        data = json.loads(settings_path(directory).read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return {}
    if not isinstance(data, dict):
        return {}
    return {k: str(v) for k, v in data.items() if k in FIELDS and v is not None}


def save(values: dict[str, str], directory: Path = DEFAULT_DIR) -> Path:
    """Speichert nur die bekannten Felder. Die Datei wird mit Modus 600 angelegt."""
    directory.mkdir(parents=True, exist_ok=True)
    try:
        os.chmod(directory, 0o700)
    except OSError:
        pass
    clean = {k: str(values.get(k, "")).strip() for k in FIELDS}
    path = settings_path(directory)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as fh:
        json.dump(clean, fh, ensure_ascii=False, indent=2)
    os.chmod(path, 0o600)  # falls die Datei schon mit anderen Rechten existierte
    return path


def delete(directory: Path = DEFAULT_DIR) -> None:
    try:
        settings_path(directory).unlink()
    except FileNotFoundError:
        pass


def resolve(stored: dict[str, str], env: dict[str, str]) -> dict[str, str]:
    """Startwerte für die Oberfläche: gespeicherte Werte vor Umgebungsvariablen.

    Modellnamen fallen auf die Standardwerte zurück, Schlüssel bleiben sonst leer.
    """
    def pick(field: str, env_name: str, default: str = "") -> str:
        return stored.get(field) or env.get(env_name, "") or default

    return {
        "anthropic_api_key": pick("anthropic_api_key", "ANTHROPIC_API_KEY"),
        "mistral_api_key": pick("mistral_api_key", "MISTRAL_API_KEY"),
        "claude_model": pick("claude_model", "CLAUDE_MODEL", "claude-sonnet-5-5"),
        "mistral_model": pick("mistral_model", "MISTRAL_MODEL", "mistral-large-latest"),
    }
