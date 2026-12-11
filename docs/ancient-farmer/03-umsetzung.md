# Ancient Farmer – Schritt 3: Umsetzung

Stand 2026-12-11. Gemessen wird im Simulator (`./gradlew simTest`, 10 Szenarien × 3 Welten × 60 min), Vergleich
gegen den Stand vor der Umsetzung (`sim/vorher-8c66697.txt`).

## Umgesetzt

### Tunnel (`DebrisTunnel.java`)

| Punkt | Was | Warum |
|---|---|---|
| L2a | **`planUp`**: Steht er unter der Tunnelhöhe (Krater, Grube), plant er per A* einen Weg hinauf (wie `planDown` nach unten), Weg höchstens 24 Felder, neuer Versuch frühestens nach 3 s | A16: aufwärts gab es nur die örtliche Treppe |
| L2b | **Schritt-Sperre**: Wird derselbe erste Schritt eines Weges innerhalb 60 s zweimal verworfen, ist dieses Feld 2 min gesperrt (Ereignis `step_blocked`) | Pendeln zwischen denselben zwei Plänen |
| L5 | Totem-Wurf beim Abbau: 40 → 12 Ticks | weniger Stillstand nach jedem Totem |
| L6 | **Sperren laufen ab**: verworfene Felder/Debris gelten 2 min statt für immer (es gab bisher eine feste Obergrenze) | alte Sperren blockierten später gute Wege |
| L6 | **Rücksetz-Wächter** (`AncientResetWatch`): ≥ 8 Rücksetzungen in 3 min, auf ≥ 4 verschiedenen Blöcken und mindestens die Hälfte aller Abbauten → "Server lässt hier nichts abbauen" → /rtp | geschützte Gebiete; ein einzelner störrischer Block löst nicht aus |
| A14 | Schräg neben dem Weg: über das freie Eckfeld zurück, statt neu zu planen | unnötige Neuplanungen |
| – | **Brücke auf Seelensand** (im Simulator gefunden): "gefallen" galt bei Füßen unter Stützblock + 0,9. Auf Seelensand (0,875) war das sofort wahr → bis zu 2184 Fehlversuche/h | jetzt: unter der echten Oberkante − 0,2 |
| – | **Standhöhe auf Seelensand** (im Simulator gefunden): Ragt er über die Kante und steht auf dem Seelensand daneben, hielt er sich für einen Block zu tief → falscher Weg hinauf und eine Brücke, die Minecraft nicht setzen lässt (Körper im Feld). Jetzt eine Lage höher; von Seelensand aus wird nur gebrückt, wenn unter dem Feld fester Boden liegt; ragt der Körper ins Feld, tritt er geduckt zurück | bis 2 min Hänger je Krater |
| – | **Frontier-Gedächtnis**: Ein Ring ohne Weg wird 60 s nicht wieder gesucht | jede Suche bis 300 ms, ~1000-mal/h dieselben |
| D | Diagnose `route_slow` (Suche ≥ 15 ms: wofür, Knoten, gefunden) | Rechenzeit zuordnen |

### Farmer (`Farmer.java`)

| Punkt | Was |
|---|---|
| A3 | Inventar 3 min voll (Order klappt technisch nicht) → /rtp, dort neuer Order-Versuch |
| A4/A5 | Notbremse: 5 min ohne Totem bzw. brauchbares Werkzeug/Spitzhacke → Farmer hält mit Meldung an. Einzelne Ticks ohne Meldung (Wächter, Shop) setzen die Uhr nicht zurück, erst 15 s |
| A6 | /rtp-Antwort "Inventar gerade gespeichert oder geladen" wird erkannt → nach 3 s neu (statt 25 s Fehlversuch); Menü-Timeout 5 s → 2 s |
| A7 | Ankunft nach /rtp höchstens 5 s (in Lava sofort weiter → Lava-Flucht) |
| A8 | /spawn ohne Teleport: bis zu 3 Versuche, dann /rtp; die Stelle gilt nie als Spawn |
| A9 | Heilen am Spawn höchstens 60 s |
| A11 | Bricht ein Wächter den Shop ab, 2 min Pause für diesen Einkauf |
| C1 | Keine Debris-Order offen: nächster Versuch nach 2 min (bei vollem Inventar weiter nach 5 s) |
| C2 | Totems werden erst unter 4 nachgekauft (vorher unter 7) |

