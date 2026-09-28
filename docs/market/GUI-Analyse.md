# Markt-GUIs (HugoSMP) – technische Beschreibung

> **Der Server ist HugoSMP** (Chat-Meldung „[HugoSMP] Order erstellt.“). Die Abschnitte 1–5
> stammen aus den Screenshots vom 2026-09-23 und nannten fälschlich DonutSMP. **Abschnitt 0**
> ist durch die Recorder-Aufnahmen vom 2026-09-25 bestätigt und geht bei Widersprüchen vor.

## 0. Bestätigt durch Aufnahmen (2026-09-25)

**Menüs** – alle `generic_9x6` (Raster Slot 0–44 = 5 × 9 Plätze), Titel sind Paket-Glyphen:

| Menü | Titel | geöffnet durch |
|---|---|---|
| Auktionshaus | `U+F80E U+A42D` | `/ah` |
| Orders | `U+F80E U+A438` | `/order` |
| Order erstellen: Item wählen | `U+F80E U+A439` | Orders → Slot 53 |
| Auktion erstellen (9x1) | `U+F80E U+A437` | Auktionshaus → Slot 53 |
| Bestätigen (9x1, Auktion und Order) | `U+F80E U+A436` | nach Preis / Menge |

**Knopfleiste (Slot 45–53, beide Hauptmenüs gleich; Knöpfe sind `paper` mit Namen):**
45 Aktualisieren · 46 Suche · 48 Vorherige Seite · 49 Filter · 50 Nächste Seite ·
52 Deine Auktionen / Deine Orders · 53 Auktion erstellen / Order erstellen.

- **Jeder Knopf öffnet ein neues Menü** (neue Sync-ID), auch Blättern. Eine Seitennummer
  zeigt der Server nicht an – der Scanner zählt sie selbst mit (Klick auf 50 = +1, 48 = −1,
  45 = gleich, alles andere = unbekannt; ohne Klick geöffnet = Seite 1).
- **Filter (49):** Auktionshaus Linksklick = Sortierung, Rechtsklick = Stack-Filter (wie
  Abschnitt 2). Orders: nur ein Filter (Neueste / Am meisten ausgezahlt / Am meisten
  geliefert / Am meisten Geld pro Item), Klick schaltet weiter.
- **Suche (46):** Server schließt das Menü und öffnet ein **Schild** zum Eintippen, danach
  kommt das Menü mit den Treffern zurück.
- **Deine Auktionen / Deine Orders (52):** öffnet *kein* eigenes Menü, sondern schaltet die
  Ansicht weiter: Auktionen „Alle Auktionen anzeigen → Laufende → Verkaufte → Gekaufte →
  Abgelaufene“, Orders „Alle Orders → Offene → Abgeschlossene → Geleerte → Stornierte“.
  Nur die erste Wahl ist der Markt; alles andere wird vom Parser als eigene Ansicht
  erkannt und nicht ausgewertet. Die eigene Order steht auch im Markt – als
  „Deine Order“ (wird übersprungen).
- Der Knopf 52 zeigt „Insgesamt ausgegeben / Insgesamt verdient“.

**Auktion erstellen (bestätigt):** Slot 53 → 9x1 (2 Abbrechen, 6 Preis festlegen) → Item aus
dem Inventar per Shift-Klick in Slot 4 → Slot 6 → **Amboss „Preis eingeben“** (Text
eingeben, Slot 2 „Bestätigen“ zeigt „Eingabe: 1k“ – Kurzformen gehen) → 9x1 Bestätigen
(4 = Item mit Preis und Einstellgebühr, 6 „Angebot erstellen“, 8 „Steuern“) → Slot 6.

**Order erstellen (bestätigt bis auf die Schilder):** Slot 53 → Item-Auswahl (alle Items,
„Klicken, um auszuwählen“, eigene Suche auf 46) → Item anklicken → **zwei Schilder**
nacheinander (Menge und Preis – welches zuerst, zeigt die nächste Aufnahme mit
Schild-Text) → 9x1 Bestätigen (4 = „Anzahl, Preis pro Stück, Einzahlung, Erstellgebühr,
Gesamtzahlung“, 2 Zurück, 6 „Order aufgeben“) → Meldung „[HugoSMP] Order erstellt.“

