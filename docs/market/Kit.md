# Kit-Einkauf auf HugoSMP – Modul `kit-buyer`

Du stellst dein Kit einmal ein – jedes Teil mit Platz, Menge und Höchstpreis pro Stück. Beim
Einschalten kauft das Modul zusammen, was fehlt, und schaltet sich danach selbst ab:

1. **`/shop` zuerst.** Alles, was es im Shop gibt und dort nicht mehr als der Höchstpreis kostet, kommt
   von dort (Menge über `-64/-10/-1/+1/+10/=64` einstellen, Gesamtpreis prüfen, „Kaufen ($…)“).
2. **Rest aus `/ah`.** Suche mit einem Wort, Filter „Niedrigster Preis“, billigstes passendes Angebot bis
   zum Höchstpreis (genau dieselben Verzauberungen / derselbe Trank), keine eigenen Angebote,
   höchstens drei Seiten. Klick aufs Angebot → Bestätigung → Ware muss im Inventar ankommen.
3. **Behalten** (Rüstung an, Hotbar-Teile auf ihre Plätze, Nebenhand) **oder in zwei Shulkerkisten**:
   Kiste 1 = alles, was im Kit im Inventar liegt, Kiste 2 = Rüstung, Hotbar und Nebenhand. Die Kiste wird
   neben dir abgestellt, gefüllt, abgebaut und wieder aufgehoben.

## Einstellungen

| Name | Standard | Bedeutung |
|---|---|---|
| `kit` | leer | das Kit (eigener Editor, siehe unten) |
| `live` | aus | wirklich kaufen; aus = nur im Chat sagen, was er wo kaufen würde |
| `shulkers` | aus | in zwei Shulkerkisten packen statt behalten |
| `shulker-price` | 20k | Höchstpreis für eine Shulkerkiste, falls keine zwei leeren dabei sind |

## Kit-Editor

- **„Aus Inventar übernehmen“** – das Inventar, wie es gerade ist (Hotbar, Inventar, Rüstung, Nebenhand),
  wird das Kit. Schon gesetzte Höchstpreise gleicher Waren bleiben stehen.
- **„+ Item“** – öffnet den Waren-Editor vom Handel: alle Items, Tränke mit allen Varianten,
  Verzauberungen mit Stufe. Neue Teile landen mit Platz „egal“ im Kit.
- Pro Zeile: Menge und **Höchstpreis pro Stück** (`50k`, `1.5m`). Ein Preis gilt für die Ware – gleiche
  Teile auf anderen Plätzen bekommen ihn mit. Zeilen ohne Preis werden nicht gekauft und rot markiert;
  unten steht, was das Kit höchstens kostet.

## Was als „schon da“ zählt

- Behalten: alles im ganzen Inventar samt Rüstung und Nebenhand – auch abgenutzte Teile.
- Shulkerkisten: nur was lose im Inventar liegt (Getragenes bleibt deins und kommt nicht in die Kiste).
- Gefüllte Shulkerkisten zählen nie mit. Leere Kisten jeder Farbe zählen für die zwei Kisten.

## Sicherheit

- Jede Taste und jeder Klick bricht sofort ab. Start erst, wenn 1,5 s lang kein Menü offen war.
- Befehle nie bei offenem Menü (HugoSMP ignoriert sie dann) – erst schließen, 6 Ticks warten.
- Im Shop wird der Gesamtpreis gegen Stückpreis × Menge und Höchstpreis geprüft, bevor er klickt.
- Unbekanntes Menü nach dem Klick auf ein Auktionshaus-Angebot → Stopp, nichts gekauft, das Menü liegt
  in `coconut/market/gui/`. Zeigt die Bestätigung einen höheren Preis → Stopp.
- `ah-flip` startet nicht, solange `kit-buyer` an ist, und umgekehrt wartet der Kit-Einkauf, bis ein
  laufender Handels-Durchgang fertig ist.
- Log: `coconut/market/kit.log`.

## Noch nicht belegt (ANNAHMEN)

- **Bestätigungsmenü nach dem Klick auf ein Angebot** – nie aufgenommen. Erwartet: ein Menü mit der Ware
  (gleiche Menge) und einem Knopf, der „Kauf…“ oder „Bestätig…“ heißt. Wenn nicht → Stopp mit Aufnahme.
- `=64` im Kaufen-Menü bei Items, die nicht stapelbar sind (Totem): der Einkauf stellt die Menge dann mit
  `+10/+1` ein und prüft den Gesamtpreis, bevor er kauft.

## Getestet

2026-09-29 im Einzelspieler gegen einen nachgebauten Shop (Kategorien, Kaufen-Menü wie in der Aufnahme
vom 2026-09-25) und ein nachgebautes Auktionshaus mit Bestätigungsmenü. Kit: Diamant-Brust Schutz IV,
Netherit-Schwert Schärfe V, 16 Perlen (1 schon da), 64 Goldäpfel, 64 Obsidian, 2+1 Totems, 3 Stärke-II-Wurftränke,
Steak ohne Preis.

- Shop: Perlen (15 über `+10/+1`), Obsidian (`=64`), Totems; Goldäpfel übersprungen ($125 > $100) → AH.
- AH: billigstes passendes Angebot (Schutz III für $9k ignoriert, $25k zu teuer). Eigene Angebote werden übersprungen – im Test nicht ausgelöst.
- Behalten: Brust angezogen, Schwert/Perlen/Äpfel auf Hotbar 1–3, Totem in der Nebenhand.
- Shulker: eine Kiste dazugekauft ($10k), Kiste 1 = Obsidian, 2 Totems, 3 Tränke; Kiste 2 = Brust, Schwert,
  16 Perlen, 64 Äpfel, Totem. Beide abgebaut und aufgehoben – auch als die erste 3 Blöcke weit wegrutschte.
- Dabei gefunden: `SlotUtils` bildete die Rüstungsplätze verkehrt herum ab (Füße → Kopf-Slot) – behoben.
