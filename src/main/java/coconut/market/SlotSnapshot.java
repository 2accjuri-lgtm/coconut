package coconut.market;

import java.util.List;

/**
 * Ein belegter Platz eines Menues, schon in reinen Text uebersetzt - so kann der Parser ohne
 * Minecraft getestet werden.
 *
 * @param slot      Platznummer im Menue
 * @param itemKey   Minecraft-ID plus Variante, z. B. {@code minecraft:bamboo} oder
 *                  {@code minecraft:potion#minecraft:swiftness}
 * @param itemName  Anzeigename des Items (uebersetzt, nur fuer Logs)
 * @param count     Stueckzahl im Platz
 * @param maxCount  Stackgroesse des Items
 * @param tradeable austauschbare Ware? (nicht verzaubert, nicht beschaedigt, kein Inhalt)
 * @param name      angezeigter Name des Platzes, ohne Farbcodes
 * @param lore      Tooltip-Zeilen unter dem Namen, ohne Farbcodes
 */
public record SlotSnapshot(int slot, String itemKey, String itemName, int count, int maxCount, boolean tradeable,
                           String name, List<String> lore) {
}
