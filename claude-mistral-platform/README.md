# Claude + Mistral – gemeinsame Antwort-Plattform

Du gibst eine Aufgabe ein. Claude und Mistral schreiben jeweils einen eigenen Entwurf,
prüfen die Antwort des anderen auf Fehler und Lücken, überarbeiten ihre eigene Antwort
und Claude fasst am Ende eine geprüfte Endantwort zusammen. Der komplette Verlauf
(Entwürfe, Prüfungen, Überarbeitungen) ist einsehbar.

Ziel: genauere Antworten, weil jede Antwort zweimal durchgearbeitet wird – von einem
anderen Modell.

Keine Abhängigkeiten: nur Python 3.10+ (Standardbibliothek).

## Dateien

| Datei | Zweck |
|---|---|
| `orchestrator.py` | Kernlogik: Entwurf → Gegenprüfung → Überarbeitung → Zusammenfassung |
| `providers.py` | Aufrufe der Anthropic- und Mistral-API |
| `app_desktop.py` | Desktop-App mit Fenster (Tkinter), Schlüssel direkt eingeben |
| `settings_store.py` | Lokale Einstellungsdatei (optional, Rechte 600) |
| `server.py` | Web-App (Server + Oberfläche) |
| `static/index.html` | Oberfläche der Web-App |
| `cli.py` | Kommandozeilen-Programm |
| `config.py` | Liest optional eine `.env`-Datei |
| `tests/test_orchestrator.py` | Tests der Ablauflogik inkl. Ausfälle (ohne echte API) |
| `tests/test_server.py` | Tests für Token-Schutz und Bindung |

## 1. Einrichtung

1. API-Schlüssel besorgen:
   - Anthropic: https://console.anthropic.com/settings/keys
   - Mistral: https://console.mistral.ai/api-keys
2. Im Ordner `claude-mistral-platform/` die Datei `.env.example` nach `.env` kopieren
   und die Schlüssel eintragen:
   ```bash
   cp .env.example .env
   # dann in .env die Werte für ANTHROPIC_API_KEY und MISTRAL_API_KEY eintragen
   ```
   `.env` steht in `.gitignore` und wird nicht committet.

## 2. Starten

### Desktop-App (empfohlen für den Eigenbetrieb)

```bash
cd claude-mistral-platform
python3 app_desktop.py
```

Ein Fenster öffnet sich. Du trägst die API-Schlüssel direkt dort ein, stellst die Aufgabe
und liest Endantwort und Verlauf in Tabs. Kein Browser, kein Server, keine Ports.

- **Schlüssel speichern** ist standardmäßig aus. Nur wenn du das Häkchen setzt, landen
  die Werte in `~/.claude_mistral/settings.json` (Rechte 600, nur für deinen Benutzer lesbar).
  Ohne Häkchen gelten die Schlüssel nur bis zum Schließen des Fensters.
- **Gespeicherte löschen** entfernt diese Datei.
- Startwerte kommen aus der gespeicherten Datei, sonst aus Umgebungsvariablen bzw. `.env`.

Voraussetzung: Tkinter. Es ist bei Python auf Windows und macOS meist dabei. Unter Linux:
`sudo apt install python3-tk` (Debian/Ubuntu).

### Web-App

```bash
cd claude-mistral-platform
python3 server.py
```

Dann im Browser http://127.0.0.1:8000 öffnen. Oben auf der Seite steht, ob beide
Schlüssel erkannt wurden.

Wenn `APP_TOKEN` gesetzt ist, fragt die Seite beim ersten Zugriff nach diesem Token.
Die Eingabe bleibt nur für die laufende Browser-Sitzung gespeichert.

Port ändern: `PORT=9000 python3 server.py`

**Zugriffsschutz:** Setze in `.env` ein `APP_TOKEN`. Dann verlangt jede API-Anfrage dieses
Token (Header `Authorization: Bearer …`). Ohne Token startet der Server nur auf
`127.0.0.1`. Der Versuch, ihn ohne Token auf einer anderen Adresse zu starten, wird
verweigert.

### Kommandozeile

```bash
cd claude-mistral-platform
python3 cli.py "Erkläre den Unterschied zwischen TCP und UDP"
python3 cli.py --rounds 3 --verbose "Deine Frage"      # alle Zwischenschritte zeigen
echo "Deine Frage" | python3 cli.py                    # Aufgabe über stdin
```

### Tests

```bash
cd claude-mistral-platform
python3 -m unittest discover -s tests -v
```

## 3. Ablauf

1. **Entwürfe:** Claude und Mistral beantworten die Aufgabe parallel und unabhängig.
2. **Prüfung:** Claude prüft Mistrals Antwort, Mistral prüft Claudes Antwort. Jede
   Prüfung beginnt mit `STATUS: OK` oder `STATUS: MÄNGEL` und listet konkrete Mängel.
