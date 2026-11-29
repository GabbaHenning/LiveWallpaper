# Design: Konferenzmodus (mehrere Geräte nehmen gleichzeitig auf)

Status: **Konzept, noch nicht implementiert.** Dieses Dokument beschreibt das geplante Design.
Basis: Abschnitt „Konferenzmodus" in `docs/PROJEKTWISSEN.md`. Bereits vorhandene Bausteine:
`dsp/ConferenceMix.kt` (`ConferenceMix.mix`, `ClockSync`) mit Unit-Tests.

## Ziel

Mehrere Android-Geräte nehmen im selben Raum gleichzeitig auf. Ein **Master**-Gerät sammelt
alle Spuren live, synchronisiert die Uhren und mischt am Ende eine WAV-Datei
(`ConferenceMix.mix`). Ergebnis: eine Aufnahme, in der alle Sprecher zu hören sind.

Nicht-Ziele (v1): iOS (separates Projekt), Video, Realtime-Mithören beim Master während der Aufnahme.

## Rollen und Ablauf

1. **Raum erstellen** (Master): Raumname + Zugangscode werden generiert, TLS-Zertifikat wird
   erzeugt (selbst-signiert), Fingerabdruck berechnet. QR-Code zeigt: `rekorder-conf://join?room=...&code=...&fp=<sha256>`.
2. **Teilnehmer joinen** per QR-Scan (Kamera) oder manuelle Eingabe. Teilnehmer baut TLS-Verbindung
   zum Master auf und pinnt den Zertifikats-Fingerabdruck (`fp`) – ohne passenden Fingerabdruck
   wird die Verbindung abgelehnt (Schutz gegen MitM im WLAN).
3. **Aufnahme-Start synchronisieren**: Master sendet `START` mit seiner Zeit `t0`; Teilnehmer
   antworten und messen `t0..t3` nach dem NTP-Prinzip (`ClockSync.sample`), daraus
   `ClockSync.best` → Versatz `offsetMs` pro Teilnehmer.
4. **Live-Streaming**: Jeder Teilnehmer streamt PCM (16 Bit, Mono, 16 kHz ≈ 256 kbit/s) in
   Blöcken (z. B. 100 ms) mit Sequenznummer an den Master. Der Master puffert pro Spur
   (Jitter-Puffer, z. B. 500 ms) und zählt Paketverluste.
5. **Stopp**: Master sendet `STOP`, alle Teilnehmer senden ihre Restblöcke, dann `BYE`.
6. **Mischen**: Master rechnet jeden Versatz in Samples um (`offsetSamples = offsetMs * sampleRate / 1000`,
   negativ = früher starten), ruft `ConferenceMix.mix(tracks)` auf und speichert das Ergebnis als WAV
   in `recordings/` (gleiche Dateiverwaltung wie normale Aufnahmen, inkl. Editor/Share).

## Transport (offene Entscheidung – beeinflusst Permissions!)

| Option | Permission | Besonderheit |
|---|---|---|
| WLAN + TLS-Sockets (IP des Masters im LAN) | `INTERNET` nötig | kollidiert mit dem Privacy-Claim „keine INTERNET-Berechtigung"; Claim müsste eingeschränkt werden („sendet nur im Konferenzmodus an Geräte im selben Raum") |
| Wi-Fi Direct / Nearby Connections (Play Services) | `NEARBY_WIFI_DEVICES` (Android 13+), kein `INTERNET` | kein klassisches WLAN nötig, aber Google-Play-Services-Abhängigkeit |

**Empfehlung v1:** WLAN + TLS-Sockets mit `INTERNET`, aber **bewusst gekapselt**: Der Netzwerk-Code
liegt in einem eigenen Modul/Objekt (`conference/`), das nur im Konferenzmodus aktiv ist; die App
sendet ohne Konferenzmodus nichts (im Manifest dokumentieren, im README ehrlich formulieren).

## Protokoll (v1, binär + JSON-Steuerung)

