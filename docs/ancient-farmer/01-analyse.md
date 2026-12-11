# Ancient Farmer – Schritt 1: Analyse

Stand 2026-12-11, Code-Stand c41a3b9 (noch nicht installiert). Ziel des Besitzers: im stark gesprengten Nether
(auf Tunnelhöhe stellenweise 10 %, stellenweise 70 % Netherrack weg, im Mittel ~50 %) möglichst viel Ancient
Debris holen und **nie hängen**.

Grundlage:
- 59 Diagnose-Dateien vom 09.–10.12. mit ~46,6 h Aufnahme, 1 412 Debris und 245 219 abgebauten Blöcken. Dazu
  `latest.log` und die `.log.gz` (Chat, Server-Meldungen).
- Den Code der Zustandsmaschine (`Farmer.java`), der Wege/Abbau (`DebrisTunnel.java`) und der Helferklassen
  (`Ancient*.java`) haben drei Agenten vollständig gelesen. Die wichtigsten Funde habe ich selbst im Code
  nachgeprüft (markiert mit ✔).

Kennzeichnung: **hoch** heißt, es kostet viel Debris oder kann ihn unbegrenzt festhalten. **mittel** heißt, es
kostet spürbar Zeit. **niedrig** heißt, es ist selten oder klein.

---

## 1. Wohin die Zeit geht (aus den Logs)

| Tätigkeit | Anteil | Stunden |
|---|---|---|
| Laufen/Suchen in FARM (Weg folgen, kein Abbauziel) | 59 % | 28,6 |
| Abbauen (`mining`) | 24 % | 11,7 |
| Streifen-Tunnel (`legacy_tunnel`) | 5,7 % | 2,7 |
| Wartet auf ein offenes Fenster (`waiting_screen`) | 4,3 % | 2,1 |
| Warten nach 3×3-Abbau (`area_settle`) | 1,4 % | 0,7 |
| Reparieren, Essen, Shop, Order, Müll, /rtp, Spawn | zusammen ~3 % | ~1,5 |

Was die Zahlen sagen:
- **Die Nebenarbeiten sind nicht das Problem.** Reparatur, Essen, Shop, Order und /rtp kosten zusammen nur ~3 %.
  Ein /rtp dauert im Median 3 s, im schlechtesten Zehntel 8 s.
- `waiting_screen` (2,1 h) stammt fast ganz aus dem einen Fall, in dem ein fremdes Fenster ihn 2 h festhielt. Das
  ist in 709d852 behoben: die Wächter schließen das Fenster jetzt.
- Die eigentliche Zeit geht in **Suchen und Laufen**. In den FARM-Sekunden läuft er zu 67 % einen Weg ab und
  hat zu 20 % ein Abbauziel. In 8 % hat er keinen Weg, in 4 % hat er einen Weg, steht aber.

## 2. Ertrag nach Gelände und nach Zeit (aus den Logs)

### 2.1 Ertrag nach Luftanteil am Ort

Ein Ort ist die Zeit zwischen zwei /rtp. Den Luftanteil liefert die Gelände-Stichprobe um den Spieler.

| Luft am Ort | Orte | Zeit | Debris | Debris/h |
|---|---|---|---|---|
| 0–19 % | 45 | 14,3 h | 434 | 30,5 |
| 20–39 % | 92 | 25,1 h | 943 | **37,5** |
| 40–59 % | 24 | 3,1 h | 52 | 16,5 |
| 60–79 % | 8 | 2,7 h | 9 | **3,4** |

- Der Bot war fast nur in dichtem Gestein unterwegs: 75 % der Stichproben zeigen unter 40 % Luft. In
  Gegenden mit 50 % Luft und mehr war er kaum, und **dort brachte er sehr wenig**.
- Offen ist, warum. Zwei Erklärungen passen zu den Daten. Die Logs können sie noch nicht trennen (→ D2):
  1. Gesprengte Gegenden sind schon abgeerntet. Wer mit Betten/TNT sprengt, hat das freigelegte Debris
     meist selbst mitgenommen.
  2. Der Bot kann offene Gegenden schlecht absuchen. Er sieht Debris nur bis 10 Blöcke (B1). Seine Suche bewertet
     nur festes Gestein, nicht Wände an Luft (B3). Und der Finder schickt ihn aus offenen Gegenden weg (B2).

