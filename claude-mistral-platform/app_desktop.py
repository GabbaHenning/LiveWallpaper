"""Desktop-App (Tkinter): Schlüssel eintragen, Aufgabe stellen, Verlauf lesen. Kein Browser, kein Server.

Start:  python3 app_desktop.py
Tkinter ist in Python-Installationen meist schon enthalten. Unter Linux ggf. `python3-tk` nachinstallieren.
"""

from __future__ import annotations

import os
import queue
import threading
import tkinter as tk
from tkinter import messagebox, ttk

import config
import orchestrator
import providers
import settings_store

LABEL = {"draft": "Entwurf", "review": "Prüfung", "revision": "Überarbeitung", "final": "Endantwort"}


def _step_title(step: orchestrator.Step) -> str:
    who = orchestrator.NAMES.get(step.author, step.author)
    text = f"Runde {step.round} · {who} · {LABEL.get(step.kind, step.kind)}"
    if step.kind == "review" and step.target:
        text += f" → Antwort von {orchestrator.NAMES.get(step.target, step.target)}"
    return text


class App(tk.Tk):
    def __init__(self) -> None:
        super().__init__()
        self.title("Claude + Mistral")
        self.geometry("900x720")
        self.minsize(640, 520)
        self.events: queue.Queue = queue.Queue()
        self.busy = False

        start = settings_store.resolve(settings_store.load(), dict(os.environ))
        self._build(start)
        self.after(100, self._poll)

    # --- Aufbau -----------------------------------------------------------

    def _build(self, start: dict[str, str]) -> None:
        pad = {"padx": 8, "pady": 4}

        keys = ttk.LabelFrame(self, text="Zugangsdaten und Modelle")
        keys.pack(fill="x", padx=12, pady=(12, 6))
        keys.columnconfigure(1, weight=1)

        self.anthropic_var = tk.StringVar(value=start["anthropic_api_key"])
        self.mistral_var = tk.StringVar(value=start["mistral_api_key"])
        self.claude_model_var = tk.StringVar(value=start["claude_model"])
        self.mistral_model_var = tk.StringVar(value=start["mistral_model"])
        self.save_var = tk.BooleanVar(value=False)

        rows = [
            ("Anthropic-API-Key", self.anthropic_var, True),
            ("Mistral-API-Key", self.mistral_var, True),
            ("Claude-Modell", self.claude_model_var, False),
            ("Mistral-Modell", self.mistral_model_var, False),
        ]
        for i, (label, var, secret) in enumerate(rows):
            ttk.Label(keys, text=label).grid(row=i, column=0, sticky="w", **pad)
            ttk.Entry(keys, textvariable=var, show="•" if secret else "").grid(
                row=i, column=1, sticky="ew", **pad)

        bar = ttk.Frame(keys)
        bar.grid(row=len(rows), column=0, columnspan=2, sticky="ew", **pad)
        ttk.Checkbutton(bar, text="Schlüssel auf diesem Computer speichern (Datei nur für mich lesbar)",
                        variable=self.save_var).pack(side="left")
        ttk.Button(bar, text="Gespeicherte löschen", command=self._forget).pack(side="right")

        task_frame = ttk.LabelFrame(self, text="Aufgabe")
        task_frame.pack(fill="both", padx=12, pady=6)
        self.task_text = tk.Text(task_frame, height=6, wrap="word")
        self.task_text.pack(fill="both", expand=True, padx=8, pady=8)

        run_bar = ttk.Frame(self)
        run_bar.pack(fill="x", padx=12, pady=4)
        ttk.Label(run_bar, text="Prüfrunden").pack(side="left")
        self.rounds_var = tk.StringVar(value="2")
        ttk.Spinbox(run_bar, from_=1, to=3, width=4, textvariable=self.rounds_var,
                    state="readonly").pack(side="left", padx=6)
        self.run_button = ttk.Button(run_bar, text="Gemeinsam bearbeiten", command=self._start)
        self.run_button.pack(side="right")
        self.status = ttk.Label(run_bar, text="")
        self.status.pack(side="left", padx=12)

        self.warn_label = tk.Label(self, text="", fg="#b35c00", justify="left", wraplength=860)
        self.warn_label.pack(fill="x", padx=12)

        notebook = ttk.Notebook(self)
        notebook.pack(fill="both", expand=True, padx=12, pady=(6, 12))

        final_tab = ttk.Frame(notebook)
        self.final_text = tk.Text(final_tab, wrap="word")
        self.final_text.pack(fill="both", expand=True, padx=6, pady=6)
        notebook.add(final_tab, text="Endantwort")

        steps_tab = ttk.Frame(notebook)
        self.steps_text = tk.Text(steps_tab, wrap="word")
        self.steps_text.pack(fill="both", expand=True, padx=6, pady=6)
        notebook.add(steps_tab, text="Verlauf")

        for widget in (self.final_text, self.steps_text):
            widget.configure(state="disabled")

    # --- Einstellungen ----------------------------------------------------

    def _values(self) -> dict[str, str]:
        return {
            "anthropic_api_key": self.anthropic_var.get().strip(),
            "mistral_api_key": self.mistral_var.get().strip(),
            "claude_model": self.claude_model_var.get().strip() or providers.DEFAULT_CLAUDE_MODEL,
            "mistral_model": self.mistral_model_var.get().strip() or providers.DEFAULT_MISTRAL_MODEL,
        }

    def _forget(self) -> None:
        if messagebox.askyesno("Löschen", "Gespeicherte Einstellungsdatei löschen?", parent=self):
            settings_store.delete()
            self.status.configure(text="Gespeicherte Einstellungen gelöscht.")

    def _persist_if_requested(self) -> None:
        if self.save_var.get():
            path = settings_store.save(self._values())
            self.status.configure(text=f"Gespeichert in {path}")

    # --- Ausführung -------------------------------------------------------

    def _start(self) -> None:
        if self.busy:
            return
        task = self.task_text.get("1.0", "end").strip()
        if not task:
            messagebox.showinfo("Hinweis", "Bitte eine Aufgabe eingeben.", parent=self)
            return
        values = self._values()
        try:
            self._persist_if_requested()
        except OSError as exc:
            messagebox.showerror("Speichern fehlgeschlagen", str(exc), parent=self)
            return

        self.busy = True
        self.run_button.configure(state="disabled")
        self.status.configure(text="Claude und Mistral arbeiten … (kann einige Minuten dauern)")
        self.warn_label.configure(text="")
        self._set_text(self.final_text, "")
        self._set_text(self.steps_text, "")
        rounds = int(self.rounds_var.get())

        claude = providers.make_claude(values["anthropic_api_key"], values["claude_model"])
        mistral = providers.make_mistral(values["mistral_api_key"], values["mistral_model"])

        def worker() -> None:
            try:
                result = orchestrator.run(
                    task, claude, mistral, rounds=rounds,
                    on_step=lambda s: self.events.put(("step", s)),
                )
                self.events.put(("done", result))
            except providers.ProviderError as exc:
                self.events.put(("error", str(exc)))
            except Exception as exc:  # letzte Sicherung, damit die Oberfläche nicht hängen bleibt
                self.events.put(("error", f"Unerwarteter Fehler: {exc}"))

        threading.Thread(target=worker, daemon=True).start()

    def _poll(self) -> None:
        try:
            while True:
                kind, payload = self.events.get_nowait()
                if kind == "step":
                    step: orchestrator.Step = payload
                    if step.kind != "final":
                        self._append(self.steps_text, f"\n— {_step_title(step)} —\n{step.content}\n")
                elif kind == "done":
                    self._finish(payload)
                elif kind == "error":
                    self.busy = False
                    self.run_button.configure(state="normal")
                    self.status.configure(text="Fehler")
                    messagebox.showerror("Fehler", payload, parent=self)
        except queue.Empty:
            pass
        self.after(100, self._poll)

    def _finish(self, result: orchestrator.Result) -> None:
        self.busy = False
        self.run_button.configure(state="normal")
        self._set_text(self.final_text, result.final)
        if result.warnings:
            self.warn_label.configure(text="\n".join("⚠ " + w for w in result.warnings))
        mode = "" if result.mode == "dual" else f" (Modus: {result.mode})"
        if result.converged:
            self.status.configure(text=f"Fertig, alle Prüfungen ohne Mängel{mode}.")
        else:
            self.status.configure(text=f"Fertig, offene Punkte eingearbeitet{mode}.")

    # --- Textfelder -------------------------------------------------------

    @staticmethod
    def _set_text(widget: tk.Text, content: str) -> None:
        widget.configure(state="normal")
        widget.delete("1.0", "end")
        widget.insert("1.0", content)
        widget.configure(state="disabled")

    @staticmethod
    def _append(widget: tk.Text, content: str) -> None:
        widget.configure(state="normal")
        widget.insert("end", content)
        widget.see("end")
        widget.configure(state="disabled")


def main() -> None:
    config.load_env()  # optional .env als Startwert
    App().mainloop()


if __name__ == "__main__":
    main()