### Finder (`AncientSpotSearch`, `AncientSpotFinder`, `AncientSpotTracker`)

- B2 "fast fest" ist eingebaut: 10×10×5-Kasten mit ≥ 90 % festem Gestein, nie Lava, dichteste zuerst, ohne
  Überlappung (Lava wird je Spalte mitgescannt, reservierte Spalten sind markiert). **Ob es im Spiel an ist, entscheidet
  die Messung** (Schalter `AncientSpotSearch.solidShare`, 1 = komplett fest wie bisher).

## Verworfen nach Messung

- **B3** (Gestein an fremder Luft zählt nicht als neu): Krater 50 %, 3 Welten: **6/h mit B3, 11/h ohne**, Rechenzeit
  je Tick 1,2 ms statt 0,1–0,2 ms. Bei 50 % Luft grenzt fast jedes Ziel an Luft; B3 entwertet sie und schickt ihn
  auf lange, oft unmögliche Wege.
- **B8** (Umfrage schneller beenden): Die Umfrage ist erst fertig, wenn alle 81 Chunks gescannt sind (≥ 41 Ticks);
  die 2-s-Untergrenze kostet nichts. Kein Umbau.

## Simulator

- Der Finder läuft jetzt auch im Simulator, mit denselben Klassen wie im Spiel (`SimSpotFinder`), Standard wie im
  Spiel (Umweg 64, mindestens 1 Kasten). `-Dsim.finder=off|1|0.9`.
- Mitschnitt beim ersten Stillstand ab 30 s: `-Dsim.trace=true` (Position, Blick, Tasten, Tunnel-Zustand je Tick).
- Lava-Stürze werden nach dem Weg gezählt, aus dem sie kamen (`lava_escape:von_<art>`).

## Messung B2 (2026-12-11, 10 Szenarien × 3 Welten × 60 min, Summe Debris/h)

| vorher | Finder fest | Finder fast fest (B2) | ohne Finder |
|---|---|---|---|
| 265 | **271** | 249 | 270 |

B2 verworfen (−6 % statt der geforderten +15 %); `solidShare` bleibt 1 (komplett fest wie bisher).

## Rechenspitzen (L5)

Höchstens eine Frontier-Wegsuche je Tick mit höchstens 6000 Knoten (vorher zwei Aufrufe mit je bis zu drei Suchen
à 12 000 Knoten). Längster Tick je Szenario **107–265 ms → 36–85 ms**, Summe Debris/h 271 → 269 (innerhalb der
Schwankung). Bericht: `sim/nachher-pakete3-5.txt`.

## Simulator: Lavafluss

Lava fließt wie im Nether (`SimWorld.flowTick`): je Feld 10 Ticks nach der Änderung nebenan, nach unten, sonst seitlich
bis Stufe 7. Vor dem Start läuft alle Lava neben offenen Feldern einmal aus (`settleLava`) – im echten Nether liegt
Lava nie still neben Luft; vorher floss sie erst los, wenn der Bot daneben grub, und täuschte Unfälle vor.
Tests `SimEnvTest.lavaFlowsIntoOpenedCellsLikeInTheNether`.

## Schritt 5: jedes Debris holen (2026-12-11)

Gemessen mit `-Dsim.missdump=true`: für jedes verpasste Debris Grund (letzter Abbruch), Lage (Lava, Kies, höher/tiefer)
und die 3×5×3-Umgebung; dazu verlorene Drops und jeder Lava-Kontakt mit Bot-Zustand; `-Dsim.traceAt=Tick` gibt
120 Ticks lang alles aus (Umgebung, Tasten, Zustand, Tätigkeit).

