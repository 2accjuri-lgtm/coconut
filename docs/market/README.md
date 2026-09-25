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