### 2.2 Ertrag nach Zeit seit dem letzten Debris

| Zeit seit dem letzten Debris | Zeit insgesamt | Debris | Debris/h |
|---|---|---|---|
| 0–2 min | 24,5 h | 1 095 | 44,7 |
| 2–5 min | 11,2 h | 266 | 23,8 |
| 5–10 min | 3,9 h | 78 | 19,8 |
| 10–20 min | 2,4 h | 12 | 5,0 |
| 20–40 min | 2,6 h | 1 | 0,4 |
| über 40 min | 3,5 h | 0 | 0,0 |

**Korrektur aus Schritt 2:** Das sind **keine leer gesuchten Gegenden, sondern Hänger.** Nach 10 Minuten
ohne Debris deckt er kaum noch neues Gestein auf: 111 statt normal 650–790 Blöcke/min, nach 20 Minuten 12/min,
danach 0. Er baut dann auch fast nichts mehr ab. Insgesamt gibt es 38 Strecken von mindestens 3 Minuten ohne
Fortschritt, zusammen **9,0 h (19 % der Laufzeit)**:

| Ursache | Zeit | Stand |
|---|---|---|
| Pendeln auf Seelensand | 3,4 h | behoben in 709d852 (noch nicht installiert) |
| Wartet auf ein fremdes Fenster | 2,0 h | behoben in 709d852 |
| **Steht unter der Tunnelhöhe (Y11–14), plant und verwirft jeden Tick** | 2,2 h | **offen (A16)** |
| Läuft einen Weg ab, ohne voranzukommen | 1,3 h | offen, vermutlich Seelensand-Verwandter |

Der Fortschritts-Wächter (233a89b, 3 min, Radius 4) lief bei diesen Aufnahmen noch nicht.

### 2.3 Ertrag nach Zeit seit der Ankunft

Die ersten 2 Minuten nach einem /rtp bringen nur 16,8 Debris/h, die Minuten 2–40 dagegen 33–40/h. In dieser
Anlaufzeit sucht er einen Finder-Kasten, wartet auf die Umfrage und gräbt sich zum Kasten.

### 2.4 Weitere Zahlen

- Abgebaut wurden 245 219 Blöcke für 1 412 Debris, also ~170 Blöcke je Debris. 31 % davon gingen per
  3×3-Fläche weg.
- Ein Block braucht im Median 1 Tick Abbau und 2 Ticks Zielen. Der Abbau selbst ist schnell.
- Server-Rücksetzungen: ~8 500-mal "Block nicht abgebaut (Versuch N)" und 3 800-mal "von hier nicht zu
  treffen" in 2 Tagen.
- Gründe für einen Ortswechsel (171 /rtp aus FARM):

  | Grund | Anzahl |
  |---|---|
  | "Tunnel kommt nicht weiter" | 52 |
  | "Nur wenige Finder-Kästen" | 46 |
  | "Block wird nicht abgebaut / geschützt" | 42 |
  | "Komme nicht auf Höhe" | 14 |
  | Lava | 13 |
  | Spieler in der Nähe | 13 |
  | Spawn | 8 |

---

## 3. Wie der Bot heute sucht (Kurzfassung)

1. **Nach /rtp** schaut er sich 2–8 s um. Liegt im Umkreis von 48 Blöcken **kein Finder-Kasten**, folgt sofort
   ein neues /rtp. Ein Finder-Kasten ist ein mindestens 10×10 Blöcke großes Feld, das auf Y13–20 **komplett
   fest** ist, ohne eine einzige Luft- oder Lavazelle ✔ (`AncientSpotFinder.java:157, 237`).
2. Er **gräbt sich zum nächsten Kasten** (`AncientFinderApproach`). Im Kasten zieht er dann **Streifen-Tunnel**
   im Abstand 5 und mit 20 Blöcken Länge (`tunnelStep`, `goToFrontier` in `DebrisTunnel.java:846–1145`).
3. Er sucht alle 6 Ticks **Debris im Umkreis von 10 Blöcken** ✔ (`MAX_ORE_RADIUS = 10`,
   `DebrisTunnel.java:70`). Gezählt wird nur Debris, das an Luft grenzt (die Anti-Xray-Regel). Dieses Debris
   plant er per A* an und baut es ab, dann sammelt er den Drop ein.
