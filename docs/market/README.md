# Handel auf HugoSMP – Modul `ah-flip`

Stand 2026-09-28. Der frühere **Market Trader** (Marktanalyse, Verlauf, Strategie, aktiver Scan)
ist entfernt – übrig ist das Handels-Makro `ah-flip` (Macros) mit dem, was es braucht:
Parser (`GuiParser`), Angebote/Orders (`Listing`, `BuyOrder`), Geld (`Money`), die beiden
Entscheider (`FlipPlanner`, `OrderPlanner`) und der Ablauf im Spiel (`market/mc/FlipRun`).
Menüaufbau und Belege: [GUI-Analyse](GUI-Analyse.md). Vorbild: [Corz-Vergleich](Corz-Vergleich.md).

Kit zusammenkaufen (Shop + Auktionshaus, behalten oder in Shulker): siehe [Kit.md](Kit.md).

## Idee

Im Auktionshaus liegen die Preise eng beieinander (Endkristall am 2026-09-28: alle 870k) – ein
reiner AH-Flip lohnt selten. Kauf-Orders liegen dagegen deutlich darunter. Also: **per Order
billig einkaufen, im Auktionshaus knapp unter dem billigsten Angebot verkaufen.** Der Sofort-Flip
im Auktionshaus bleibt dabei, falls dort einmal ein Angebot weit unter den anderen liegt.

## Einstellungen

| Name | Standard | Bedeutung |
|---|---|---|
| `items` | – | welche Waren gehandelt werden – mit Eigenschaften, siehe unten |
| `live` | aus | aus = nur im Chat sagen, was er täte |
| `min-profit` | 15 % | Mindestgewinn nach Order-Gebühr, Einstellgebühr und Steuer |
| `max-price` | 1m | höchstens so viel Geld pro Kauf bzw. pro Order |
| `budget` | 5m | höchstens so viel insgesamt, solange das Modul an ist (Orders mit Einzahlung) |
| `max-auctions` | 10 | höchstens so viele eigene Angebote gleichzeitig im Auktionshaus |
| `per-item` | 5 | so viele Angebote pro Ware und Durchgang auf einmal |
| `per-auction` | 64 | so viele Items in einem Angebot (1–64, höchstens ein Stack); jedes Angebot zählt als eine Auktion |
| `pause` | 60 s | Abstand zwischen zwei Durchgängen |

## Waren mit Eigenschaften

`items` öffnet einen eigenen Editor: Item suchen wie gewohnt. Bei **Tränken** (Trank, Wurf-, Verweiltrank,
getränkter Pfeil) steht „Eigenschaften ›“ – ein Klick zeigt alle Varianten mit Stufe und Dauer
(„Splash Potion of Strength (II, 1:30)“), ein Klick auf eine Variante fügt sie hinzu. Bei **verzauberten
Büchern und allem Verzauberbaren** erscheinen alle passenden Verzauberungen mit Stufen-Knöpfen (I–V);
auswählen, dann „Hinzufügen“ (bei Ausrüstung auch „Ohne Verzauberung“). Das Suchfeld filtert auch
deutsch („stärke“, „schärfe“).

Gespeichert wird z. B. `minecraft:splash_potion @potion minecraft:strong_strength` oder
`minecraft:diamond_sword @ench minecraft:sharpness 5 minecraft:unbreaking 3`; frei geschriebener Text
(„splash potion stärke 2“) wird ebenfalls verstanden. Alte Item-Listen laden unverändert.

- Verglichen wird **exakt**: Stärke I zählt nicht als Stärke II, ein Schwert mit Schärfe V + Haltbarkeit III
  nicht als eins mit nur Schärfe V. Verzauberte, unbeschädigte Items gelten als handelbar – die
  Verzauberungen stehen im Item-Schlüssel.
- Gesucht wird zuerst mit **einem Wort ohne Leerzeichen** (`minecart`, `crystal`, bei Tränken die
  Wirkung `strength`) – „minecart with tnt“ findet der Server nicht. Aus den Treffern nimmt er genau
  die richtige Ware; im Auktionshaus und in der Item-Auswahl beim Order-Erstellen blättert er dafür
  bis zu 3 Seiten. Erst danach längere Suchbegriffe.

## Ein Durchgang

