# Ancient Farmer – Schritt 2: Probleme und Lösungswege

Stand 2026-12-11. Bezieht sich auf die Problemnummern in `01-analyse.md` (A = Hänger, B = Ertrag, C = Zeitfresser,
D = Diagnose/Tests).

**Was Schritt 2 neu ergeben hat:** Die "8,4 h ohne Debris" aus Schritt 1 waren keine abgeernteten Gegenden,
sondern Hänger. 9,0 h (19 % der Laufzeit) stand der Bot in 38 Strecken von mindestens 3 Minuten praktisch still:
- 5,4 h davon sind mit 709d852 (Seelensand, fremdes Fenster) schon behoben, aber noch nicht installiert.
- 3,5 h sind offen.

Der **größte Hebel bleibt also "nie hängen"**, nicht die Suchstrategie.

Grundsätze für alle Lösungen:
1. **Jedes Warten hat eine Frist und einen Ausweg.** Kein Zustand darf allein auf "irgendwann ändert sich
   etwas" setzen.
2. **Ein Wächter misst Arbeit, nicht Position.** Neues Gestein, abgebaute Blöcke, Debris: wer das nicht
   liefert, hängt, egal wie viel er sich bewegt.
3. **Sperren laufen ab.** Was wegen eines vorübergehenden Grundes gemieden wird (Server-Rücksetzung, Lava
   daneben, kein Weg), bekommt eine Ablaufzeit.
4. **Jede Entscheidung, die Debris kostet oder ihn bremst, wird mit Grund aufgezeichnet**, damit Schritt 5
   jeden Verlust zuordnen kann.

---

## L1 – Arbeits-Wächter (A1, A2, A16 und alle unbekannten Hänger)

**Problem:** Die vorhandenen Wächter messen die Position:
- Der Steh-Wächter greift nach 6 s auf demselben Feld.
- Der Watchdog greift nach 90 s ohne jede Änderung.
- Der Fortschritts-Wächter greift nach 3 min innerhalb von 4 Blöcken.

Pendeln, Kreisen und "Plan/Verwerf-Schleifen" schlüpfen durch.

**Optionen:**

| | Wie | Vorteil | Nachteil |
|---|---|---|---|
| a | Positions-Wächter verschärfen (größerer Radius, kürzere Zeit) | klein | trifft weiter nur einen Teil, Fehlalarme beim langen Gang |
| **b** | **Arbeit messen:** neues Gestein + Debris über ein gleitendes Fenster | fängt **jede** Art Hänger, auch unbekannte | braucht Ausnahmen für Phasen ohne Graben |
| c | Pro Ziel eigene Fristen (Weg, Abbau, Brücke) | genau | lückenhaft, viele Stellen |

**Empfehlung: b, dazu die vorhandenen Wächter als Rückfall.** An den Logs geeicht:

| Fenster | Grenze | Alarme in 46,6 h | davon kam er von selbst wieder in Gang |
|---|---|---|---|
| 60 s | < 100 neues Gestein, 0 Debris | 213 | 19 % |
| **120 s** | **< 100 neues Gestein, 0 Debris** | **122** | **6 %** |
| 180 s | < 100 neues Gestein, 0 Debris | 92 | 5 % |

So arbeitet der Wächter:
- **Er zählt nur in FARM**, wenn der Bot nicht gerade abbaut, Drops holt, aus Lava schwimmt, auf wartendes
  Debris wartet oder die Finder-Umfrage macht.
- **Stufe 1, nach 120 s ohne Arbeit:** Er verwirft den örtlichen Plan (Weg, Ziel, Streifen) und zeichnet ein
  `work_stall`-Ereignis mit dem ganzen Zustand auf.
- **Stufe 2, nach weiteren 60 s ohne Arbeit:** /rtp, Ursache `work_stall`.

Ein Hänger kostet damit höchstens ~3 min statt bis zu 28 min. Von den offenen 3,5 h bleiben grob 0,5 h übrig.
Bei ~35 Debris/h sind das etwa +100 Debris pro 46 h, zusätzlich zu den +190 aus 709d852.