4. Ist in 40 Blöcken nichts Neues mehr zu graben, oder geht es nicht weiter, folgt **/rtp**.

**Toter Code:** Rund 1 000 Zeilen Planer werden nur in Tests benutzt, nie im Spiel. Das sind
`AncientExcavationPlanner`, `AncientRoutePlanner`, `AncientMiningFootprint`, `AncientAccessProgress`,
`AncientDescentProgress`, `AncientLavaEscape` und Teile von `AncientRockSearch` und `AncientMiningPlan`. Die
Tests sichern also Logik ab, die nicht läuft. Der Pfad, der wirklich läuft (`tunnelStep`, `goToFrontier`,
`scanDebris`, `planToDebris`), hat **keinen einzigen Test**, weil er fest an `mc.world` hängt.

---

## 4. Problemliste

### A – Hänger und Schleifen (Ziel: null)

| # | Problem | Wo | Wie lange | Fängt es jemand? | Stufe |
|---|---|---|---|---|---|
| A1 | **Pendeln zwischen zwei Feldern.** Der Steh-Wächter setzt sich zurück, sobald sich das Fußfeld ändert. Wechselt er A↔B (Weg verworfen, Neuplanung in Gegenrichtung, zwei Streifenrichtungen gleich gut, Zellkante), zählt nichts hoch. | `DebrisTunnel.java:369–371` | unbegrenzt | Der Fortschritts-Wächter (Radius 4, 3 min) nur, wenn das Pendeln innerhalb von 4 Blöcken bleibt. Größere Kreise fängt niemand. | hoch |
| A2 | **Kein Wächter für "kommt nicht voran".** Er misst nur Position, nicht Fortschritt (neue Felder, neue Blöcke, Debris). Läuft er in einem Krater zwischen zwei 10 Blöcke entfernten Stellen hin und her, merkt das keiner. | Farmer `progressWatchdog`, DebrisTunnel | unbegrenzt | nein | hoch |
| A3 | **Inventar voll, keine Order offen:** Er steht still, bis die Order klappt, und beide Wächter sind genau in diesem Zustand abgeschaltet ✔. 15 Totem-Slots ✔ (`DEBRIS_TOTEMS`) machen das Inventar schneller voll. In den Logs nicht beobachtet. | `Farmer.java:1280, 1317, 1938–1948` | unbegrenzt | nein | hoch |
| A4 | **Kein Totem und kein Geld:** `waitForTotem` lässt ihn stehen. Die Wächter setzen zurück, er steht sofort wieder. | `Farmer.java:1986, 3664, 3781` | unbegrenzt | nur /rtp alle 3–6 min, ohne Wirkung | mittel |
| A5 | **Kein Werkzeug, Reparatur unmöglich** (keine XP-Freigabe, kein Platz): Er steht. | `Farmer.java:1989–1997` | unbegrenzt | wie A4 | mittel |
| A6 | **/rtp-Ablehnung "Inventar gespeichert/geladen" wird nicht erkannt** ✔ (das Wort fehlt im Code). Jeder Fehlversuch kostet 25 s. Die Meldung kam 303-mal. In den Logs dauerte /rtp trotzdem selten länger als 8 s, der Schaden ist also klein, aber vermeidbar. | `Farmer.java:821, 1542–1562` | 25 s je Versuch | Fehlerzähler | mittel |
| A7 | **SETTLE ohne Zeitgrenze:** Landet er nach /rtp in Lava oder fällt er, wartet SETTLE auf "am Boden". Die Lava-Flucht läuft dabei nicht. | `Farmer.java:1613–1620` | bis 90 s (Wächter) | Steh-Wächter | mittel |
| A8 | **Falscher "Spawn":** Wird `/spawn` abgelehnt (Kampf), gilt die aktuelle Stelle als Spawn. Danach sind Gefahrenprüfungen im Umkreis von 150 Blöcken aus. | `Farmer.java:1417` | bis zum nächsten /rtp | nein | mittel |
| A9 | **Heilen am Spawn ohne Essen:** Er steht bei HP<18, bis der Wächter eingreift. | `Farmer.java:1452–1461` | 90 s je Runde | Steh-Wächter | niedrig |
| A10 | **Essen wirkt nicht → EAT/FARM-Ping-Pong** (jede Runde 4 s) | `Farmer.java:1976, 3849` | bis 3 min | Fortschritts-Wächter | niedrig |
| A11 | **Shop-Abbruch durch Wächter ohne Pause** → der Shop startet sofort wieder. | `Farmer.java:1292, 1335` | Schleife 90 s | Fortschritts-Wächter | mittel |
| A12 | **Wegsuche kann den Spieltick sprengen.** Bis 12 000 Knoten ✔. Mit Totem plant er Stürze bis 40 Blöcke ✔ (`TOTEM_DROP`). In offener Luft wird jede Absturzprüfung lang. Mehrere Suchen pro Tick, für Drops ohne Limit. In den Logs blieben die Ticks unter 1 ms, im 70-%-Gelände ist das aber nicht gemessen. | `DebrisTunnel.java:74, 82, 745–764, 1437–1490` | Ruckler, keine Endlosschleife | – | mittel |
| A13 | **Server setzt Blöcke zurück → Abbau-Ping-Pong** zwischen zwei Blöcken, bis zu 5 Runden je Block. Bei ganzen Rücksetz-Zonen dauert das Minuten. | `DebrisTunnel.java:1653, 1716–1727` | Minuten | Fehlzähler, dann /rtp | mittel |
| A14 | **Weg wird bei jeder kleinen Abweichung verworfen** (schräg an einer Kante, geschubst). Danach folgt im selben Tick eine neue A*-Suche. | `DebrisTunnel.java:1514–1518` | Sekunden bis Minuten | Steh-Wächter, wenn er auf dem Feld bleibt | mittel |
| A16 | **Steht unter der Tunnelhöhe** (Y11–14 bei Tunnel Y15): kein Weg, steht 83 % der Zeit, abwechselnd ein Tick Tunnel-Schritt und ein Tick Weg verwerfen, alle 6 s "andere Richtung". Kopf und Tasten bewegen sich nicht. Die genaue Ursache ist aus den Logs nicht zu sehen. | `DebrisTunnel.java` `tunnelStep` (dy>0) / `followPath` | 2,2 h in den Logs, bis 28 min am Stück | Steh-Wächter setzt zurück, ohne Wirkung | **hoch** |
| A15 | **Brücke über Lücken:** Jeder Fehlschlag (z. B. Platzieren zurückgesetzt) kostet 5 s und sperrt die Stelle dauerhaft. | `DebrisTunnel.java:1200–1215` | 5 s je Stelle | – | niedrig |

