# Corz-Reselling-Bot im Vergleich zum Market Trader

Stand 2026-09-28. Quelle: `Desktop\mc_dump_startup` (Laufzeit-Dump des Corz-Clients, 767 Klassen).

## Was sich aus dem Dump sicher sagen lässt

Namen, Texte und Standardwerte stehen bei Corz nicht im Bytecode. Sie kommen zur Laufzeit aus
der Lizenz-DLL (zweite String-Schicht, `condy`), und alle Methodenaufrufe laufen über
`invokedynamic`. Statisch sichtbar sind nur die Struktur und die Minecraft-Typen, die eine
Klasse benutzt. Alles unter „Deutung“ ist deshalb **ANNAHME**.

### Das Modul `9m` (der Reselling-Bot)

Gesucht wurde über alle Corz-Klassen nach Container-Klicks, Lore, Schild, Amboss und Befehlen.
Nur `9m` hat dazu eine Item-Liste und einen eigenen Preis-Record. Der Auto Builder (`9J`) klickt
zwar auch im Auktionshaus, aber nur zum Nachkaufen von Baumaterial.

| Baustein | Befund |
|---|---|
| Einstellungen (32) | 1 Item-Liste (`47`), 13 Zahlen (`44`), 11 Textfelder (`4b`), 3 Modi (`4i`), 2 Schalter (`4H`), 2 Knöpfe (`4r`) |
| Ablauf | Enum `3o` mit **12 Zuständen**, aktueller Zustand im Feld `28` |
| Preisdaten | Record `59(int, int, long ×6)`, Instanz im Feld `22` |
| Minecraft-Typen | Item (79×), ScreenHandler + Slot + SlotActionType (Klicks), LoreComponent, ClientPlayNetworkHandler (vermutlich Befehle), InventoryScreen + PlayerScreenHandler, Registry + Identifier, KeyInput |
| Nicht benutzt | Schild-Editor, Amboss, UpdateSign-/RenameItem-Paket, Chat-Pakete |

**Deutung:**
- **Item-Liste statt Marktanalyse:** Man gibt vor, welche Items gehandelt werden. Die Items
  werden über ihre ID aufgelöst (Registry + Identifier).
- **Suchen und Verkaufen per Befehl:** Ohne Schild und Amboss sucht der Bot über
  `/ah <item>` und stellt über `/ah sell <preis>` ein.
- **Menütexte als Einstellungen:** Der Auto Builder von Corz hat für seinen AH-Kauf genau
  solche Textfelder (Screenshots vom 2026-09-25: AH-Titel „Auction“, Preis-Präfix „$“,
  Bestätigen „sure“/Yes/No, „Next page“, „already bought“). Die 11 Textfelder von `9m` sind
  sehr wahrscheinlich dieselbe Art: Erkennungstexte für das DonutSMP-Menü.
- **Ablauf als feste Phasen:** 12 Zustände, zum Beispiel Suchen → Seite lesen → Kaufen →
  Bestätigen → Ankunft im Inventar prüfen → Einstellen → Pause.
- **Inventar-Prüfung:** InventoryScreen und PlayerScreenHandler deuten darauf hin, dass der
  Bot prüft, ob der Kauf wirklich im Inventar gelandet ist und ob noch Platz ist.
- **Preis-Record:** 2 Zähler und 6 Preiswerte. Vermutlich zählt er Angebote und Seiten und
  merkt sich billigsten, zweitbilligsten und Durchschnittspreis sowie die Kauf- und
  Verkaufsgrenze.

### Nebenbefund: `5m`

Das ist ein eigenständiger AH-Ablauf mit eigenen Zustands-Enums (`7Ok`, `7Yl`). `9m` benutzt
ihn nicht. Er wird von `9D` benutzt, einem Welt-Bot (Blöcke, Item-Rahmen, Shulker,
Items am Boden), der seine Beute darüber verkauft. Für Coconut heißt das: Kaufen und
Verkaufen gehören in einen wiederverwendbaren Baustein, nicht fest in ein einzelnes Modul.

## Gegenüberstellung

| | Corz `9m` | Coconut Market Trader |
|---|---|---|
| Auswahl der Items | feste Liste | selbst aus Nachfrage, Profit und Risiko |
| Markt | nur Auktionshaus | Auktionshaus **und** Orders |
| Analyse | ein Preis-Record pro Durchgang | Verlauf, Trend, Nachfrage, Risiko (92 Tests) |
| Suchen | vermutlich `/ah <item>` | noch nicht (nur blättern) |
| Kaufen | ja | **fehlt** (Phase 11) |
| Verkaufen | vermutlich `/ah sell` | **fehlt** (Phase 12, Ablauf aufgenommen) |
| Kauf prüfen | vermutlich Inventar | **fehlt** |
| Abholen | unklar | **fehlt** (Phase 13) |
| Menütexte | einstellbar (11 Felder) | fest für HugoSMP im Parser |
| Ablauf | 12-Phasen-Enum | `ActiveScan` als Phasen, Handel noch nicht |

## Was wir daraus übernehmen sollten

1. **Zuerst ein einfacher Ablauf mit fester Liste.** Ein „Flip“-Ablauf nur fürs Auktionshaus:
   Item aus einer kurzen Liste suchen, das billigste Angebot unter der Kaufgrenze kaufen,
   Ankunft im Inventar prüfen und mit Aufschlag über `/ah sell` einstellen. Die vorhandene
   Analyse liefert dabei die Grenzen, statt dass man sie von Hand einträgt. Orders kommen
   danach.
2. **Suchen per Befehl ausprobieren.** Wenn HugoSMP `/ah <suchbegriff>` kennt, fällt das
   Such-Schild weg. Das ist eine offene Frage an den Server und muss einmal im Spiel geprüft werden.
3. **Kaufen und Verkaufen als eigener Baustein** (wie `5m`), mit Zuständen als Enum. Dasselbe
   Muster wie `ActiveScan`, damit es später auch andere Module benutzen können.
4. **Jeden Kauf prüfen.** Nach dem Klick muss sich das Inventar ändern. Wenn nicht
   (Angebot weg oder „already bought“), gilt der Kauf als nicht erfolgt, und es wird
   nicht verkauft.
5. **Menütexte bleiben Konstanten**, gesammelt an einer Stelle. So will es der Nutzer
   (wenige Einstellungen). Corz braucht die Felder nur, weil es auf vielen Servern laufen soll.

## Offen: Namen zur Laufzeit auslesen

Klarheit über die 12 Phasen, die Namen der 32 Einstellungen und ihre Standardwerte bringt
nur der Laufzeit-Ausleser `Desktop\corz-names\corz-names.jar`. Seit 2026-09-28 schreibt er
zusätzlich `enums_latest.txt` mit allen Enum-Zuständen. So läuft es:

1. Im Modrinth-Profil „corz“ bei den Java-Argumenten eintragen:
   `-javaagent:C:\Users\jurij\Desktop\corz-names\corz-names.jar`
2. Spiel starten, den Reselling-Bot in der GUI einmal öffnen und kurz einschalten, damit seine
   Texte entschlüsselt werden. Dann mindestens 30 Sekunden warten.
3. Ergebnis: `Desktop\corz_names\modules_latest.txt` und `enums_latest.txt`.
4. Die Java-Argument-Zeile wieder entfernen.

Ein Screenshot der Einstellungen des Moduls im ClickGUI hilft zusätzlich, wie beim Auto Builder.