1. **Abholen:** `/order` → Knopf „Deine Orders“ auf *Offene Orders* → bei jeder „Deine Order“
   mit „Items abholen: n > 0“ klicken → dasselbe unter *Abgeschlossene Orders* → zurück auf
   *Alle Orders*. Was dabei ins Inventar kommt, wird als **Bestand** gemerkt
   (`coconut/market/flip-memory.tsv`) – nur dieser wird verkauft, nie andere eigene Items.
   **Nur so viel wie gebraucht:** Liegt in der Order mehr bereit, als dieser Durchgang einstellen kann
   (`per-item` × `per-auction`, abzüglich Bestand im Inventar), holt er über „Order bearbeiten“ →
   „Abholseiten“ Item für Item nur diese Menge – der Rest bleibt in der Order. Sonst „Items abholen“ (alles).
   Danach zählt er einmal die eigenen **laufenden Angebote** (`/ah` → „Deine Auktionen“ →
   „Laufende Auktionen“, bis zu 3 Seiten) und stellt die Ansicht zurück auf „Alle Auktionen anzeigen“.
   Ist `max-auctions` erreicht, wird nichts eingestellt und nicht sofort gekauft – die Ware bleibt im
   Inventar (Bestand gemerkt), bis wieder Platz ist. Orders laufen weiter.
   Zwischen zwei `/ah sell` liegt eine **gelernte Pause** (Start 1 s, gemessen ab dem letzten `/ah sell`):
   HugoSMP verschluckt ein zweites `/ah sell` kurz nach dem ersten ohne Meldung (0,35 s: keine Antwort,
   2,85 s: ging). Bleibt die Antwort aus, wird die Pause um 0,5 s länger (höchstens 3 s) und er versucht es
   noch einmal; nach 15 glatten Verkäufen wird sie 0,1 s kürzer. Sie steht als `sell-gap` in `flip-memory.tsv`.
   Waren mit Bestand kommen im Durchgang zuerst dran; nach dem Abholen geht es über „Zurück“ statt neuem `/order`.
2. **Je Item – Auktionshaus:** `/ah <name>` (ohne Treffer `/ah <id>`), Filter „Niedrigster Preis“.
   Lohnt ein Sofort-Flip → kaufen. Gekauftes und Bestand werden per `/ah sell <preis> <menge>`
   0,5 % unter dem billigsten fremden Angebot eingestellt, Bestand mit `per-auction` Items je Angebot (höchstens ein Stack), sofort Gekauftes als Ganzes.
3. **Je Item – Order:** Läuft schon eine eigene Order für das Item, nichts. Sonst `/order <name>`,
   Filter „Am meisten Geld pro Item“, beste fremde Order lesen. Preis: 0,5 % (mind. $1) darüber.
   **Ohne sichtbare fremde Order auf das Item keine Order** (seit 2026-09-28: ein zu spät
   gekommenes Menü ließ ihn „keine Konkurrenz“ annehmen – Order bei $707k statt über $850k). Menge: so viel, wie
   `max-price` und Budget erlauben, höchstens 27 Stacks (muss beim Abholen ins Inventar passen).
   Dann „Order erstellen“ → Item wählen (sonst über „Suche“) → zwei Schilder → Bestätigung
   prüfen → „Order aufgeben“ → Meldung „Order erstellt.“

4. **Stornieren:** Läuft schon eine eigene Order, wird trotzdem `/order <name>` gelesen. Ist sie
   **überboten** (eine fremde zahlt mehr – dann wird sie nicht beliefert) oder macht sie beim heutigen
   AH-Preis **Verlust**, wird sie storniert: `/order` → „Offene Orders“ → der Klick, den der Eintrag
   anklicken → „Order bearbeiten“ → „Order abbrechen“ → ggf. Bestätigung → prüfen, ob sie weg ist →
   Ansicht zurück auf „Alle Orders“. Im nächsten Durchgang kommt dann eine neue Order über der besten,
   wenn es sich lohnt. Pro Item höchstens ein Storno in 10 Minuten (jeder kostet 1 % Gebühr).
   Abholen läuft genauso über „Order bearbeiten“ → „Items abholen“ (belegt 2026-09-28).

Verschluckt der Server eine Order-Suche (kommt vor), wird sie nach einer Pause wiederholt, dann mit
den anderen Suchbegriffen – bis zu 4 Versuche. Kurz nach jedem Befehl kommt jede Server-Meldung
(außer Spieler-Chat) ins `flip.log`.

