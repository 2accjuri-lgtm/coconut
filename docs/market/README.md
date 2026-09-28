# Market Trader – Marktanalyse und Handel (HugoSMP)

Stand 2026-09-25: **Analyse und Probelauf (DRY RUN) fertig und getestet (85 Tests), echte
Menüs und Gebühren von HugoSMP aufgenommen und eingebaut. Echter Handel ist noch gesperrt**,
bis die letzten Punkte (Schild-Reihenfolge beim Order-Erstellen, Abholen, Abbrechen)
aufgenommen sind – siehe [GUI-Analyse](GUI-Analyse.md), Abschnitt 0.

## Benutzung

1. Modul **Market Trader** (Macros) einschalten, `balance` auf das eigene Guthaben setzen.
2. Auf dem Server `/ah` und `/orders` öffnen und durchblättern. Für die Verkaufserkennung im
   Auktionshaus nach **Niedrigster Preis** (oder Neueste) sortieren. Je länger und öfter
   beobachtet wird, desto belastbarer die Zahlen – unter 30 Minuten wird nie gehandelt.
3. Ergebnisse in `.minecraft/coconut/market/`:
   - `report.txt` – aktuelle Rangliste, jede Zeile begründet
   - `decisions.log` – jede Entscheidung mit Zeitstempel (`[OPPORTUNITY]`, `[REJECTED]`,
     `Would BUY …`, `Would SELL …`)
   - `history.tsv` – der gelernte Marktverlauf (übersteht Neustarts)
   - `active.tsv` – die laufenden Angebote und Orders der letzten Beobachtung; ohne sie hätte
     nach jedem Einschalten kein Item einen aktuellen Preis
   - `gui/` – Menü-Aufnahmen, wenn `record-gui` an ist
4. **Aktiver Scan** (Abschnitt „Scan“, Standard an): alle `scan-every` Minuten öffnet der Trader selbst
   `/ah`, stellt die Sortierung auf „Niedrigster Preis“ (danach `/ah` neu, damit sicher Seite 1 offen ist),
   blättert `auction-pages` Seiten, dann `/order` mit `order-pages` Seiten, und schließt. **Nur lesend** –
   nichts wird gekauft. Er startet nur, wenn kein Fenster offen ist, du nicht tippst, 5 s keine Taste
   gedrückt und 15 s keinen Schaden bekommen hast und kein Verkaufs-Makro läuft. Jede Taste, jeder
   Klick und jedes andere Fenster bricht ihn sofort ab (Menü wird geschlossen). Ohne Scan liest er nur
   mit, was du selbst öffnest. Solange er keine Gelegenheit findet, meldet er alle paar Minuten den Stand im Chat
   (wie viele Items, wie viele mit aktuellem Preis, häufigster Ablehnungsgrund).
5. ESC schaltet das Modul **nicht** aus, bricht aber wie jede Taste einen laufenden Scan ab – ganz ausschalten per GUI.
6. **Schneller Markt** (Limits): Preise gelten nur als aktuell, wenn das Item vor höchstens `max-price-age`
   Minuten (Standard 10) gesehen wurde – sonst wartet der Trader auf den nächsten Scan. Vergleichspreis und
   Trend kommen aus `price-history` Stunden (Standard 2), die Nachfrage weiter aus `lookback` (24 h). Ein
   Item muss `min-observed` Minuten (Standard 15) beobachtet sein. Scan standardmäßig alle 3 Minuten.
   Vor jedem echten Kauf wird der Preis später noch einmal frisch geprüft (Phase 11).

## Auktions-Flip (Modul `ah-flip`, seit 2026-09-28)

Eigenes Modul neben dem Market Trader, nach dem Vorbild des Corz-Reselling-Bots
(siehe [Corz-Vergleich](Corz-Vergleich.md)): feste Item-Liste, nur Auktionshaus.

**Einstellungen:** `items` (was gehandelt wird), `live` (aus = nur im Chat melden, Standard aus),
`min-profit` (Mindestgewinn in % nach Gebühr und Steuer, Standard 15), `max-price` (höchstens so
viel pro Angebot, Standard 1m), `budget` (höchstens so viel insgesamt, solange das Modul an ist,
Standard 5m), `pause` (Sekunden zwischen zwei Durchgängen, Standard 60).

**Ablauf je Item** (`market/mc/FlipRun`, Entscheidung in `market/FlipPlanner`):
1. `/ah <name>` – erst mit Leerzeichen („end crystal“), ohne Treffer mit der ID („end_crystal“).
2. Filter auf „Niedrigster Preis“ klicken (höchstens 4 Klicks).
3. Seite lesen: das billigste Angebot (Stückpreis) wird gekauft, wenn es mit Einstellen knapp
   (0,5 %) unter dem **nächstbilligen** mindestens `min-profit` bringt. Nötig sind mindestens
   2 weitere Angebote. Eigene, verzauberte und beschädigte Angebote zählen nicht.
4. Direkt vor dem Klick wird das Angebot noch einmal gelesen (Preis, Menge, Verkäufer gleich?).
5. Angebot anklicken → Bestätigungs-Menü → Knopf mit „Kauf…“/„Bestätig…“ klicken.
   **ANNAHME** – ein Kauf wurde noch nie aufgenommen. Kommt die Ware ohne Bestätigung, ist es auch recht.
6. Erst wenn die Ware im Inventar liegt, gilt der Kauf. Dann schließen, Stack in die Hand,
   `/ah sell <preis> <menge>` (**ANNAHME:** Preis gilt für das ganze Angebot; wäre er pro Stück,
   wäre das Angebot nur zu teuer, nie zu billig). Eingestellt ist es, wenn die Ware aus dem Inventar weg ist.

