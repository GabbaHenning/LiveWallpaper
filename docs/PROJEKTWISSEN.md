# Rekorder – Projektwissen

Diese Datei fasst den Stand des Projekts zusammen. Sie ist für alle gedacht, die am Projekt mitarbeiten, auch KI-Assistenten. Bitte halte sie aktuell, wenn sich Architektur, Entscheidungen oder der Teststand ändern.

## Ziel

Werbefreie Android-Rekorder-App für Sprache und Musik, die andere kostenlos nutzen können.
Kernfunktionen: Aufnehmen mit Zeitanzeige, Optionen während der Aufnahme (Taschenlampe blinkt, Statusring), Bearbeiten (schneiden, Lautstärke, Rauschen entfernen, Hochpass), Teilen über das System-Teilen-Menü.

Geplant, noch nicht gebaut: Konferenzmodus (siehe unten).

## Repository und Branch

- Repo: `GabbaHenning/LiveWallpaper`
- Entwicklungsbranch: `ccr-20b837bd-xsvbci`
- Arbeitsbranch für Optimierungen: `optimize/rekorder-ccr` (PR #2)
- Sprache der Oberfläche: Deutsch (Texte im Code fest eingetragen, `strings.xml` enthält nur `app_name`)

## Architektur

| Modul | Inhalt |
|---|---|
| `dsp/` | Reines Kotlin ohne Android: WAV lesen/schreiben (`Wav.kt`), FFT (`Fft.kt`), Bearbeitung (`AudioEdit.kt`), Rauschunterdrückung per spektraler Subtraktion (`Denoiser.kt`), Konferenz-Mischung und Zeitabgleich (`ConferenceMix.kt`). Hat Unit-Tests. |
| `app/` | Android-App mit Jetpack Compose |
| `conference/` | Reines Kotlin/JVM, Konferenzmodus Phase 1+2 (PR #2): Frame-Protokoll (`FrameCodec`), Steuer-Nachrichten (`Protocol`/`Msg`), JSON-Codec (`Json`), Sync-Helfer (`Sync.kt`, nutzt `dsp` `ClockSync`/`ConferenceMix`), TLS mit Fingerprint-Pinning (`Tls.kt`), QR-Payload (`RoomInfo.kt`), Audio-Spooling auf Datei (`SpoolWriter.kt`), blockweises Mischen (`BlockMixer.kt`), Master/Teilnehmer (`ConferenceServer.kt`/`ConferenceClient.kt`). Unit-Tests grün (siehe Stand). |

Wichtige Dateien in `app/src/main/kotlin/app/rekorder/`:
- `MainActivity.kt`: Start, Theme, Fehlerprotokoll-Initialisierung
- `Settings.kt`: Einstellungen (SharedPreferences, `SettingsStore`)
- `RecordingState.kt`: gemeinsamer Aufnahmezustand (StateFlows)
- `Recordings.kt`: Dateiverwaltung, Umbenennen, Arbeitskopie, Undo
- `audio/AudioCapture.kt`: Mikrofon-Aufnahme direkt in WAV
- `service/RecordingService.kt`: Vordergrunddienst, Taschenlampen-Schleife, Benachrichtigung
- `service/Torch.kt`: Taschenlampe über `CameraManager.setTorchMode`
- `AppLog.kt`: Fehlerprotokoll in einer Datei
- `Share.kt`: Teilen über FileProvider
- `ui/`: Navigation, Startseite, Aufnahme, Einstellungen, Editor

## Entscheidungen und Gründe

- **WAV statt AAC:** Bearbeitung ist auf Samples direkt einfacher. Nachteil: große Dateien (ca. 5 MB/min bei 44,1 kHz).
- **Keine INTERNET-Berechtigung:** Die App kann nichts senden. Das ist ein Datenschutz- und Vertrauensargument.
- **Keine Werbung, kein Tracking:** Ist Ziel des Projekts.
- **Taschenlampe ohne Kamera-Berechtigung:** `setTorchMode` braucht keine Berechtigung. Die Kamera-ID wird gecacht, damit nicht bei jedem Blinken die Kamera-Schnittstelle abgefragt wird.
- **Kotlin-Compiler im Prozess (`kotlin.compiler.execution.strategy=in-process`):** Der Kotlin-Daemon ist in Android Studio auf dem Testgerät abgestürzt.
- **Fehlerprotokoll (`AppLog`):** Schreibt Ereignisse und Java-Fehler in eine Datei; in den Einstellungen kann sie geteilt werden. Native Abstürze lassen sich damit nicht abfangen.
- **Einzelne Undo-Stufe:** Die Arbeitskopie wird vor jeder Änderung gesichert.
- **Speichern nur explizit:** Änderungen liegen zuerst in `filesDir/work`, erst „Speichern“ überschreibt die Aufnahme.
- **Lizenz: MIT** (Datei `LICENSE`, PR #2).
- **FLASHLIGHT-Berechtigung deklariert:** `setTorchMode` verlangt laut Doku die normale (Install-time-)Berechtigung `android.permission.FLASHLIGHT`; ohne sie kann es auf manchen Geräten eine `SecurityException` geben. Kosten: keine Runtime-Abfrage. (Gegenposition: nicht belegt, dass Geräte sie wirklich verlangen – bleibt im PR #2 als Entscheidungspunkt fürs Review.)

## Stand und Tests

Was nachweislich lief (laut Rückmeldung des Entwicklers):
- `./gradlew :dsp:test` lief nach Korrekturen grün (Test-Fehler bei Temp-Datei-Präfixen und Double-Typen wurden behoben).
- `./gradlew :app:assembleDebug` lief erfolgreich, mit einer Deprecation-Warnung für `LocalLifecycleOwner` (inzwischen umgestellt).
- Aufnahme funktioniert, nach dem Stopp kein Einfrieren mehr (nach Umstellung der Taschenlampe und Cachen der Kamera-ID).

Was noch nicht durch einen Build bestätigt ist:
- Fehlerprotokoll (`AppLog.kt`), Umbenennen, neues Startseiten-Layout, Speichern in der Editor-Leiste. Die Änderungen wurden nur per Skript auf fehlende Imports geprüft. Bitte baue neu, bevor du sie als fertig betrachtest.
- `./gradlew :conference:test` (PR #2, Phasen 1+2 inkl. Bugfix `f7d8e51`: BlockMixer-Überlappung, Server-Drain in stopAll) und `./gradlew :app:assembleDebug` liefen nach `git pull` grün in Android Studio (bestätigt durch Entwickler): 25/25 Tests grün (JsonTest, ProtocolTest, FrameCodecTest, SyncTest, TlsTest, RoomInfoTest, BlockMixerTest, ServerClientTest).
- In-App-Selbsttest Konferenzmodus (Loopback 127.0.0.1, echtes TLS via Android-Runtime, Pinning-Negativtest, Streaming, Mix): auf dem Gerät „OK" (bestätigt durch Entwickler, Commit `900b790`; nach Review-Fix `9ff7695` erneut grün bestätigt). Nach Claudes Folge-Commit `34e66ae` (Startlatenz-Regressionstest, SpoolWriter-Limits + SpoolWriterTest): `./gradlew clean :app:assembleDebug :conference:test` komplett grün (bestätigt durch Entwickler). Zwei-Geräte-Test im WLAN steht noch aus.

Hinweis zur Entwicklungsumgebung: In der Vibe-Sandbox läuft Gradle inzwischen: JDK 21 via `pip install install-jdk` (Adoptium), Android SDK via cmdline-tools + `sdkmanager "platforms;android-35" "build-tools;35.0.0"`, Wrapper lädt Gradle 8.14.3. Verifiziert: `:dsp:test`, `:conference:test` (31/31) und `:app:assembleDebug` grün in der Sandbox (Tip `34e66ae`/`8d16f0d`). Nur Geräte-Tests (UI, Selbsttest, echtes WLAN) brauchen Android Studio/echte Geräte.

## Bekannte Probleme

1. **Einfrieren beim Stoppen einer Aufnahme (ca. 4 s nach Start):** Ursache nicht eindeutig belegt. Logcat zeigte kurz vor dem Prozessende einen Kamera-Zugriff der Taschenlampe, ein Java-Fehler war nicht sichtbar. Verdacht: nativer Absturz im Kamera- oder Audio-Treiber. Gegenmaßnahme: Kamera-ID cachen. Ob das die eigentliche Ursache ist, ist nicht bestätigt. Vorgehen bei Wiederholung: Fehlerprotokoll teilen.
2. **Editor-Wiedergabe:** `MediaPlayer` wird bei jeder Änderung neu auf dem Hauptthread erstellt und geladen. Kann kurze Ruckler verursachen. Verbesserung: `prepareAsync` und weniger Neuerstellung.
3. **Statusring:** Nur sichtbar, solange die App im Vordergrund ist.
4. **Lange Aufnahmen:** Die Bearbeitung lädt die ganze Datei in den Speicher. Ab ca. einer Stunde kann es auf älteren Geräten zu eng werden.
5. **START_NOT_STICKY im Dienst:** Wird der Prozess beendet, endet die Aufnahme. Umstellung auf `START_STICKY` braucht eine saubere Logik für `null`-Intents, sonst startet der Dienst ohne Aktion.

## Konferenzmodus (geplant, nicht gebaut)

Idee: Mehrere Geräte nehmen gleichzeitig auf. Der Master sammelt die Spuren und mischt sie zu einer Datei.

Festgelegt:
- Verbindung über WLAN, nicht Bluetooth (Bandbreite: ca. 256 kbit/s pro Teilnehmer bei 16 kHz/16 Bit). Apple ist nur über eine eigene iOS-App möglich, das ist ein separates Projekt.
- Verschlüsselung über TLS.
- Beitritt über QR-Code mit Raumname, Zugangscode und Zertifikats-Fingerabdruck.

Design: `docs/KONFERENZMODUS.md` (PR #2).

Phase 1+2 gebaut und getestet grün (PR #2, Modul `conference/`): Frame-Protokoll (`FrameCodec`), Steuer-Nachrichten (`Protocol`/`Msg`), JSON-Codec (`Json`), Sync-Helfer (`Sync.kt`), TLS+Pinning (`Tls.kt`), QR-Payload (`RoomInfo.kt`), SpoolWriter, BlockMixer, ConferenceServer/ConferenceClient.

Bereits im Code und wird verwendet (nicht neu geschrieben):
- `ConferenceMix.mix`: richtet Spuren mit Startversatz aus und addiert sie. Überlappungen werden durch die Wurzel der Anzahl gleichzeitiger Spuren geteilt. (genutzt von `conference/Sync.kt`)
- `ClockSync`: Zeitabgleich nach dem NTP-Prinzip, wählt die Messung mit der kürzesten Laufzeit. (genutzt von `conference/Sync.kt`)

Phase 3 erledigt (PR #2): Hub/Room-Screens, QR-Anzeige + QR-Scan (CameraX/ZXing, `CAMERA`-Runtime-Permission nur fürs Scannen), `ConferenceController`, Master-Self-Recording, `INTERNET` + README-Claim, In-App-Selbsttest (auf Gerät „OK"). App hängt von `:conference` ab. Offen: Zwei-Geräte-Test im echten WLAN, mDNS (v2).

Permission-Entscheidung (getroffen, PR #2): WLAN+TLS mit `INTERNET`, Netzwerk-Code gekapselt im Modul `conference/`; README-Claim angepasst ("INTERNET nur für den Konferenzmodus, lokales WLAN, TLS mit Pinning; ohne Konferenzmodus sendet die App nichts").

## Offene Entscheidungen

- Lizenz: erledigt – MIT (PR #2).
- Entwicklungsbranch: angelegt – `optimize/rekorder-ccr` (PR #2).
- INTERNET vs. lokales Netz für den Konferenzmodus: entschieden – WLAN+TLS mit `INTERNET`, gekapselt in `conference/`, README-Claim angepasst (PR #2).
- Start-Verhalten des Dienstes (siehe Problem 5).

## Hinweise zur Mitarbeit

- Commits mit der Zeile `Claude-Session:` und ohne Modellnamen in Commit-Nachrichten.
- Bei Änderungen: erst prüfen (Imports, Referenzen), dann committen. Klar sagen, was kompiliert oder getestet wurde und was nicht.
- Keine Passwörter, Tokens oder persönlichen Daten in Dateien oder Commits.