**Gebühren (aus den Menüs „Steuern“ und „Erstellgebühr“):**

| | |
|---|---|
| Einstellgebühr Auktion | 1 % vom Preis, beim Zurückholen nicht erstattet |
| Verkaufssteuer | bis $10,000: 1 % · bis $1,000,000: 2 % · darüber: 3 % – nur bei Verkauf |
| Erstellgebühr Order | 1 % der Einzahlung, beim Abbrechen nicht erstattet |
| Order-Lieferungen | müssen innerhalb von 5d 0h abgeholt werden, sonst verfallen sie |

**Eigene Order:** „Deine Order / Wassereimer / Preis pro Stück / x/y Geliefert / $/$
Ausgezahlt / Items abholen: n / Klicke, um Items abzuholen“ → Abholen = Klick auf die eigene
Order.

**Suche per Befehl (bestätigt 2026-09-25/28):** `/ah <suchbegriff>` öffnet das Auktionshaus mit den
Treffern (`/ah cryst` → nur Endkristalle, Titel wie das normale Auktionshaus); `/order <suchbegriff>` ebenso.

**In eine Order liefern (bestätigt, Aufnahme 2026-09-25 14:34):** Order anklicken → 9x1 `U+F80E U+A43B`
(0 Zurück, 1 Steuern, 3 Item mit „Preis pro Stück / x/y Geliefert / Ausgezahlt“, 5 Schild „Bestimmte
Menge liefern“, 6 „Ganzes Inventar liefern“, 8 Bestätigen) → 6 → Menü neu, Slot 8 zeigt „Du lieferst: 2x
Enderkristall / Lieferwert / Steuern / Du erhältst“ → 8 → „[HugoSMP] Geliefert: 2. Auszahlung: $1,717,300“.
**Achtung:** „Ganzes Inventar liefern“ nimmt *alle* passenden Items aus dem Inventar.

**Steuer ist gestaffelt:** $1,760,000 Lieferwert → $42,700 = 1 % von 10k + 2 % von 990k + 3 % von 760k.

**Order-Schilder (bestätigt 2026-09-28 22:14, echte Order):** Schild 1 = Zeile 2 `^^^^^^^^^^^^^^^`, Zeile 3 „Anzahl eingeben“; Schild 2 = „Preis pro Stück“; Eingabe in Zeile 1. Bestätigung 9x1 `U+A436`: 4 = Item mit „Anzahl: 1 / Preis pro Stück: $707,386 / Einzahlung / Erstellgebühr / Gesamtzahlung“, 6 „Order aufgeben“ → „[HugoSMP] Order erstellt.“ **Befehle bei offenem Menü führt HugoSMP nicht aus** – vorher schließen.

**Order bearbeiten (bestätigt 2026-09-28 23:12):** Klick auf „Deine Order“ (in der Liste oder unter
„Offene Orders“) öffnet 9x1 `U+F80E U+A43A`: 0 „Zurück“, 3 die Order („Items abholen: n“, „Nächster Verfall“,
„Noch zu liefern“), 5 „Items abholen“, 6 „Abholseiten“ (seitenweise abholen/droppen/verkaufen),
8 „Order abbrechen“ („Die Erstellgebühr wird beim Abbrechen nicht erstattet.“). Was nach „Order abbrechen“
kommt (Bestätigung?), ist noch nicht aufgenommen – der Handel bestätigt einen Knopf „Bestätigen“/„Ja“,
falls einer kommt, und prüft danach unter „Offene Orders“, ob die Order weg ist.

**Noch offen:** Text auf dem Such-Schild;
**wie ein Kauf im Auktionshaus abläuft** (Bestätigungs-Menü?); gekaufte und abgelaufene Auktionen abholen;
eigene Order abbrechen.

---

Stand der ursprünglichen Analyse: sechs Screenshots vom 2026-09-23. Alles, was **sicher** aus den Bildern
hervorgeht, steht ohne Markierung. Was nicht sicher ist, ist als **ANNAHME** oder
**OFFEN** markiert und wird erst mit echten Daten (GUI-Recorder, siehe unten) bestätigt.
Der Code verlässt sich nur auf die sicheren Punkte; Annahmen werden zur Laufzeit geprüft.

## 1. Gemeinsamer Aufbau