3. **Stopp, wenn beide OK melden.** Sonst:
4. **Überarbeitung:** Jedes Modell überarbeitet die eigene Antwort anhand der Kritik
   des anderen. Dann beginnt eine neue Prüfrunde.
5. **Endantwort:** Nach der letzten Runde fasst Claude beide Antworten zusammen und
   berücksichtigt offene Kritik. Widersprüche werden benannt.

**Ausfall eines Modells:** Scheitert ein Aufruf (z.B. fehlender Schlüssel, Netzwerk,
Rate-Limit), läuft der Ablauf mit dem anderen Modell weiter:
- Das verbleibende Modell prüft nur die eigene Antwort (Selbstprüfung).
- Die Endantwort entsteht ohne Zusammenführung, bzw. vom verbleibenden Modell.
- Die Oberfläche zeigt die Ausfälle als Warnung an, die Antwort enthält den Modus
  `nur Claude` bzw. `nur Mistral`. Die CLI gibt die Warnungen auf stderr aus.
- Fallen beide aus, bricht der Lauf mit Fehlermeldung ab.

Anzahl Prüfrunden: 1–3 (Standard 2). Mehr Runden = genauer, aber langsamer und teurer.

## 4. Konfiguration (Umgebungsvariablen oder `.env`)

| Variable | Standard | Bedeutung |
|---|---|---|
| `ANTHROPIC_API_KEY` | – | Pflicht |
| `MISTRAL_API_KEY` | – | Pflicht |
| `CLAUDE_MODEL` | `claude-sonnet-5-5` | Claude-Modell |
| `MISTRAL_MODEL` | `mistral-large-latest` | Mistral-Modell |
| `APP_TOKEN` | – | Zugriffstoken für die Web-App. Pflicht, sobald `HOST` nicht Loopback ist |
| `HOST` | `127.0.0.1` | Adresse der Web-App |
| `PORT` | `8000` | Port der Web-App |

Bei der Desktop-App gelten Schlüssel und Modelle aus dem Fenster, die Variablen
`ANTHROPIC_API_KEY` usw. dienen nur als Startwerte.

Modellnamen bitte vor dem Einsatz in der jeweiligen Dokumentation prüfen, da sich
Modelle ändern. Preise stehen auf den Anbieterseiten; hier nichts davon fest eingetragen.

## 5. Troubleshooting

| Problem | Ursache / Lösung |
|---|---|
| `ANTHROPIC_API_KEY ist nicht gesetzt.` | `.env` fehlt oder Variable leer. Im Ordner `claude-mistral-platform/` prüfen. |
| `HTTP 401 … invalid x-api-key` | Schlüssel falsch oder widerrufen. Neuen Schlüssel erzeugen. |
| `HTTP 429` | Rate-Limit oder Guthaben erschöpft. Kurz warten bzw. Abrechnung prüfen. |
| `HTTP 404` mit Modellnamen | Modell existiert nicht (mehr). `CLAUDE_MODEL` / `MISTRAL_MODEL` anpassen. |
| `Zugriffstoken fehlt oder ist falsch` | In der Oberfläche den Token eingeben (oder `APP_TOKEN` in `.env` prüfen). |
| `Start abgebrochen: Ohne APP_TOKEN …` | Entweder `HOST=127.0.0.1` lassen oder `APP_TOKEN` setzen. |
| Antwort mit Warnung „ist ausgefallen“ | Ein Modell fiel aus, die Antwort kommt vom anderen. Ursache steht in der Warnung. |
| `Verbindung zu … fehlgeschlagen` | Keine Internetverbindung oder Firmen-Proxy/Firewall blockiert den Host (`api.anthropic.com`, `api.mistral.ai`). |
| Web-App lädt, aber Anfrage hängt lange | Normal: mehrere Modellaufrufe hintereinander, je nach Runden 1–5 Minuten. |
| Port belegt | `PORT=8001 python3 server.py` |

## 6. Hinweise

- Die Web-App ist standardmäßig nur auf `127.0.0.1` erreichbar. Für den Zugriff aus
  dem Netz immer `APP_TOKEN` setzen. Ohne Token könnte jeder Erreichbare deine
  API-Schlüssel kostenpflichtig nutzen. Der Server ist für den Betrieb hinter einem
  HTTPS-Reverse-Proxy gedacht, er spricht selbst kein TLS.
- Jede Aufgabe löst mehrere kostenpflichtige Aufrufe aus (bei 2 Runden grob 8–10 Aufrufe).
- Modellausgaben werden in der Oberfläche als reiner Text angezeigt, nicht als HTML.