**Prüfung (Schritt 4):** Szenarien "Pendeln", "Plan/Verwerf-Schleife", "Grube unter Tunnelhöhe". Der Wächter
muss in ≤ 3 min auslösen und darf im Normalbetrieb höchstens alle paar Stunden auslösen.

## L2 – Ursache "steht unter der Tunnelhöhe" (A16)

**Befund:** Der Bot steht auf Y11–14 bei Tunnel Y15. Er wechselt jeden Tick: Tunnel-Schritt plant einen Weg →
der nächste Tick verwirft ihn → Tunnel-Schritt plant wieder. Kopf und Tasten bewegen sich nicht. Alle 6 s greift
`unstick`, ohne Wirkung. Der Watchdog setzt alle 90 s alles zurück und löscht dabei die Erinnerung ("schon
versucht"). Darum endet es nie im "Tunnel kommt nicht weiter".

Wahrscheinliche Ursache: **Bergauf gibt es keinen eigenen Wegplaner.**
- Nach unten gibt es `planDown`, eine A*-Suche zur Tunnelhöhe.
- Nach oben gibt es nur die örtliche Treppe in `tunnelStep`. `edge()` (Planung) und `followPath()`
  (Ausführung) prüfen einen Treppenschritt unterschiedlich: Kopffreiheit, Stand auf einem Teilblock,
  Reichweite.

| | Wie | Vorteil | Nachteil |
|---|---|---|---|
| **a** | **`planUp` wie `planDown`:** A* zu einem Feld auf Tunnelhöhe, auch bergauf | gleicher, erprobter Weg wie nach unten | Rechenzeit (siehe L5) |
| **b** | **Gleiche Prüfung beim Planen und Ausführen:** `followPath` nennt einen Grund, wenn es verwirft. Verwirft es denselben ersten Schritt zweimal, wird er gesperrt. | schließt die ganze Klasse "plant, was es nicht ausführt" | reine Absicherung |
| c | Nur Wächter (L1) | kein Eingriff | Ursache bleibt, kostet je Mal 3 min |

**Empfehlung: a + b.** Dazu wird die Situation im Simulator nachgebaut (Grube 1–4 tiefer als die Tunnelhöhe,
mit Seelensand, Stufen, Kies an der Wand). Erst wenn der Nachbau den Fehler zeigt **und** der Fix ihn behebt, gilt
er als gelöst.

## L3 – Zustände, in denen er für immer steht (A3, A4, A5, A9, A11)

| # | Lage | Empfehlung |
|---|---|---|
| A3 | Inventar voll, keine Order offen | **Zum /spawn und dort alle 60 s die Order versuchen.** Der Spawn ist sicher, Debris kann nicht verloren gehen. Den Wartezustand am Spawn gibt es schon (`waitAtSpawn`). Vorher wird Müll weggeworfen, damit "voll" wirklich voll heißt. |
| A4 | Kein Totem, kein Geld | Erst Debris verkaufen, dann kaufen. Geht beides nicht: **Modul hält mit klarer Meldung an.** Ohne Totem im Nether zu graben riskiert Tod und Inventar. |
| A5 | Kein Werkzeug, keine Reparatur möglich | 3 Versuche, dann **Halt mit Meldung** (was fehlt: XP-Freigabe, Platz, Geld) |
| A9 | Am Spawn HP < 18, kein Essen | Essen kaufen. Geht das nicht, nach 60 s trotzdem weiter. |
| A11 | Watchdog bricht den Shop ab | Sperrzeit wie nach einem Fehlkauf setzen |

Ein **gewollter Halt mit Meldung ist kein Hänger**: Der Nutzer sieht sofort, was fehlt. Ein stilles Stehen im
Nether sieht er nicht.

## L4 – /rtp, Ankunft, Spawn (A6, A7, A8)

- **A6:** Die Meldung "Inventar gerade gespeichert oder geladen" wird erkannt (303-mal in den Logs). Neuer
  Versuch nach 3 s, ohne 25 s Wartezeit. Das Menü-Timeout, wenn weder Menü noch Antwort kommt, sinkt von 5 s auf
  2 s.
- **A7:** SETTLE bekommt eine Frist von 5 s. Danach geht es in FARM, und dort läuft auch die Lava-Flucht.
- **A8:** Nach `/spawn` wird geprüft, ob er wirklich teleportiert wurde. Sonst kommt ein neuer Versuch, und die
  Stelle gilt nicht als Spawn.

Alle drei sind klein und haben wenig Risiko.

## L5 – Wegsuche und Weg-Folgen (A12, A14, A15)

| Punkt | Empfehlung | Warum |
|---|---|---|
| A12 Rechenzeit | **Ein Rechenbudget pro Tick** (z. B. 8 ms für alle Wegsuchen zusammen) statt "2 Routen je 12 000 Knoten", dazu ein Limit für Drop-Routen. Sprünge plant er nur bis 12 Blöcke statt bis 40. | In offenen Kratern kann eine einzige Suche den Tick sprengen. 40-Block-Stürze kosten Totems. |
| A14 Weg verwerfen | **Kleine Abweichung (diagonal daneben, ±1 Höhe) zurücksteuern** statt neu planen | Neu planen ist eine teure Suche und oft ein Richtungswechsel |
| A15 Brücke | Fehlschlag sperrt die Stelle nur 2 min, nicht für immer | siehe L6 |

**Prüfung:** Szenario "70 % Luft, Kraterfeld". Gemessen wird die längste Tickzeit. Ziel: unter 20 ms, auch im
schlechtesten Fall.

## L6 – Server setzt Blöcke zurück, Sperrlisten (A13, B5)

Heute zählen `avoid`, `fails`, `plans` und der "geschützt"-Zähler nur hoch und gelten bis zum nächsten /rtp. 42
von 171 Ortswechseln liefen über "geschützt".

Empfehlung:
- **Sperren mit Grund und Ablaufzeit:**
  - endgültig: Bedrock, Obsidian, Behälter
  - 2 min: Lava daneben, Kies darüber, Brücke gescheitert
  - 5 min: Server setzt zurück, kein Weg
- **"Geschützt" heißt künftig: mindestens 8 Rücksetzungen in den letzten 3 min, auf mindestens 4 verschiedene
  Blöcke.** Heute reichen 8 insgesamt. Echte Schutzzonen erkennt er weiter schnell, vereinzelte Rücksetzungen
  über eine halbe Stunde nicht mehr.
- **Abbau-Ping-Pong (A13):** Wechselt er zweimal zwischen denselben zwei Blöcken, wird der davorliegende zuerst
  fertig abgebaut.

**Prüfung:** Szenario "Server setzt 20 % der Blöcke zurück" und "Schutzzone". Erwartet: In der Schutzzone folgt
/rtp innerhalb von 1 min. Außerhalb davon kein "geschützt"-/rtp.

## L7 – Ertrag: dichtes Gestein schneller finden und halten (B2, B3, B8)

Vorgabe des Besitzers: **Gesprengte Gegenden sind abgeerntet**, gesucht wird dichtes Gestein.

**B2 – Finder-Kästen.** Ein Kasten muss heute 10×10×5 Blöcke groß sein, **komplett** fest ohne eine Luft- oder
Lavazelle, **innerhalb eines Chunks** (der Finder rechnet je Chunk). Bei im Mittel 50 % Luft gibt es solche
Kästen selten. Die Folge sind 46 Ortswechsel "zu wenige Kästen" und eine Anlaufzeit mit halbem Ertrag.

| | Wie | Vorteil | Nachteil |
|---|---|---|---|
| a | Wie heute | – | findet in gesprengtem Nether wenig |
| **b** | **"Fast fest":** Kasten gilt bei ≥ 90 % festem Gestein (Löcher ≤ 10 %), auch über Chunk-Grenzen | mehr gute Stellen, schneller | etwas mehr Graben durch kleine Hohlräume |
| c | Statt Kästen eine **Dichtekarte**: fester Anteil je 8×8-Feld auf Y13–17, Bot zieht zum dichtesten erreichbaren Feld | am flexibelsten | größter Umbau |

**Empfehlung: b.** Im Simulator wird b gegen a gemessen, auf Gelände mit 10 %, 50 % und 70 % Luft. Bringt b nicht
mindestens 15 % mehr Debris/h, bleibt es bei a. c nur, wenn auch b nicht reicht.

**B3 – Was als "neues Gestein" zählt.** Die Streifensuche zählt jeden festen Block im Abstand 2 als Gewinn, auch
Wände, die schon an fremde Gänge oder Krater grenzen. Nach der Vorgabe des Besitzers ist dort schon geerntet.
**Empfehlung:** Ein Block zählt nur, wenn er **nicht schon an Luft grenzt, die der Bot nicht selbst gegraben
hat**. Die Prüfung dafür gibt es schon (`AncientCoverage`). Die Streifen laufen dann von selbst weg von fremden
Gängen hinein ins Unberührte.

**B8 – Anlaufzeit nach /rtp.** Die Umfrage wartet 2–8 s. Sobald genug Kästen sichtbar sind, geht es sofort weiter.
Die 8 s gelten nur, wenn noch nichts da ist.

**B1 – Sichtweite 10.** Bleibt, weil offene Wände abgeerntet sind.

**B6 / B7** (Abbau von oben, Drops vor Spieler-/rtp aufheben) sind klein und kommen mit L6/L9.

## L8 – Kleine Zeitfresser (C1–C3)

- **C1:** Die Order bleibt bei 10. **Ohne offene Order wartet er 2 min bis zum nächsten Versuch statt 5 s**, und
  er sammelt weiter.
- **C2:** Die 15 Totems bleiben. Der Nachkauf beginnt künftig erst bei 4 statt bei 6.
- **C3:** Die Wartezeit nach dem 3×3-Abbau (50–200 ms) bleibt. Sie verhindert, dass er in nicht bestätigte Löcher
  läuft.

## L9 – Diagnose (D1, D2)

- **D1:** Ist eine Datei voll, beginnt eine neue (Teil 2, 3, …) statt Schluss. `motion` wird nur alle 10 statt
  alle 4 Ticks geschrieben, außer bei Hängern und Stürzen. Dann reicht eine Datei ~3,5 h statt 1,4 h.
- **D2:** Diese Ereignisse kommen neu dazu:

  | Ereignis | Inhalt |
  |---|---|
  | `path_dropped` | Grund, erster Schritt, Block |
  | `target_dropped` | Debris, Grund, Fehlversuche, Block an der Stelle |
  | `unstick` | |
  | `finder_decision` | Kästen in der Nähe, Entscheidung |
  | `work_stall` | |
  | `lava_escape` | Beginn und Ende |
  | `bridge_failed` | |

  Dazu kommt im `sample` das Feld `screen` (offenes Fenster).

So lässt sich in Schritt 5 jeder Verlust einem Grund zuordnen, ohne zu raten.

## L10 – Simulator für Szenario-Tests (D3) – die Grundlage für Schritt 4

Der Teil, der wirklich läuft (`tunnelStep`, `planToDebris`, `route`, `followPath`), ist heute nicht testbar, weil
er direkt `mc.world` und `mc.player` liest.

| | Wie | Vorteil | Nachteil |
|---|---|---|---|
| a | Komplette Minecraft-Welt im Test (Bootstrap, Fake-Client) | testet alles | sehr aufwendig, brüchig, langsam |
| **b** | **Entscheidung von Ausführung trennen.** DebrisTunnel liest die Welt über eine kleine Schnittstelle (Blockart an Position, geladen?, Spieler-Feld, am Boden?). Der Simulator setzt die Aktionen vereinfacht um: Laufen = Feld wechseln nach N Ticks, Abbauen = Block weg nach M Ticks, optional vom Server zurückgesetzt. | testet Strategie, Schleifen, Wächter und Ertrag schnell (eine simulierte Stunde in Sekunden) | Lenken und Physik (Seelensand-Höhe, Rutschen) bleiben Spieltests |
| c | Nur einzelne Hilfsfunktionen testen | wenig Umbau | findet keine Schleifen |

**Empfehlung: b.** In der Spielversion ändert sich dabei nichts am Verhalten, nur der Zugriffsweg. Das prüfe ich
mit einem Vorher-Nachher-Vergleich derselben Entscheidungen.

**Szenarien für Schritt 4** (jeweils eine simulierte Stunde, mehrere Zufallswelten):
1. Dichtes Gestein, 10 % Luft
2. Kraterfeld, 50 % Luft (Mittelwert laut Besitzer)
3. Kraterfeld, 70 % Luft
4. Gemischt: dichte Inseln zwischen Kratern
5. Lavasee auf Tunnelhöhe, Lavafälle
6. Seelensand-Tal mit Stufen und Teilblöcken
7. Grube und Klippen 1–6 Blöcke unter/über der Tunnelhöhe (A16)
8. Server setzt 20 % der Blöcke zurück, dazu eine Schutzzone
9. Falsches Magma im Gestein (Anti-Xray)
10. Debris an schwierigen Stellen: neben Lava, an der Decke, unter dem Fuß, hinter Kies

Gemessen werden:
- Debris pro Stunde
- Anteil des erreichbaren sichtbaren Debris, das er geholt hat (Ziel 100 %, außer neben Lava)
- längste Zeit ohne Arbeit (Ziel < 3 min)
- Anzahl /rtp und Gründe
- längster Tick

Die Spielteile (Zustandsmaschine, Order, Shop, /rtp) werden über ihre Fristen und Auswege getestet, also L3/L4
als Einzeltests.

---

## Reihenfolge für Schritt 3

| Paket | Inhalt | Warum zuerst |
|---|---|---|
| 1 | **L9 Diagnose** + **L1 Arbeits-Wächter** | Sicherheitsnetz gegen jeden Hänger, und jede weitere Änderung ist messbar |
| 2 | **L10 Simulator** (Umbau auf die Schnittstelle, Vorher-Nachher-Vergleich) | Grundlage, um alles Weitere zu prüfen |
| 3 | **L2** (bergauf) + **L5** (Rechenbudget, Abweichung) + **L6** (Sperren mit Ablaufzeit) | die Hänger- und Schleifen-Ursachen, im Simulator nachweisbar |
| 4 | **L3 (Fristen statt Abläufe, siehe Entscheidungen) + L4** (/rtp, Spawn) | klein, Einzeltests |
| 5 | **L7** (Finder "fast fest", Gewinn ohne fremde Wände, Anlaufzeit) + **L8** | Ertrag, im Simulator gegen den alten Stand gemessen |

Nach jedem Paket: bauen, alle Tests, Commit. Installiert wird erst nach deiner Freigabe.

## Entscheidungen des Besitzers (2026-12-11)

1. **Es gibt immer Orders.** A3 entsteht also nur, wenn die Order technisch scheitert, etwa wenn das Menü nicht
   aufgeht. Darum kein Spawn-Warten. Es bleibt nur eine Frist: Ist das Inventar länger als 3 min voll, gilt die
   Wächter-Ausnahme nicht mehr. Dann kommt ein neuer Order-Versuch nach frischem /rtp.
2. **Geld und Reparatur sind immer da.** A4/A5 werden auf eine einfache Notbremse reduziert: Steht er 5 min
   wegen fehlendem Totem oder Werkzeug, hält das Modul mit einer Meldung an. Statt eines eigenen Ablaufs fürs
   Kaufen.
3. **Simulator-Umbau (L10): ja.**
