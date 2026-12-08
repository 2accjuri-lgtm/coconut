package coconut.builder.mine;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;

import java.util.Locale;
import java.util.Set;

/**
 * Werkzeuge beim Abbauen: welches fuer welchen Block (3x3-Spitzhacke, Schaufel fuer Erde/Sand/Kies,
 * sonst das schnellste), nie ein Werkzeug bis zum Zerbrechen benutzen, und Muell wegwerfen.
 */
public final class MineTools {
    private MineTools() {}

    /**
     * Haltbarkeits-Schutz des Nutzers (Client-Mod/Server): ab diesem Rest laesst er das Werkzeug nicht mehr abbauen - der
     * Bot schlug dann ins Leere und hing. Mending-Werkzeuge bleiben deshalb schon darueber liegen (und werden repariert).
     */
    public static final int DURABILITY_GUARD = 100;
    /** Puffer ueber dem Schutz: ein 3x3-Schlag kostet bis zu 9 Haltbarkeit. */
    private static final int GUARD_MARGIN = 15;

    /**
     * Resthaltbarkeit, unter der ein Werkzeug liegen bleibt: 3 % (mindestens 5 Schlaege) und ueber dem Haltbarkeits-Schutz
     * (bei schwachen Werkzeugen hoechstens die halbe Haltbarkeit). Mending-Werkzeuge werden dort repariert ({@link AutoMend}).
     */
    public static int reserve(ItemStack s) {
        int r = Math.max(5, s.getMaxDamage() * 3 / 100);
        return Math.max(r, Math.min(DURABILITY_GUARD + GUARD_MARGIN, s.getMaxDamage() / 2));
    }

    /** Darf das Werkzeug noch benutzt werden (geht nicht gleich kaputt)? */
    public static boolean usable(ItemStack s) {
        return !s.isDamageable() || s.getMaxDamage() - s.getDamage() > reserve(s);
    }

    /** Nennt Name oder Beschreibung "3x3" (oder "Hammer")? So heissen solche Spitzhacken auf Servern meist. */
    public static boolean looks3x3(ItemStack s) {
        if (!s.isIn(ItemTags.PICKAXES)) return false;
        if (mentions3x3(s.getName().getString())) return true;
        LoreComponent lore = s.get(DataComponentTypes.LORE);
        if (lore != null) {
            for (Text t : lore.lines()) if (mentions3x3(t.getString())) return true;
        }
        return false;
    }

    private static boolean mentions3x3(String text) {
        String t = text.toLowerCase(Locale.ROOT);
        return t.contains("3x3") || t.contains("3×3") || t.contains("3 x 3") || t.contains("hammer");
    }

    /**
     * Inventarslot der 3x3-Spitzhacke: eine, die sich so nennt - sonst die schnellste Spitzhacke.
     * Nur brauchbare (nicht fast kaputte). -1 = keine.
     */
    public static int find3x3(PlayerInventory inv, BlockState state) {
        int named = -1, best = -1;
        float bestSpeed = 0;
        for (int i = 0; i < inv.getMainStacks().size(); i++) {
            ItemStack s = inv.getStack(i);
            if (!s.isIn(ItemTags.PICKAXES) || !usable(s)) continue;
            if (named < 0 && looks3x3(s)) named = i;
            float sp = s.getMiningSpeedMultiplier(state);
            if (sp > bestSpeed) { bestSpeed = sp; best = i; }
        }
        return named >= 0 ? named : best;
    }

    /**
     * Die 3x3-Spitzhacke, auch wenn sie gerade zu abgenutzt ist: eine, die sich so nennt, sonst die schnellste
     * Spitzhacke. -1 = keine.
     */
    public static int find3x3Any(PlayerInventory inv, BlockState state) {
        int best = -1;
        float bestSpeed = 0;
        for (int i = 0; i < inv.getMainStacks().size(); i++) {
            ItemStack s = inv.getStack(i);
            if (!s.isIn(ItemTags.PICKAXES)) continue;
            if (looks3x3(s)) return i;
            float sp = s.getMiningSpeedMultiplier(state);
            if (sp > bestSpeed) { bestSpeed = sp; best = i; }
        }
        return best;
    }

    /**
     * Mit welchem Slot {@code state} abgebaut wird (-1 = mit der Hand/egal):
     * <ul>
     *   <li>Erde, Sand, Kies & Co.: Schaufel, wenn eine da ist (die 3x3-Spitzhacke nimmt die nicht mit).</li>
     *   <li>3x3-Modus und die Flaeche passt in den Bereich: die 3x3-Spitzhacke fuer Stein & Co.</li>
     *   <li>sonst das schnellste Werkzeug - eine als 3x3 erkannte Spitzhacke nur, wenn es nichts anderes
     *       gibt (sie baeute ueber den Bereich hinaus ab).</li>
     * </ul>
     */
    public static int chooseSlot(PlayerInventory inv, BlockState state, boolean grid3, boolean patchFits) {
        if (state.isIn(BlockTags.SHOVEL_MINEABLE)) {
            int shovel = fastest(inv, state, s -> s.isIn(ItemTags.SHOVELS));
            if (shovel >= 0) return shovel;
        }
        if (grid3 && patchFits && state.isIn(BlockTags.PICKAXE_MINEABLE)) {
            int p = find3x3(inv, state);
            if (p >= 0) return p;
        }
        int other = fastest(inv, state, s -> !looks3x3(s));
        if (other >= 0) return other;
        return fastest(inv, state, s -> true);
    }

