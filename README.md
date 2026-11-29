# Rekorder – Android-Diktier- und Aufnahme-App

Werbefreie Rekorder-App für Android (Min. Android 8.0). Keine Werbung, kein Tracking.
**Datenschutz:** Aufnahmen verlassen das Gerät nur, wenn du sie selbst teilst. Die
`INTERNET`-Berechtigung ist **nur für den optionalen Konferenzmodus** deklariert (lokales WLAN,
TLS mit Zertifikats-Fingerabdruck-Pinning); ohne Konferenzmodus sendet die App nichts.

## Funktionen

- **Aufnehmen** mit Anzeige der laufenden Zeit und Pegelanzeige, Pause/Weiter, Stopp.
  Die Aufnahme läuft im Vordergrund-Dienst weiter, wenn die App in den Hintergrund geht.
- **Optionen während der Aufnahme**
  - Taschenlampe langsam blinken lassen (Abstand 1–10 s einstellbar).
  - Farbiger, pulsierender **Statusring** am oberen Rand (dort, wo die Frontkamera sitzt):
    Farbe, Größe und Abstand vom Rand einstellbar.
- **Bearbeiten**
  - Wellenform mit Auswahl durch Ziehen, Wiedergabe der Auswahl.
  - Auswahl behalten oder löschen (Schneiden).
  - Lautstärke der Auswahl ±3 dB, Normalisieren, Ein- und Ausblenden.
  - **Rauschen entfernen** (spektrale Subtraktion, Stärke einstellbar; Rauschprofil = Auswahl oder die ersten 0,5 s).
  - Rumpeln entfernen (Hochpass 100 Hz).
  - Rückgängig (eine Stufe).
- **Teilen** über das Android-Teilen-Menü: Bluetooth, Messenger, Cloud-Apps, Dateien.
- Aufnahmen werden als unkomprimierte **WAV-Dateien** gespeichert (16 Bit, Mono).

### Ehrliche Grenzen

- Der Statusring ist nur sichtbar, solange die App geöffnet ist. Ein Ring über anderen Apps
  oder bei gesperrtem Bildschirm bräuchte die Berechtigung „Über anderen Apps einblenden“
  und ist hier nicht umgesetzt.
- Die Frontkamera wird nicht benutzt; der Ring ist eine reine Bildschirmanzeige.
- WAV ist unkomprimiert: etwa 5 MB pro Minute bei 44,1 kHz, etwa 2 MB bei 16 kHz.
- Die Bearbeitung lädt die ganze Aufnahme in den Arbeitsspeicher. Sehr lange Aufnahmen
  (mehr als etwa eine Stunde) können auf älteren Geräten zu langsam oder zu groß werden.
- Die Rauschunterdrückung ist ein einfaches Verfahren. Sie funktioniert gut bei gleichmäßigem
  Rauschen (Lüfter, Summen, Rauschen), weniger gut bei Hintergrundgesprächen oder Musik.

## Projektaufbau

| Modul | Inhalt |
|-------|--------|
| `dsp/` | Reines Kotlin: WAV lesen/schreiben, FFT, Schnitt, Lautstärke, Fade, Hochpass, Rauschunterdrückung, mit Unit-Tests |
| `app/` | Android-App: Jetpack Compose, Aufnahmedienst, Taschenlampe, Teilen |

## Voraussetzungen zum Bauen

- JDK 21
- Android SDK mit Plattform 35 und Build-Tools 35.0.0 (über Android Studio oder `sdkmanager`)
- Gradle-Wrapper liegt bei (`./gradlew`), Gradle 8.14.3

## Bauen und testen

```bash
# 1. SDK-Pfad festlegen (nur lokal, nicht ins Repository committen)
echo "sdk.dir=/pfad/zum/android-sdk" > local.properties

# 2. Unit-Tests der Audio-Bearbeitung (läuft ohne Android)
./gradlew :dsp:test

# 3. Debug-APK bauen
./gradlew :app:assembleDebug
# Ergebnis: app/build/outputs/apk/debug/app-debug.apk
```

### Signierte Release-APK für die Weitergabe

Einmalig einen Schlüssel anlegen (außerhalb des Repositories aufbewahren, Passwörter sicher ablegen):

```bash
keytool -genkeypair -v -keystore ~/rekorder-release.jks -alias rekorder \
  -keyalg RSA -keysize 4096 -validity 10000
```

In `~/.gradle/gradle.properties` eintragen:

```properties
rekorderKeystore=/home/DEINNAME/rekorder-release.jks
rekorderStorePassword=...
rekorderKeyAlias=rekorder
rekorderKeyPassword=...
```

Dann:

```bash
./gradlew :app:assembleRelease
# Ergebnis: app/build/outputs/apk/release/app-release.apk
```

Ohne diese Einträge wird die Release-Datei mit dem Debug-Schlüssel signiert. Dann lässt sie sich
nur zum Testen installieren, nicht zum Verteilen.

## Installation auf dem Gerät

1. APK auf das Handy kopieren.
2. In den Android-Einstellungen „Installation aus unbekannten Quellen“ für die Datei-App erlauben.
3. APK antippen und installieren.

Beim ersten Start fragt die App nach der Mikrofon-Berechtigung (und, ab Android 13, nach Benachrichtigungen).

## Lizenz

MIT – siehe Datei [LICENSE](LICENSE).
