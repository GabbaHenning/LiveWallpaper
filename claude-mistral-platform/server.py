"""Web-App: HTTP-Server (Standardbibliothek) plus Oberfläche unter /."""

from __future__ import annotations

import hmac
import json
import os
from dataclasses import asdict
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import config
import orchestrator
import providers

STATIC_DIR = Path(__file__).resolve().parent / "static"
MAX_TASK_CHARS = 8000
MAX_BODY_BYTES = 64_000
MAX_ROUNDS = 3
LOOPBACK_HOSTS = {"127.0.0.1", "localhost", "::1"}


def check_bind(host: str, token: str) -> str | None:
    """Gibt eine Fehlermeldung zurück, wenn der Start unsicher wäre, sonst None."""
    if not token and host not in LOOPBACK_HOSTS:
        return ("Start abgebrochen: Ohne APP_TOKEN darf der Server nur auf 127.0.0.1 laufen. "
                "Setze APP_TOKEN in der .env, bevor du HOST änderst.")
    return None


def token_matches(provided: str, expected: str) -> bool:
    return bool(expected) and hmac.compare_digest(provided.encode("utf-8"), expected.encode("utf-8"))


class Handler(BaseHTTPRequestHandler):
    server_version = "ClaudeMistral/1.0"

    def _send(self, status: int, body: bytes, content_type: str) -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _authorized(self) -> bool:
        expected = os.environ.get("APP_TOKEN", "").strip()
        if not expected:
            # Ohne Token nur für Loopback-Bindung gedacht (siehe check_bind).
            return True
        auth = self.headers.get("Authorization", "")
        provided = auth[7:] if auth.startswith("Bearer ") else self.headers.get("X-App-Token", "")
        return token_matches(provided.strip(), expected)

    def _json(self, status: int, payload: dict) -> None:
        self._send(status, json.dumps(payload, ensure_ascii=False).encode("utf-8"),
                   "application/json; charset=utf-8")

    def do_GET(self) -> None:  # noqa: N802 (Name von BaseHTTPRequestHandler vorgegeben)
        if self.path in ("/", "/index.html"):
            body = (STATIC_DIR / "index.html").read_bytes()
            self._send(200, body, "text/html; charset=utf-8")
        elif self.path == "/api/health":
            if not self._authorized():
                self._json(401, {"error": "Zugriffstoken fehlt oder ist falsch."})
                return
            self._json(200, {
                "anthropic_key_set": bool(os.environ.get("ANTHROPIC_API_KEY", "").strip()),
                "mistral_key_set": bool(os.environ.get("MISTRAL_API_KEY", "").strip()),
                "claude_model": providers.claude_model(),
                "mistral_model": providers.mistral_model(),
            })
        else:
            self._json(404, {"error": "Nicht gefunden"})

    def do_POST(self) -> None:  # noqa: N802
        if self.path != "/api/run":
            self._json(404, {"error": "Nicht gefunden"})
            return
        if not self._authorized():
            self._json(401, {"error": "Zugriffstoken fehlt oder ist falsch."})
            return

        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            self._json(400, {"error": "Ungültige Content-Length"})
            return
        if length > MAX_BODY_BYTES:
            self._json(413, {"error": "Anfrage zu groß"})
            return

        try:
            data = json.loads(self.rfile.read(length) or b"{}")
        except json.JSONDecodeError:
            self._json(400, {"error": "Ungültiges JSON"})
            return

        task = str(data.get("task", "")).strip()
        if not task:
            self._json(400, {"error": "Bitte eine Aufgabe eingeben."})
            return
        if len(task) > MAX_TASK_CHARS:
            self._json(400, {"error": f"Aufgabe ist länger als {MAX_TASK_CHARS} Zeichen."})
            return

        try:
            rounds = max(1, min(MAX_ROUNDS, int(data.get("rounds", 2))))
        except (TypeError, ValueError):
            rounds = 2

        try:
            result = orchestrator.run(task, providers.claude, providers.mistral, rounds=rounds)
        except providers.ProviderError as exc:
            self._json(502, {"error": str(exc)})
            return
        except Exception as exc:  # letzte Sicherung, damit der Server nicht stillschweigend abbricht
            self._json(500, {"error": f"Unerwarteter Fehler: {exc}"})
            return

        self._json(200, asdict(result))

    def log_message(self, fmt: str, *args) -> None:  # kürzeres Log, keine Inhalte
        print(f"{self.address_string()} {fmt % args}")


def make_server(host: str = "127.0.0.1", port: int = 8000) -> ThreadingHTTPServer:
    return ThreadingHTTPServer((host, port), Handler)


def main() -> None:
    config.load_env()
    host = os.environ.get("HOST", "127.0.0.1")
    port = int(os.environ.get("PORT", "8000"))
    problem = check_bind(host, os.environ.get("APP_TOKEN", "").strip())
    if problem:
        raise SystemExit(problem)
    httpd = make_server(host, port)
    print(f"Claude + Mistral läuft auf http://{host}:{port}  (Strg+C zum Beenden)")
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        httpd.server_close()


if __name__ == "__main__":
    main()