    /**
     * Platz fuer "mit der Hand" (kein Werkzeug noetig, keins passt - Kies ohne Schaufel): leer oder etwas ohne
     * Haltbarkeit. Nie die 3x3-Spitzhacke (naehme die Steine ringsum mit, auch ausserhalb) und nie ein fast
     * verbrauchtes Werkzeug (der Haltbarkeits-Schutz liesse nicht abbauen). Hotbar zuerst, -1 = keiner.
     */
    public static int handSlot(PlayerInventory inv) {
        int fallback = -1;
        for (int i = 0; i < inv.getMainStacks().size(); i++) {
            ItemStack s = inv.getStack(i);
            if (s.isEmpty()) return i;
            if (fallback < 0 && !s.isDamageable()) fallback = i;
        }
        return fallback;
    }

    /** Abbau-Muell (Bruchstein, Erde, Kies ...) - alles andere, was beim Abbauen faellt, ist aufhebenswert. */
    public static boolean isJunk(ItemStack s) {
        return JUNK.contains(s.getItem());
    }

    /** Geht {@code state} mit einer (brauchbaren) Schaufel weg, die im Inventar liegt? */
    public static boolean shovelFor(PlayerInventory inv, BlockState state) {
        return state.isIn(BlockTags.SHOVEL_MINEABLE) && fastest(inv, state, s -> s.isIn(ItemTags.SHOVELS)) >= 0;
    }

    /**
     * Block zum Fuellen einer fehlenden Mitte (3x3-Tunnel): Abbau-Muell, den die 3x3-Spitzhacke mitnimmt
     * (Bruchstein, Stein, Tiefenschiefer, Netherrack ...) - nie etwas Wertvolles. null = keiner.
     */
    public static Item fillItem(PlayerInventory inv) {
        for (int i = 0; i < inv.getMainStacks().size(); i++) {
            ItemStack s = inv.getStack(i);
            if (!JUNK.contains(s.getItem()) || !(s.getItem() instanceof net.minecraft.item.BlockItem bi)) continue;
            BlockState st = bi.getBlock().getDefaultState();
            if (st.isIn(BlockTags.PICKAXE_MINEABLE) && !(bi.getBlock() instanceof net.minecraft.block.FallingBlock)
                && st.isFullCube(net.minecraft.world.EmptyBlockView.INSTANCE, net.minecraft.util.math.BlockPos.ORIGIN)) return s.getItem();
        }
        return null;
    }

    /** Schnellstes brauchbares Werkzeug mit Abbaufaktor > 1 (Hotbar bei Gleichstand bevorzugt), -1 = keins. */
    private static int fastest(PlayerInventory inv, BlockState state, java.util.function.Predicate<ItemStack> ok) {
        int best = -1;
        float bestSpeed = 1f;
        for (int i = 0; i < inv.getMainStacks().size(); i++) {
            ItemStack s = inv.getStack(i);
            if (s.isEmpty() || !usable(s) || !ok.test(s)) continue;
            float sp = s.getMiningSpeedMultiplier(state);
            if (sp > bestSpeed || (sp == bestSpeed && best >= 9 && i < 9)) { best = i; bestSpeed = sp; }
        }
        return best;
    }

    /** Slot im Inventar-Bildschirm des Spielers (Hotbar liegt dort hinten). */
    public static int screenSlot(int invSlot) {
        return invSlot < 9 ? 36 + invSlot : invSlot;
    }

    // ------------------------------------------------------------------ Muell

    /** Was beim Abbauen massenhaft anfaellt und weg darf. */
    private static final Set<Item> JUNK = Set.of(
        Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.STONE, Items.DEEPSLATE, Items.DIRT, Items.COARSE_DIRT,
        Items.ROOTED_DIRT, Items.GRAVEL, Items.SAND, Items.RED_SAND, Items.ANDESITE, Items.DIORITE, Items.GRANITE,
        Items.TUFF, Items.CALCITE, Items.NETHERRACK, Items.BLACKSTONE, Items.BASALT, Items.SMOOTH_BASALT,
        Items.END_STONE, Items.MUD, Items.DRIPSTONE_BLOCK, Items.POINTED_DRIPSTONE, Items.FLINT);
    /** Davon bleibt ein Stapel - zum Ueberbruecken von Hoehlen und fuer Hilfsbloecke. */
    private static final Set<Item> KEEP_ONE = Set.of(Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.DIRT, Items.NETHERRACK);

    /** Taugt der Stapel zum Ueberbruecken (davon bleibt beim Wegwerfen und Verkaufen der groesste)? */
    public static boolean bridgeMaterial(ItemStack s) {
        return KEEP_ONE.contains(s.getItem());
    }

    /**
     * Einen Stapel Muell wegwerfen (wie Strg+Q im Inventar). Der groesste Stapel eines Bau-tauglichen
     * Blocks bleibt. true = einer flog raus.
     */
    public static boolean dropOneJunk(ClientPlayerEntity player) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.interactionManager == null) return false;
        PlayerInventory inv = player.getInventory();
        int keep = -1, keepCount = 0;
        for (int i = 0; i < inv.getMainStacks().size(); i++) {
            ItemStack s = inv.getStack(i);
            if (KEEP_ONE.contains(s.getItem()) && s.getCount() > keepCount) { keep = i; keepCount = s.getCount(); }
        }
        for (int i = inv.getMainStacks().size() - 1; i >= 0; i--) {
            ItemStack s = inv.getStack(i);
            if (i == keep || s.isEmpty() || !JUNK.contains(s.getItem())) continue;
            if (i == inv.getSelectedSlot()) continue; // nicht das, was er gerade haelt
            mc.interactionManager.clickSlot(player.playerScreenHandler.syncId, screenSlot(i), 1, SlotActionType.THROW, player);
            player.networkHandler.sendPacket(new CloseHandledScreenC2SPacket(player.playerScreenHandler.syncId));
            return true;
        }
        return false;
    }
}