Beide Menüs (Auktionen, Orders) haben denselben Rahmen:

- Kopfzeile mit Titel („AUKTIONEN“ bzw. „ORDERS“) – vom Ressourcenpaket gezeichnet.
  **ANNAHME:** Der eigentliche Fenstertitel ist dabei kein lesbarer Text, sondern
  Schrift-Glyphen des Pakets. Deshalb erkennt der Parser das Menü **am Inhalt**
  (Tooltip-Muster), nicht am Titel.
- Warenraster: **4 Reihen × 9 Spalten = 36 Plätze**.
- Knopfleiste direkt darunter mit 7 Knöpfen (von links):
  1. rot, Pfeil (↻/↩) – **OFFEN** (Zurück? Aktualisieren?)
  2. rot, Lupe – Suche (**OFFEN**, wie die Eingabe abläuft: Schild, Amboss, Chat?)
  3. (Lücke)
  4. blau, Pfeil nach links (↵) – **ANNAHME:** vorherige Seite
  5. blau, Trichter – **Filter** (sicher, Tooltip siehe unten)
  6. blau, Pfeil nach rechts (↪) – **ANNAHME:** nächste Seite
  7. (Lücke)
  8. orange – **OFFEN** (eigene Auktionen/Orders? abgeholte Items?)
  9. grün, Plus – **ANNAHME:** Auktion bzw. Order erstellen
- Darunter das Spielerinventar (normal).

**ANNAHME Slot-Nummern:** Container mit 5 Reihen (45 Plätze): Raster = Slot 0–35,
Knopfleiste = Slot 36–44 (Knöpfe auf 36, 37, 39, 40, 41, 43, 44). Der Code benutzt
diese Nummern **nicht** fest, sondern findet Knöpfe über ihren Tooltip.

## 2. Auktionen

### Angebot (Tooltip eines Warenplatzes)

```
Bamboo                      <- Name
Preis: $4,444               <- Preis für den GANZEN Stack in diesem Platz
Verkäufer: BInvergeben
Läuft ab in: 23h 59m 59s
```

- Stückzahl = Stackgröße im Platz (hier 64). **Stückpreis = Preis / Stückzahl.**
- Preisformat: `$` + Tausender-Kommas (`$4,444`, `$100,000`). **ANNAHME:** Große Beträge
  können auch als `$1.5K`/`$2M` erscheinen – der Parser versteht beides.
- Laufzeit: `23h 59m 59s` → neue Angebote laufen **ANNAHME: 24 h**.
- Der Name ist unzuverlässig (einmal Englisch „Bamboo“, bei Orders Deutsch „Bruchstein“).
  Items werden deshalb über die **Minecraft-ID** (`minecraft:bamboo`) plus Variante
  (z. B. Trank-Art) erkannt, nie über den Namen.

### Filter-Knopf (Papier, Name „Filter“)

```
Sortierung:
> Neueste Auktionen        <- ">" markiert die aktive Einstellung
Älteste Auktionen
Niedrigster Preis
Höchster Preis
Stack-Filter:
> Alle
Nur ganze Stacks
Nur einzelne Items
Linksklick, um die Sortierung zu ändern
Rechtsklick, um den Stack-Filter zu ändern
```

- Linksklick schaltet die Sortierung weiter, Rechtsklick den Stack-Filter.
- Der Parser liest die aktive Sortierung und den Stack-Filter aus der `>`-Zeile.

## 3. Orders (Kaufaufträge)

### Order (Tooltip)

```
Order von Strozzi117        <- Name: Besitzer
Bruchstein                  <- Item (übersetzt)
Preis pro Stück: $5
35/20,000 Geliefert
$175/$100,000 Ausgezahlt
Klicke, um Strozzi117 Bruchstein zu liefern
```

- Das Item im Platz ist das gesuchte Item (Cobblestone) – ID daraus.
- Offene Menge = Ziel − geliefert.

### Filter-Knopf (Orders)

```
Neueste Orders
Am meisten ausgezahlt
> Am meisten geliefert
Am meisten Geld pro Item
Klicken, um den Filter zu ändern
```

## 4. Was sich daraus messen lässt