**Welches Schild Menge und welches Preis ist,** liest er vom Schild („Preis“, „Menge“/„Anzahl“).
Steht nichts Eindeutiges drauf, rät er – und prüft in der Bestätigung „Anzahl“ und „Preis pro
Stück“. Nur wenn beide stimmen, wird aufgegeben; sind sie vertauscht, bricht er ab (nichts
aufgegeben) und schreibt beim nächsten Mal andersherum (gemerkt in `flip-memory.tsv`).

## Gebühren (HugoSMP, aus den Menüs)

- Order: 1 % Erstellgebühr auf die Einzahlung, beim Abbrechen nicht erstattet.
- Auktion: 1 % Einstellgebühr vom Preis, nicht erstattet.
- Verkaufssteuer **gestaffelt**: 1 % auf die ersten $10,000, 2 % bis $1,000,000, 3 % darüber
  (belegt: Lieferwert $1,760,000 → Steuer $42,700 = 2.43 %).

## Sicherheit

- Läuft nur, wenn du 5 s nichts gedrückt, 15 s keinen Schaden bekommen hast, kein Fenster offen
  ist und kein anderes Verkaufs-Makro läuft. Jede Taste und jeder Klick bricht sofort ab.
- Beim Kaufen und Order-Aufgeben schaltet sich das Modul bei allem Unerwarteten ab (unbekanntes
  Menü, Ware kommt nicht an, falscher Preis in der Bestätigung, keine Meldung „Order erstellt“).
- Beim Abholen und Einstellen wird nur übersprungen – dort geht kein Geld weg.
- Suche ohne Treffer (Server öffnet kein Menü) → nur dieses Item wird übersprungen.
- Steht das Auktionshaus auf „Deine Auktionen“ oder die Orders auf einer eigenen Ansicht (von Hand oder
  nach einem Abbruch), schaltet er selbst auf „Alle Auktionen“ bzw. „Alle Orders“ zurück.
- Alles steht in `coconut/market/flip.log`; Menüs an den noch unbelegten Stellen (Kauf-Bestätigung,
  Abholen, Order-Bestätigung, Schilder) und bei jedem Abbruch liegen in `coconut/market/gui/`.

## Noch nicht belegt (ANNAHMEN)

- Kauf im Auktionshaus: Bestätigungs-Menü mit „Kauf…“/„Bestätig…“-Knopf.
- Was nach „Order abbrechen“ kommt (Bestätigung?).
- `/ah sell <preis> <menge>`: der Preis gilt für das ganze Angebot.
- Verzauberte Items beim Order-Erstellen (nur Bild vom 2026-09-29): in der Item-Auswahl Rechtsklick
  („Anpassungen bearbeiten“) → jedes gewünschte Verzauberungsbuch einmal anklicken (bei Bedarf „Nächste
  Seite“) → das Item in der Knopfleiste muss genau die Verzauberungen zeigen → grüner Haken (Name unbekannt,
  sonst der letzte Platz der Knopfleiste). Die Bestätigung vor „Order aufgeben“ muss das Item mit genau
  diesen Verzauberungen zeigen, sonst wird nichts aufgegeben. Die Anpassungs-Seite wird einmal aufgenommen.
- Abholseiten (nur Bild vom 2026-09-29): Klick auf ein Item holt es – direkt ins Inventar oder auf den
  Mauszeiger, beides wird abgefangen. Die Seite wird beim ersten Mal nach `gui/` aufgenommen. Holt der
  Klick nichts, wird die Order in diesem Durchgang übersprungen.

Alle sind so abgesichert, dass ein Irrtum nichts kostet: Er stoppt, überspringt oder stellt
zu teuer statt zu billig ein. Nach dem ersten echten Durchgang die Aufnahmen in `gui/` ansehen.

## Getestet

- 53 Unit-Tests (Parser mit echten HugoSMP-Texten, Geld, `FlipPlanner`, `OrderPlanner` – u. a. die
  echte Lage vom 2026-09-28: Order 880k, AH 870k → keine Order).
- Im Spiel gegen ein nachgebautes HugoSMP (Auktionshaus, Orders, Ansichten, Item-Auswahl mit
  Such-Schild, Eingabe-Schilder, Bestätigung, Lieferungen): siehe Commit-Nachricht.