### B – Debris, das sichtbar wäre, aber nicht geholt wird

| # | Problem | Wo | Stufe |
|---|---|---|---|
| B1 | **Sichtweite 10 Blöcke** ✔. Echte Blöcke liefert der Server bis 2 Chunks. Bei 50–70 % Luft liegen Kraterwände 15–30 Blöcke weit offen da, und er sieht sie nicht. | `DebrisTunnel.java:70, 410, 599` | hoch |
| B2 | **Der Finder verlangt komplett festes Gestein** ✔. Bei viel Luft gibt es keine Kästen, also folgt sofort /rtp (46-mal in den Logs). So meidet er genau die offenen Gegenden. Ob das gut oder schlecht ist, hängt von 2.1 ab. | `AncientSpotFinder.java:157, 237`, `DebrisTunnel.java:475–480` | hoch (Richtung offen) |
| B3 | **Die Suche bewertet nur festes Gestein in 2 Blöcken Abstand.** Luft zählt 0, und schon sichtbare Wände werden nicht abgezogen. Er gräbt durch Wände, die er schon sieht, und läuft Kraterränder nicht gezielt ab. | `DebrisTunnel.java:817–870` | hoch |
| B4 | ~~Kein Abbruch nach langer Zeit ohne Fund~~ → stellte sich als Hänger heraus, siehe 2.2 und A16 | – | – |
| B5 | **Sperrlisten ohne Ablaufzeit.** `avoid` (vorübergehend: Lava daneben, Kies), `fails`, `plans` (8) und `avoided` (8 → "geschützt" → /rtp) ✔ zählen nur hoch. Mit Server-Rücksetzungen zerschneiden sie den Weg-Graphen und erzwingen /rtp (42-mal "geschützt"). | `DebrisTunnel.java:98, 704–783, 1538, 1941–1978` | mittel |
| B6 | **Abbau von oben fehlt.** Debris an der Decke oder im Boden unter ihm hat weniger Standplätze. | `DebrisTunnel.java:685` | niedrig |
| B7 | **Andere /rtp-Auslöser warten nicht auf Drops.** Spieler in der Nähe, Totem-Druck und der Wächter lassen frisch gebrochenes Debris liegen. Nur beim Tunnel-Austritt wartet er. | `Farmer.java:1042, 1346, 2166` | niedrig |
| B8 | **Anlaufzeit nach /rtp** (2.3: halber Ertrag in den ersten 2 min) | Finder-Umfrage + Zugang | mittel |

