package coconut.market.mc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ItemEnchantmentsComponent;
import net.minecraft.component.type.PotionContentsComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.potion.Potion;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.util.Identifier;

/**
 * Eine Ware mit Eigenschaften: "splash potion staerke 2", "enchanted book schaerfe 5",
 * "diamond sword sharpness 5 unbreaking 3 mending".
 *
 * <p>Gelesen wird gegen die echten Register des Spiels: Tranknamen und Verzauberungen englisch
 * (wie im Spiel) oder deutsch, Stufen als Zahl oder roemisch, bei Traenken statt der Stufe auch die
 * Dauer ("1:30"). Welche Variante gemeint ist, wird mit den Spielwerten ausgerechnet - "strength
 * 1:30" ist Staerke II. Heraus kommt ein Muster-Stack; sein Schluessel ({@link ItemRecognizer#key})
 * ist der, mit dem Angebote und Orders verglichen werden - nur exakt gleiche zaehlen.
 *
 * @param text    was eingegeben wurde
 * @param stack   Muster mit allen Eigenschaften
 * @param name    lesbar, z. B. "Splash Potion of Strength (II, 1:30)"
 * @param queries Suchbegriffe fuer /ah und /order, der genaueste zuerst
 */
public record ItemSpec(String text, ItemStack stack, String key, String name, List<String> queries) {
    public Item item() {
        return stack.getItem();
    }

    public int maxCount() {
        return stack.getMaxCount();
    }

    /** Ein einfaches Item ohne Eigenschaften (aus der Item-Liste). */
    public static ItemSpec of(Item item) {
        ItemStack stack = item.getDefaultStack();
        String path = Registries.ITEM.getId(item).getPath();
        Set<String> q = new LinkedHashSet<>();
        // Zuerst ein einzelnes Wort: "minecart with tnt" findet der Server nicht, "minecart" schon -
        // aus den Treffern wird dann genau das richtige Item genommen
        q.add(word(path));
        q.add(path.replace('_', ' '));
        q.add(path);
        q.add(item.getName().getString().toLowerCase(Locale.ROOT));
        return new ItemSpec(path, stack, ItemRecognizer.key(stack), item.getName().getString(), new ArrayList<>(q));
    }

    /** Ergebnis: entweder eine Ware oder warum nicht. */
    public record Parsed(ItemSpec spec, String error) {}

    // ------------------------------------------------------------------ Feste Textform (Einstellungen)

    /**
     * Die Ware als Text zum Speichern: {@code minecraft:splash_potion @potion minecraft:strong_strength}
     * oder {@code minecraft:diamond_sword @ench minecraft:sharpness 5 minecraft:unbreaking 3}.
     */
    public static String encode(ItemStack stack) {
        StringBuilder sb = new StringBuilder(Registries.ITEM.getId(stack.getItem()).toString());
        PotionContentsComponent potion = stack.get(DataComponentTypes.POTION_CONTENTS);
        if (potion != null && potion.potion().isPresent()) {
            sb.append(" @potion ").append(potion.potion().get().getIdAsString());
        }
        ItemEnchantmentsComponent enchants = stack.get(DataComponentTypes.STORED_ENCHANTMENTS);
        if (enchants == null || enchants.isEmpty()) enchants = stack.get(DataComponentTypes.ENCHANTMENTS);
        if (enchants != null && !enchants.isEmpty()) {
            sb.append(" @ench");
            for (var e : enchants.getEnchantmentEntries()) sb.append(' ').append(e.getKey().getIdAsString()).append(' ').append(e.getIntValue());
        }
        return sb.toString();
    }

