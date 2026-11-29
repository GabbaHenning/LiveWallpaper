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
   Blöcken (z. B. 100 ms) mit Sequenznummer und Zeitstempel an den Master. Der Master schreibt jede
   Spur **sofort in eine eigene Datei** (`SpoolWriter`, Roh-PCM) – nicht in den RAM (256 kbit/s
   wären ~115 MB/h pro Spur). Lücken (Paketverlust) werden mit Stille gefüllt.
5. **Stopp**: Master sendet `STOP`, alle Teilnehmer senden ihre Restblöcke, dann `BYE`.
6. **Mischen als eigener Schritt**: Beim Stopp werden die Spool-Dateien **blockweise** gemischt
   (`BlockMixer`, 4096 Samples pro Block, Regel identisch zu `ConferenceMix.mix`: Summe/√Anzahl
   aktiver Spuren) und als WAV gespeichert. Maximale Dauer: **2 Stunden** (`MAX_DURATION_MS`),
   danach stoppt der Master automatisch; die Dauer wird in der UI angezeigt.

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
- Audiodaten: binäre Frames `[u32 seq][u32 timestampMs][i16 pcm...]` (100 ms = 1600 Samples × 2 Byte = 3200 Byte + 8 Byte Header; das ergibt 256 kbit/s pro Spur – im LAN unkritisch).
- Clock-Sync: nach `welcome` tauschen Master/Teilnehmer 3 Ping-Nachrichten, Teilnehmer berechnet `ClockSync.sample` und schickt `sync`. **Zeitstempel-Semantik (entschieden, nach Review korrigiert):** Clients senden ms relativ zum eigenen Aufnahmestart (beginnt nach START-Eingang). Der nötige Versatz ist die START-Latenz ≈ RTT/2 (`ClockSync.best.delayMs / 2`), NICHT der Uhrenversatz – der fällt heraus. Server rechnet beim Spoolen um: `ts_master = ts_client + delayMs/2`; alle Spuren haben beim Mix Offset 0. **Eine Aufnahme pro Raum:** nach `stopAll()` ist der Raum fertig (Ergebnis + Verlassen); Server/Sessions/Spools werden nicht wiederverwendet.
- Sequenznummern + Jitter-Puffer auf Master-Seite; bei Verlust: Lücke mit Stille füllen (kein Knacken). Lücken bis 60 s werden mit Stille gefüllt (Position bleibt erhalten); erst darüber wird gekürzt. Stille ist pro Spur insgesamt auf 10 min begrenzt, die Spur selbst auf 2 h; die erste Kürzung wird geloggt (kein 68-GB-Nullen-Bug, keine unbegrenzte Dateigröße). Connect/Handshake haben Timeouts (10 s/15 s). Alle Socket-Schreibzugriffe pro Session sind gelockt; Frames werden atomar in einem write() gesendet. Watchdog stoppt nach max. 2 h automatisch ab Aufnahmestart.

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
- **In-App-Selbsttest (ein Gerät, 127.0.0.1):** Button „Selbsttest" im Konferenz-Hub – Server+Client im selben Prozess mit echtem TLS (Android-Runtime), Pinning-Negativtest, 10 Audio-Frames, Mix-Prüfung. Deckt den kompletten Stack auf dem Gerät ab, ohne zweites Gerät.
- Negativtests: falscher Zugangscode → reject; falscher Fingerabdruck → TLS/Pinning schlägt fehl; Teilnehmer mitten drin weg → Lücke = Stille, Datei trotzdem valide.

## Phasen

1. Protokoll + Transport nur lokal (Loopback), Unit-Tests grün. **Erledigt** (Modul `:conference`: FrameCodec/Protocol/Json/Sync + Tls/RoomInfo/SpoolWriter/BlockMixer/ConferenceServer/ConferenceClient).
2. Master-Server + Teilnehmer-Client im LAN **mit TLS-Pinning**, Audio-Spooling auf Datei, Block-Mixing, max. 2 h. **Erledigt** (gleicher Stand, Loopback-Tests inkl. falscher Code/falscher Fingerabdruck).
3. QR-Join (Anzeige + Scan) + UI (Hub/Room-Screens), Einbindung in `app` inkl. `INTERNET`-Permission und README-Claim-Anpassung. **In Arbeit (PR #2): Hub/Room-Screens, QR-Anzeige (ZXing), Controller, Master-Self-Recording, INTERNET-Permission + README-Claim angepasst. QR-Scan per Kamera erledigt (Phase 3b, PR #2: CameraX + ZXing, CAMERA-Runtime-Permission). Offen: Zwei-Geräte-Test im echten WLAN.**
4. Zwei-Geräte-Test im echten WLAN, ClockSync-Feinschliff, Jitter-Statistik in der UI.
5. README/PROJEKTWISSEN aktualisieren, Privacy-Claim präzisieren.

## Bekannte Grenzen

- Nur gleiches WLAN/LAN; kein Internet-Relay (Datenschutz-Entscheidung, bewusst).
- Paketverlust → kurze Stille statt Artefakten (kein aufwendiges PLC in v1).
- Akkuverbrauch durch dauerhaftes Streamen hoch – Hinweis in der UI.
- iOS: separate App nötig (eigenes Projekt).

## Entscheidungen für Phase 2 (verbindlich)

- **Audio nicht im Speicher sammeln.** Der Master schreibt jede Spur während der Aufnahme direkt in eine eigene Datei (Pfad z. B. `filesDir/conference/<sessionId>/track-<id>.pcm`). Bei 256 kbit/s pro Spur sind das ca. 115 MB pro Stunde und Spur.
- **Mischen beim Stopp streamend:** Die Spuren werden aus den Dateien gelesen und in einem Durchlauf in die WAV geschrieben (`WavWriter` mit Blockweise-Schreiben). Kein Komplett-Array pro Spur im RAM. `ConferenceMix` braucht dafür eine Variante, die aus Blöcken arbeitet.
- **Maximale Dauer:** 2 Stunden pro Konferenz-Aufnahme. Der Master beendet die Aufnahme automatisch dort und zeigt es in der UI an.
- **TLS:** Fingerabdruck-Pinning mit selbst-signiertem RSA-2048-Zertifikat pro Raum. Kein CA-Modell.
- **Tests:** Loopback über 127.0.0.1 mit echtem TLS. Ein Test für die Dateispeicherung (Spur wird während der Aufnahme geschrieben, nicht erst am Ende).