| Größe | Quelle | sicher? |
|---|---|---|
| Marktpreis (Stück) | Angebote: Preis / Stückzahl | ja |
| Konkurrenz | Anzahl + Menge der Angebote bis zum eigenen Preis | ja |
| Verkäufe am AH | Angebot verschwindet vor Ablauf, obwohl es im sichtbaren Preis-/Zeitfenster liegen müsste | abgeleitet (verkauft **oder** zurückgezogen) |
| Lieferrate an Orders | „geliefert“ einer Order steigt zwischen zwei Scans | ja |
| höchste Kauf-Order | Orders: Preis pro Stück | ja |

**Verkaufserkennung:** Bei Sortierung „Niedrigster/Höchster Preis“ zeigt eine Seite alle
Angebote zwischen ihrem kleinsten und größten Preis. Fehlt ein früher gesehenes, noch
nicht abgelaufenes Angebot desselben Items, dessen Preis **echt innerhalb** dieses
Fensters liegt, ist es weg → Verkauf. Bei „Neueste/Älteste“ gilt dasselbe mit dem
Ablaufzeitpunkt statt des Preises (**ANNAHME:** alle Angebote laufen gleich lange).
Der Stack-Filter wird berücksichtigt (einzelne Items fehlen bei „Nur ganze Stacks“).

## 5. Nötige Interaktionen – Stand

| Aktion | Stand |
|---|---|
| Menüs lesen (Auktionen, Orders, Filter) | **umgesetzt** (passiv, sobald das Menü offen ist) |
| Sortierung wechseln | bekannt (Linksklick auf Filter) – aktiv erst mit Scanner-Phase |
| Seite wechseln | **OFFEN** (Knopfnamen unbekannt) |
| Suche | **OFFEN** |
| Order erstellen (Item, Menge, Preis) | **OFFEN** – vermutlich grünes Plus, Eingabeweg unbekannt |
| eigene Orders / gekaufte Items abholen | **OFFEN** – vermutlich oranger Knopf |
| Item verkaufen | bekannt: `/ah sell <preis>` mit dem Stack in der Hand (Donut AH Seller) |
| Gebühren | **OFFEN** – konfigurierbar, Standard 0 (wird im Bericht angezeigt) |
| Kontostand | **OFFEN** – vorerst als Einstellung |

## 6. GUI-Recorder (klärt die offenen Punkte)

Seit 2026-09-28 gibt es den Market Trader und seinen Schalter `record-gui` nicht mehr. Der Handel (`ah-flip`) speichert Menüs an unbelegten Stellen und bei jedem Abbruch selbst nach `.minecraft/coconut/market/gui/` (nur Menü-Dateien, kein `ablauf.txt`). Früher schrieb der Recorder:

- **eine Datei je Menü-Stand** (`<zeit>.txt`): Titel (auch als Zeichencodes), Menütyp,
  Sync-ID, Slotzahl und für jeden belegten Platz ID, Anzahl, Name, alle Tooltip-Zeilen und
  die Komponenten;
- **eine Datei je Eingabe-Bildschirm** (`<zeit>-bildschirm.txt`): Schild, Buch oder Dialog –
  dort fragt ein Server Suchbegriff, Preis oder Menge ab;
- **den Ablauf** (`ablauf.txt`), Zeile für Zeile mit Uhrzeit: jeder Klick (Platz, Taste,
  Klickart und welcher Knopf das war – so, wie er *vor* dem Klick aussah), Menü auf/zu,
  was der Server in Chat, Aktionsleiste, Titel und Dialogen schreibt (Dialoge komplett mit
  Eingabefeldern), und was du selbst eingibst (Chat, Befehle, Dialog-Antworten). Befehle
  wie `/login` oder `/register` werden nie mitgeschrieben.

Damit lassen sich die offenen Knöpfe und der Ablauf „Order erstellen“ eindeutig festlegen,
ohne zu raten. Im Einzelspieler geprüft (2026-09-25): Truhe mit Auktions-Tooltip, Klicks,
Server-Nachricht, Aktionsleiste und `/dialog` landen vollständig in den Dateien.

**Bitte aufnehmen:** /ah öffnen, jeden Knopf einmal anklicken (Suche, beide Pfeile,
orange, grün – den Ablauf nur bis vor die letzte Bestätigung), /orders genauso,
eine eigene Order öffnen.