### C – Zeitfresser (klein, aber sicher)

| # | Problem | Stufe |
|---|---|---|
| C1 | **Order schon ab 10 Debris** ✔ (`sell-debris-at` = 10). Ist keine Order offen, versucht er es alle 5 s neu. Besser wäre eine Pause von 1–2 min, und weitersammeln. | mittel |
| C2 | **15 Totems** belegen 15 Slots. Der Nachkauf beginnt schon bei 6. | niedrig |
| C3 | **Wartezeit nach jedem 3×3-Abbau** (`area_settle`, 0,7 h) | niedrig |

### D – Diagnose und Tests (Voraussetzung für Schritt 4/5)

| # | Problem | Stufe |
|---|---|---|
| D1 | **Diagnose endet nach 32 MiB** ✔ (~1,4 h). Danach wird nichts mehr aufgezeichnet, gerade die späten Stunden mit Hängern fehlen. Lösung: neue Datei statt Ende, weniger `motion`-Zeilen. | hoch |
| D2 | **Es fehlen Ereignisse:** warum ein Debris-Ziel aufgegeben wurde (Grund, Block an der Stelle), `unstick`, Lava-Flucht, Brücke, die Finder-Entscheidung (Anzahl Kästen) und **wie viel sichtbares Debris es im Umkreis von 32 Blöcken gab**. Das Letzte ist nötig, um die Frage aus 2.1 zu klären. | hoch |
| D3 | **Der echte Suchpfad ist nicht testbar.** Er braucht eine Welt-Schnittstelle (Block an Position, Spieler bewegen, Server setzt zurück), damit Szenarien offline laufen. JUnit 5 und die Minecraft-Klassen sind schon im Test-Classpath. | hoch |
| D4 | **~1 000 Zeilen toter Code** mit Tests. Entweder löschen oder anbinden (z. B. `AncientCoverage.visibleFrom` für B3). | niedrig |

---

## 5. Entscheidungen des Besitzers (2026-12-11)

1. **Kraterfelder sind abgeerntet.** Wer sprengt, nimmt das freigelegte Debris mit. Damit erklärt sich 2.1.
   Offene Gegenden soll der Bot also meiden, die Grundrichtung "dichtes Gestein suchen" stimmt. B1 und B3
   werden dadurch kleiner, B2 dreht sich um: Bei im Mittel 50 % Luft ist dichtes Gestein knapp. Der Bot muss es
   **schneller finden** (Anlaufzeit B8) und darf es **nicht vorschnell verlassen**. Gleichzeitig muss er erkennen,
   wann es erschöpft ist (B4).
2. **Order bleibt bei 10 Debris.** Es wird nur das Neu-Versuchen ohne offene Order seltener (C1).

## 6. Vorschlag für Schritt 2

Schritt 2 erarbeitet zu jedem Punkt Lösungswege mit Vor- und Nachteilen. Zuerst die Punkte, die am meisten
bringen:
1. **A16, A1/A2** Hänger: ein Arbeits-Wächter (neues Gestein, Debris) plus die Ursache von A16 finden
3. **A3–A5, A11** alle Steh-Zustände ohne Ausweg beenden
4. **B2/B8/B5** dichtes Gestein schneller finden und halten (Finder-Regel, Anlaufzeit, Sperrlisten mit Ablaufzeit)
5. **D1–D3** Diagnose verlängern und Szenario-Simulator als Grundlage für Schritt 4