- Verbindung: TLS 1.3 (oder 1.2), selbst-signiertes Zertifikat pro Raum, Pinning über Fingerabdruck aus dem QR-Code.
- Erste Nachricht nach TLS-Handshake: JSON `{"type":"hello","room":...,"code":...,"fp":...,"clientName":...}` – Master vergleicht `code` und `fp`, antwortet `{"type":"welcome","sampleRate":16000,"assignedId":n}` oder `{"type":"reject","reason":...}`.
- Steuerung: JSON-Nachrichten mit Längenpräfix (`{"type":"start","t0":...}`, `{"type":"stop"}`, `{"type":"bye"}`).
- Audiodaten: binäre Frames `[u32 seq][u32 timestampMs][i16 pcm...]` (100 ms = 1600 Samples = 3200 Bytes + 8 Bytes Header ≈ 32 kbit/s… praktisch 256 kbit/s gesamtstrom pro Spur – Bandbreite im LAN unkritisch).
- Clock-Sync: nach `welcome` tauschen Master/Teilnehmer 3 Ping-Nachrichten (`{"type":"ping","t":...}` / `{"type":"pong","t0":...,"t1":...}`), Teilnehmer berechnet `ClockSync.sample`.
- Sequenznummern + Jitter-Puffer auf Master-Seite; bei Verlust: Lücke mit Stille füllen (kein Knacken).

## UI (Compose, neue Screens)

- `ConferenceHubScreen`: „Raum erstellen" (zeigt QR + Code) oder „Raum beitreten" (QR-Scan via CameraX oder manuelle Eingabe).
- `ConferenceRoomScreen`: Teilnehmerliste mit Pegelanzeige, gemeinsamer Start-/Stopp-Button (Master), Status „streamt / Puffer / Verlust %".
- Ergebnis landet als normale Aufnahme in der Bibliothek → Editor/Share wie gewohnt.

## Permissions & Manifest (bei WLAN/TLS-Variante)

- `INTERNET` hinzufügen (siehe Transport-Entscheidung).
- Kamera für QR-Scan: `CAMERA` nur wenn der In-App-Scanner genutzt wird (Runtime-Permission); sonst manuelle Eingabe ohne Kamera.
- Optional `CHANGE_WIFI_MULTICAST_STATE` für mDNS-Discovery (v2; v1 nutzt IP/QR direkt).

## Testplan

- Unit (JVM, ohne Android): Protokoll-Encode/Decode, Sequenz-/Puffer-Logik, ClockSync-Rundung – analog zu `dsp`-Tests mit Loopback-Sockets auf localhost.
- Integration: zwei Emulatoren im selben AVD-Netz oder zwei Geräte im selben WLAN; Test: 3× 10 s Aufnahme → gemischte WAV hat erwartete Länge und enthält beide Spuren (ConferenceTest deckt das Mischen bereits ab).
- Negativtests: falscher Zugangscode → reject; falscher Fingerabdruck → TLS/Pinning schlägt fehl; Teilnehmer mitten drin weg → Lücke = Stille, Datei trotzdem valide.

## Phasen

1. Protokoll + Transport nur lokal (Loopback), Unit-Tests grün.
2. Master-Server + Teilnehmer-Client im LAN, ein Gerät, manueller Test.
3. QR-Join + TLS-Pinning + UI.
4. Jitter-Puffer, Verlustbehandlung, ClockSync-Feinschliff.
5. README/PROJEKTWISSEN aktualisieren, Privacy-Claim präzisieren.

## Bekannte Grenzen

- Nur gleiches WLAN/LAN; kein Internet-Relay (Datenschutz-Entscheidung, bewusst).
- Paketverlust → kurze Stille statt Artefakten (kein aufwendiges PLC in v1).
- Akkuverbrauch durch dauerhaftes Streamen hoch – Hinweis in der UI.
- iOS: separate App nötig (eigenes Projekt).