    /** Liest die feste Textform - oder, wenn es keine ist, frei geschriebenen Text wie "splash potion staerke 2". */
    public static Parsed decode(String text, MinecraftClient mc) {
        String t = text.trim();
        if (!t.contains(" @")) {
            Identifier plain = Identifier.tryParse(t.contains(":") ? t : "minecraft:" + t);
            if (plain != null && Registries.ITEM.containsId(plain)) return new Parsed(of(Registries.ITEM.get(plain)), null);
            return parse(t, mc);
        }

        String[] parts = t.split("\\s+");
        Identifier id = Identifier.tryParse(parts[0]);
        if (id == null || !Registries.ITEM.containsId(id)) return new Parsed(null, "\"" + t + "\": Item unbekannt");
        Item item = Registries.ITEM.get(id);
        ItemStack stack = new ItemStack(item);

        if (parts.length >= 3 && parts[1].equals("@potion")) {
            Identifier pid = Identifier.tryParse(parts[2]);
            var potion = pid == null ? null : Registries.POTION.getEntry(pid).orElse(null);
            if (potion == null) return new Parsed(null, "\"" + t + "\": Trank unbekannt");
            stack.set(DataComponentTypes.POTION_CONTENTS, new PotionContentsComponent(potion));
        } else if (parts[1].equals("@ench")) {
            if (mc.world == null) return new Parsed(null, "\"" + t + "\": Verzauberungen erst in einer Welt lesbar");
            Registry<Enchantment> registry = mc.world.getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT);
            ItemEnchantmentsComponent.Builder builder = new ItemEnchantmentsComponent.Builder(ItemEnchantmentsComponent.DEFAULT);
            for (int i = 2; i + 1 < parts.length; i += 2) {
                Identifier eid = Identifier.tryParse(parts[i]);
                var e = eid == null ? null : registry.getEntry(eid).orElse(null);
                if (e == null) return new Parsed(null, "\"" + t + "\": Verzauberung " + parts[i] + " unbekannt");
                builder.set(e, Integer.parseInt(parts[i + 1]));
            }
            stack.set(item == Items.ENCHANTED_BOOK ? DataComponentTypes.STORED_ENCHANTMENTS : DataComponentTypes.ENCHANTMENTS, builder.build());
        }
        return new Parsed(fromStack(t, stack), null);
    }

    /** Eine Ware aus einem fertigen Muster-Stack: Name mit allen Eigenschaften und die Suchbegriffe. */
    public static ItemSpec fromStack(String text, ItemStack stack) {
        Item item = stack.getItem();
        String path = Registries.ITEM.getId(item).getPath();

        PotionContentsComponent potion = stack.get(DataComponentTypes.POTION_CONTENTS);
        if (potion != null && potion.potion().isPresent()) {
            double factor = item == Items.LINGERING_POTION ? 0.25 : item == Items.TIPPED_ARROW ? 0.125 : 1.0;
            List<StatusEffectInstance> effects = potion.potion().get().value().getEffects();
            String detail = effects.isEmpty() ? "" : " (" + roman(effects.getFirst().getAmplifier() + 1)
                + (effects.getFirst().getDuration() > 20 ? ", " + time((int) Math.round(effects.getFirst().getDuration() * factor / 20.0)) : "") + ")";
            Set<String> q = new LinkedHashSet<>();
            if (!effects.isEmpty()) q.add(word(effects.getFirst().getEffectType().value().getName().getString()));
            q.add(word(path));
            q.add(stack.getName().getString().toLowerCase(Locale.ROOT));
            if (!effects.isEmpty()) q.add(effects.getFirst().getEffectType().value().getName().getString().toLowerCase(Locale.ROOT));
            q.add(path.replace('_', ' '));
            q.add(path);
            return new ItemSpec(text, stack, ItemRecognizer.key(stack), stack.getName().getString() + detail, new ArrayList<>(q));
        }

        ItemEnchantmentsComponent enchants = stack.get(DataComponentTypes.STORED_ENCHANTMENTS);
        if (enchants == null || enchants.isEmpty()) enchants = stack.get(DataComponentTypes.ENCHANTMENTS);
        if (enchants != null && !enchants.isEmpty()) {
            List<String> parts = new ArrayList<>();
            String first = null;
            for (var e : enchants.getEnchantmentEntries()) {
                String n = e.getKey().value().description().getString();
                if (first == null) first = n;
                parts.add(n + (e.getKey().value().getMaxLevel() > 1 ? " " + roman(e.getIntValue()) : ""));
            }
            Set<String> q = new LinkedHashSet<>();
            if (item == Items.ENCHANTED_BOOK && first != null) q.add(word(first));
            q.add(word(path));
            if (item == Items.ENCHANTED_BOOK && first != null) q.add(first.toLowerCase(Locale.ROOT));
            q.add(path.replace('_', ' '));
            q.add(path);
            return new ItemSpec(text, stack, ItemRecognizer.key(stack), item.getName().getString() + " (" + String.join(", ", parts) + ")",
                new ArrayList<>(q));
        }
        return of(item);
    }

    // ------------------------------------------------------------------ Deutsche Namen

    private static final Map<String, String> ITEM_ALIASES = Map.ofEntries(
        Map.entry("trank", "potion"), Map.entry("wurftrank", "splash_potion"), Map.entry("verweiltrank", "lingering_potion"),
        Map.entry("pfeil", "tipped_arrow"), Map.entry("buch", "enchanted_book"), Map.entry("verzaubertes_buch", "enchanted_book"),
        Map.entry("splash", "splash_potion"), Map.entry("lingering", "lingering_potion"), Map.entry("book", "enchanted_book"));

    /** Deutsche Wirkungsnamen -> Effekt- bzw. Trank-ID. */
    private static final Map<String, String> EFFECT_ALIASES = Map.ofEntries(
        Map.entry("stärke", "strength"), Map.entry("staerke", "strength"),
        Map.entry("schnelligkeit", "speed"), Map.entry("geschwindigkeit", "speed"),
        Map.entry("sprungkraft", "jump_boost"), Map.entry("sprung", "jump_boost"),
        Map.entry("feuerresistenz", "fire_resistance"), Map.entry("feuerschutz", "fire_resistance"),
        Map.entry("heilung", "instant_health"), Map.entry("sofortheilung", "instant_health"),
        Map.entry("schaden", "instant_damage"), Map.entry("sofortschaden", "instant_damage"),
        Map.entry("regeneration", "regeneration"), Map.entry("unsichtbarkeit", "invisibility"),
        Map.entry("nachtsicht", "night_vision"), Map.entry("wasseratmung", "water_breathing"),
        Map.entry("gift", "poison"), Map.entry("vergiftung", "poison"),
        Map.entry("schwäche", "weakness"), Map.entry("schwaeche", "weakness"),
        Map.entry("langsamkeit", "slowness"), Map.entry("sanfter_fall", "slow_falling"), Map.entry("langsamer_fall", "slow_falling"),
        Map.entry("glück", "luck"), Map.entry("glueck", "luck"),
        Map.entry("schildkrötenmeister", "turtle_master"), Map.entry("schildkroetenmeister", "turtle_master"),
        Map.entry("windgeladen", "wind_charged"), Map.entry("weben", "weaving"), Map.entry("verschleimt", "oozing"),
        Map.entry("befallen", "infested"));

    /** Deutsche Verzauberungsnamen -> ID. */
    private static final Map<String, String> ENCHANT_ALIASES = Map.ofEntries(
        Map.entry("schärfe", "sharpness"), Map.entry("schaerfe", "sharpness"),
        Map.entry("haltbarkeit", "unbreaking"), Map.entry("reparatur", "mending"),
        Map.entry("schutz", "protection"), Map.entry("feuerschutz", "fire_protection"),
        Map.entry("explosionsschutz", "blast_protection"), Map.entry("schusssicher", "projectile_protection"),
        Map.entry("federfall", "feather_falling"), Map.entry("dornen", "thorns"), Map.entry("atmung", "respiration"),
        Map.entry("wasseraffinität", "aqua_affinity"), Map.entry("wasseraffinitaet", "aqua_affinity"),
        Map.entry("tiefenschreiter", "depth_strider"), Map.entry("frostläufer", "frost_walker"), Map.entry("frostlaeufer", "frost_walker"),
        Map.entry("effizienz", "efficiency"), Map.entry("behutsamkeit", "silk_touch"), Map.entry("glück", "fortune"),
        Map.entry("glueck", "fortune"), Map.entry("plünderung", "looting"), Map.entry("pluenderung", "looting"),
        Map.entry("verbrennung", "fire_aspect"), Map.entry("feueraspekt", "fire_aspect"), Map.entry("rückstoß", "knockback"),
        Map.entry("rueckstoss", "knockback"), Map.entry("bann", "smite"), Map.entry("nemesis_der_gliederfüßer", "bane_of_arthropods"),
        Map.entry("schwungkraft", "sweeping_edge"), Map.entry("stärke", "power"), Map.entry("staerke", "power"),
        Map.entry("schlag", "punch"), Map.entry("flamme", "flame"), Map.entry("unendlichkeit", "infinity"),
        Map.entry("mehrfachschuss", "multishot"), Map.entry("schnellladen", "quick_charge"), Map.entry("durchschuss", "piercing"),
        Map.entry("treue", "loyalty"), Map.entry("sog", "riptide"), Map.entry("entladung", "channeling"), Map.entry("harpune", "impaling"),
        Map.entry("dichte", "density"), Map.entry("bresche", "breach"), Map.entry("windstoß", "wind_burst"), Map.entry("windstoss", "wind_burst"),
        Map.entry("seelenläufer", "soul_speed"), Map.entry("seelenlaeufer", "soul_speed"), Map.entry("huschen", "swift_sneak"),
        Map.entry("köder", "lure"), Map.entry("koeder", "lure"), Map.entry("glück_des_meeres", "luck_of_the_sea"),
        Map.entry("fluch_des_verschwindens", "vanishing_curse"), Map.entry("fluch_der_bindung", "binding_curse"));

    /** Die deutschen Namen zu einer Wirkungs- oder Verzauberungs-ID ("strength" -> "staerke staerke") - fuer Suchfelder. */
    public static String germanNames(String id) {
        StringBuilder sb = new StringBuilder();
        EFFECT_ALIASES.forEach((alias, target) -> {
            if (target.equals(id)) sb.append(alias.replace('_', ' ')).append(' ');
        });
        ENCHANT_ALIASES.forEach((alias, target) -> {
            if (target.equals(id)) sb.append(alias.replace('_', ' ')).append(' ');
        });
        return sb.toString().trim();
    }

    private static final Pattern DURATION =Pattern.compile("^(\\d{1,2})[:.](\\d{2})(min)?$");
    private static final Pattern LEVEL = Pattern.compile("^(\\d{1,2}|i{1,3}|iv|v|vi{0,3}|ix|x)$");

    // ------------------------------------------------------------------ Lesen

    public static Parsed parse(String raw, MinecraftClient mc) {
        String text = raw.trim();
        List<String> tokens = new ArrayList<>();
        for (String t : text.toLowerCase(Locale.ROOT).replace(",", " ").split("\\s+")) if (!t.isBlank()) tokens.add(t);
        if (tokens.isEmpty()) return new Parsed(null, null);

        // Das Item: der laengste Anfang, der eine Item-ID ist ("splash potion" -> splash_potion)
        Item item = null;
        int used = 0;
        for (int n = Math.min(4, tokens.size()); n >= 1 && item == null; n--) {
            String id = String.join("_", tokens.subList(0, n));
            id = ITEM_ALIASES.getOrDefault(id, id);
            Identifier ident = Identifier.tryParse(id.contains(":") ? id : "minecraft:" + id);
            if (ident != null && Registries.ITEM.containsId(ident)) {
                item = Registries.ITEM.get(ident);
                used = n;
            }
        }
        if (item == null || item == Items.AIR) return new Parsed(null, "\"" + text + "\": kein Item erkannt (englische ID, z. B. splash potion, enchanted book, diamond sword)");

        List<String> rest = tokens.subList(used, tokens.size());
        if (rest.isEmpty()) return new Parsed(of(item), null);

        boolean potion = item == Items.POTION || item == Items.SPLASH_POTION || item == Items.LINGERING_POTION || item == Items.TIPPED_ARROW;
        return potion ? potion(text, item, rest) : enchanted(text, item, rest, mc);
    }

    /** Trank: Wirkung, dazu Stufe, Dauer oder "lang". */
    private static Parsed potion(String text, Item item, List<String> rest) {
        int level = -1;
        int seconds = -1;
        boolean longer = false;
        List<String> words = new ArrayList<>();
        for (String t : rest) {
            Matcher d = DURATION.matcher(t);
            if (d.matches()) seconds = Integer.parseInt(d.group(1)) * 60 + Integer.parseInt(d.group(2));
            else if (LEVEL.matcher(t).matches()) level = level(t);
            else if (t.equals("lang") || t.equals("long") || t.equals("verlängert") || t.equals("extended")) longer = true;
            else if (!t.equals("of") && !t.equals("der") && !t.equals("des")) words.add(t);
        }
        String effect = String.join("_", words);
        effect = EFFECT_ALIASES.getOrDefault(effect, effect);
        if (effect.isEmpty()) return new Parsed(null, "\"" + text + "\": welche Wirkung? z. B. strength, stärke, speed");

        double factor = item == Items.LINGERING_POTION ? 0.25 : item == Items.TIPPED_ARROW ? 0.125 : 1.0;
        List<RegistryEntry.Reference<Potion>> matching = new ArrayList<>();
        StringBuilder available = new StringBuilder();
        for (RegistryEntry.Reference<Potion> p : Registries.POTION.streamEntries().toList()) {
            if (!names(p).contains(effect)) continue;
            List<StatusEffectInstance> effects = p.value().getEffects();
            int amp = effects.isEmpty() ? 0 : effects.getFirst().getAmplifier() + 1;
            int dur = effects.isEmpty() ? 0 : (int) Math.round(effects.getFirst().getDuration() * factor / 20.0);
            available.append(available.isEmpty() ? "" : ", ").append(roman(amp)).append(dur > 1 ? " " + time(dur) : "");

            String path = p.registryKey().getValue().getPath();
            if (level > 0 && amp != level) continue;
            if (seconds >= 0 && Math.abs(dur - seconds) > 1) continue;
            if (longer && !path.startsWith("long_")) continue;
            matching.add(p);
        }
        if (available.isEmpty()) return new Parsed(null, "\"" + text + "\": Wirkung \"" + effect.replace('_', ' ') + "\" unbekannt");
        if (matching.isEmpty()) return new Parsed(null, "\"" + text + "\": diese Variante gibt es nicht - moeglich: " + available);

        // Mehrere uebrig (nur die Wirkung angegeben): die normale, nicht die lange oder starke
        RegistryEntry.Reference<Potion> chosen = matching.stream()
            .filter(p -> !p.registryKey().getValue().getPath().startsWith("long_") && !p.registryKey().getValue().getPath().startsWith("strong_"))
            .findFirst().orElse(matching.getFirst());

        ItemStack stack = new ItemStack(item);
        stack.set(DataComponentTypes.POTION_CONTENTS, new PotionContentsComponent(chosen));
        return new Parsed(fromStack(text, stack), null);
    }

    /** Alle Namen, unter denen ein Trank gefunden wird: ID ohne long_/strong_, Effekt-ID, Effekt-Name. */
    private static Set<String> names(RegistryEntry.Reference<Potion> p) {
        Set<String> out = new LinkedHashSet<>();
        String path = p.registryKey().getValue().getPath().replaceFirst("^(long_|strong_)", "");
        out.add(path);
        for (StatusEffectInstance e : p.value().getEffects()) {
            e.getEffectType().getKey().ifPresent(k -> out.add(k.getValue().getPath()));
            out.add(e.getEffectType().value().getName().getString().toLowerCase(Locale.ROOT).replace(' ', '_'));
        }
        return out;
    }

    /** Verzauberungen: "schaerfe 5 haltbarkeit 3 reparatur". Ohne Stufe die hoechste. */
    private static Parsed enchanted(String text, Item item, List<String> rest, MinecraftClient mc) {
        if (mc.world == null) return new Parsed(null, "\"" + text + "\": Verzauberungen lassen sich erst in einer Welt lesen");
        Registry<Enchantment> registry = mc.world.getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT);

        Map<String, RegistryEntry.Reference<Enchantment>> byName = new HashMap<>();
        for (RegistryEntry.Reference<Enchantment> e : registry.streamEntries().toList()) {
            String id = e.registryKey().getValue().getPath();
            byName.put(id, e);
            byName.put(e.value().description().getString().toLowerCase(Locale.ROOT).replace(' ', '_'), e);
        }
        ENCHANT_ALIASES.forEach((alias, id) -> {
            RegistryEntry.Reference<Enchantment> e = byName.get(id);
            if (e != null) byName.putIfAbsent(alias, e);
        });

        Map<RegistryEntry.Reference<Enchantment>, Integer> chosen = new LinkedHashMap<>();
        int i = 0;
        while (i < rest.size()) {
            RegistryEntry.Reference<Enchantment> found = null;
            int len = 0;
            for (int n = Math.min(4, rest.size() - i); n >= 1 && found == null; n--) {
                found = byName.get(String.join("_", rest.subList(i, i + n)));
                if (found != null) len = n;
            }
            if (found == null) return new Parsed(null, "\"" + text + "\": Verzauberung \"" + rest.get(i) + "\" unbekannt");
            i += len;

            int lvl = found.value().getMaxLevel();
            if (i < rest.size() && LEVEL.matcher(rest.get(i)).matches()) lvl = level(rest.get(i++));
            if (lvl < 1 || lvl > 10) return new Parsed(null, "\"" + text + "\": Stufe " + lvl + " passt nicht");
            chosen.put(found, lvl);
        }

        ItemEnchantmentsComponent.Builder builder = new ItemEnchantmentsComponent.Builder(ItemEnchantmentsComponent.DEFAULT);
        chosen.forEach(builder::set);
        ItemStack stack = new ItemStack(item);
        stack.set(item == Items.ENCHANTED_BOOK ? DataComponentTypes.STORED_ENCHANTMENTS : DataComponentTypes.ENCHANTMENTS, builder.build());

        return new Parsed(fromStack(text, stack), null);
    }

    // ------------------------------------------------------------------ Kleinkram

    /**
     * Das laengste Wort, klein, ohne Leerzeichen: "tnt_minecart" -> "minecart", "Fire Resistance" ->
     * "resistance". Bei Gleichstand das hintere - das ist meist das Hauptwort ("splash_potion" -> "potion").
     */
    static String word(String text) {
        String best = "";
        for (String w : text.toLowerCase(Locale.ROOT).split("[_\\s]+")) if (w.length() >= best.length()) best = w;
        return best;
    }

    private static int level(String t) {
        if (Character.isDigit(t.charAt(0))) return Integer.parseInt(t);
        return switch (t) {
            case "i" -> 1;
            case "ii" -> 2;
            case "iii" -> 3;
            case "iv" -> 4;
            case "v" -> 5;
            case "vi" -> 6;
            case "vii" -> 7;
            case "viii" -> 8;
            case "ix" -> 9;
            case "x" -> 10;
            default -> -1;
        };
    }

    private static String roman(int n) {
        return switch (n) {
            case 1 -> "I";
            case 2 -> "II";
            case 3 -> "III";
            case 4 -> "IV";
            case 5 -> "V";
            default -> Integer.toString(n);
        };
    }

    private static String time(int seconds) {
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }
}