**Sicherheit:** läuft nur, wenn du 5 s nichts gedrückt, 15 s keinen Schaden bekommen hast, kein
Fenster offen ist und kein anderes Markt-Makro läuft. Jede Taste und jeder Klick bricht sofort ab.
Unbekanntes Menü, Ware kommt nicht an, Einstellen klappt nicht, höherer Preis in der
Bestätigung → das Modul **schaltet sich ab**, statt weiterzukaufen. War das Angebot beim Klick
schon weg, geht es mit dem nächsten Item weiter. Alles steht in `coconut/market/flip.log`.

**Gebühren:** 1 % Einstellgebühr vom Angebotspreis, Verkaufssteuer **gestaffelt** (1 % auf die
ersten $10,000, 2 % bis $1,000,000, 3 % darüber) – belegt durch eine Order-Lieferung
($1,760,000 → $42,700 Steuer = 2.43 %). `MarketConfig` rechnet die Steuer noch pauschal nach der
höchsten Stufe, also etwas zu vorsichtig.

**Getestet** (2026-09-28) gegen ein nachgebautes Auktionshaus im Einzelspieler (Suche, Filter,
Bestätigungs-Menü, `/ah sell`): Probelauf meldet nur; live 1 Endkristall (600k → 875,600) und
64 Bambus (6,400 → 9,552) gekauft und eingestellt; danach nichts mehr lohnend und eigene Angebote
ignoriert; Angebot beim Klick weg → weiter; fremdes Bestätigungs-Menü → abgeschaltet, nichts gekauft.

**Beim ersten echten Kauf** am besten beim Market Trader `record-gui` anschalten – dann steht der echte
Kaufablauf in `gui/ablauf.txt`, und die ANNAHME in Schritt 5 lässt sich bestätigen.

## Architektur

Reine Logik ohne Minecraft in `coconut.market` (vollständig unit-getestet), dünne
Spielanbindung in `coconut.market.mc` und im Modul.

| Baustein | Aufgabe |
|---|---|
| `MarketScanner` (mc) | liest offene Menüs, erst wenn der Inhalt steht; Countdown-Updates zählen nicht als neue Beobachtung |
| `ItemRecognizer` (mc) | Item-Schlüssel (ID + Trank/Buch-Variante), handelbar ja/nein |
| `GuiParser` | Angebote, Orders, Sortierung, Stack-Filter, Seitennummer aus Tooltip-Text |
| `MarketHistory` + `MarketStore` | Verlauf im Speicher und als Textdatei |
| `PriceAnalyzer` | günstigster/median/höchster relevanter Preis, Ausreißer raus, historischer Median, Trend |
| `DemandAnalyzer` | Verkaufserkennung, Verkaufs- und Lieferrate, Nachfrage-Score, erwartete Verkaufs-/Füllzeit |
| `ProfitCalculator` | Gewinn inkl. Order-, Verkaufs- und Angebotsgebühren, Marge, Kapital, Gewinn/Stunde |
| `OrderManager` | Orderpreis: knapp überbieten – oder gar nicht, wenn es sich nicht rechnet |
| `SellManager` | Verkaufspreis: knapp unterbieten, Ausverkäufe nicht mitmachen, nie unter Mindestpreis |
| `RiskManager` | alle Grenzen, jede Verletzung mit Zahlen begründet |
| `TradingStrategy` | Menge, Zeiten, Bewertung, Rangfolge (Gewinn/Stunde × Risiko × Nachfrage) |
| `TradeExecutor` | `DryRun`: „Would BUY/SELL“ – echte Ausführung folgt |
| `MarketEngine` | der Ablauf SCAN → … → ORDER |
| `MarketConfig` | alle Grenzen (im Spiel aus den Moduleinstellungen) |

## Phasen

| # | Phase | Stand |
|---|---|---|
| 1–3 | Projekt, Architektur, GUI-Analyse | fertig |
| 4–5 | Scanner (passiv), Parser | fertig, im Spiel gegen nachgebaute Menüs geprüft |
| 6–10 | Preis, Profit, Nachfrage, Verlauf, Risiko, Strategie | fertig, 56 Unit-Tests |
| 11 | Order erstellen | Menüablauf aufgenommen – offen nur, welches Schild Menge und welches Preis ist |
| 12 | Verkaufen | Menüablauf aufgenommen (Auktion erstellen → Amboss-Preis → Bestätigen), dazu `/ah sell <preis>` |
| 13 | Überwachen (Order voll? Verkauft? Abholen) | Order abholen = Klick auf „Deine Order“; Auktionen abholen und Order abbrechen **offen** |
| 14 | DRY RUN | fertig |
| 15–16 | Tests, Fehler beheben | 85/85 grün (inkl. echter HugoSMP-Texte) |
| 17 | echte Interaktion | gesperrt bis 11–13 |

## Bekannte Grenzen

- **Verkauft oder zurückgezogen** lässt sich von außen nicht unterscheiden – beides zählt als
  Verkauf. Die Nachfrage kann dadurch leicht überschätzt sein.
- **ANNAHME Seite 1 beim Öffnen** (`assume-page-one`): nötig, um Verkäufe der billigsten
  Angebote zu sehen. Bestätigung steht aus.
- **Gebühren** von HugoSMP sind eingestellt (Order 1 %, Einstellen 1 %, Steuer 1/2/3 %) und im Modul änderbar.
- **Kontostand** kommt aus der Einstellung, nicht vom Server.
- Selbst blättern kann das Modul (aktiver Scan); suchen tut es noch nicht.