| Fund | Umbau |
|---|---|
| Debris neben/über Lava wurde nie abgebaut | `debrisDiggable`: abbauen, wenn Bausteine da sind; danach `sealTick`: schon auf eine Setzfläche im Loch zielen, Drop aufheben lassen (≤ 12 Ticks), Block hinein; geht das nicht, zurückweichen. Nur Stände, von denen aus das Zusetzen sicher geht (`canSealFrom`, Strahl durch das dann offene Loch). Lava nur darunter: sofort zusetzen (sonst schwimmt der Drop dort) |
| Debris unter Kies wurde nie abgebaut | abbauen, aber nie von direkt darunter |
| Debris schräg neben Luft galt als "verdeckt" | Der Server zeigt Erz bis 2 Schritte von offenen Feldern echt, auch schräg (Paper-Anti-Xray, Radius 2 als Raute): `AncientCoverage.revealedFrom` |
| Debris hängt nach Sprengungen frei in der Luft (häufigster Rest) | `reachStands`: auch Stände auf Abstand (bis 3 zur Seite, 4 darunter, in Reichweite, freie Sicht) – nur ohne Lava daran |
| Drops auf Lava wurden ignoriert | Netherit-Zeug schwimmt oben: vom Ufer aus aufheben |
| Stürze in Lava beim Gehen | abwärts nie springen/sprinten; neben Löchern mit Lava darunter oder > 4 tief schleichen (auch neben dem Zielfeld) |
| Hänger auf Seelensand (Paket 3): Vorprüfung erlaubte Brücke, der Schritt nicht → jeden Tick neu | eine gemeinsame Prüfung `canBridge`; gescheiterter Schritt fällt auf den nächsten Weg durch |
| Hänger am Blockrand (Mitte über dem Loch, Brücke scheitert 900×) | steht er 2 s still auf einer Kante: zurück auf die Mitte des tragenden Blocks |

Einzelfälle als Tests (`SimCasesTest`, je 3 min, muss abgebaut **und** aufgehoben sein): Lava dahinter, an der Decke,
unter dem Boden, Kies darüber, in der Wand, Lava darüber, Lava darunter, schwebend im Krater, schwebend hoch.

### Messung Schritt 5 (10 Szenarien × 3 Welten × 60 min, Simulator mit auslaufender Lava)

| | vor Schritt 5 (ca45764) | nach Schritt 5 |
|---|---|---|
| Debris/h (Summe der Szenarien) | 257 | **341 (+33 %)** |
| gesehenes Debris geholt | 80 % (196 von 971 verpasst) | **95 %** (53 von 1086) |
| Pausen ≥ 2 min | 2 | **0** |
| Lava-Kontakte je Welt (Krater/Inseln/Seelensand/Magma) | 14–27 | **0–1** |
| Unsticks Seelensand-Tal | 40 | 3 |
| längster Tick | 133–366 ms | 74–188 ms |

Pro Szenario Debris/h: dicht 76→113, Krater 50 % 10→14, Inseln 18→26, Lavasee 22→24, Seelensand 22→19,
Gruben 37→48, Server setzt zurück 16→20, falsches Magma 7→12, schwieriges Debris 49→64. Berichte:
`sim/vorher-schritt5.txt`, `sim/nachher-schritt5.txt`.

Pausen bis 120 s gibt es noch: dann läuft er durch schon abgesuchtes Gestein zu neuem (die Messung zählt nur neu
gesehenes Gestein als Arbeit) – kein Stillstand.

## Offen

- Debris, das frei in der Luft neben Lava hängt: bleibt bewusst liegen (Lava fließt beim Abbau herunter).
- Krater 70 %: dort liegt kein Debris (Sprengungen schon abgeerntet), er sucht per /rtp weiter (~180/h).
