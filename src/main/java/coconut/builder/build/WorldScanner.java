package coconut.builder.build;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.FenceGateBlock;
import net.minecraft.block.HorizontalConnectingBlock;
import net.minecraft.block.LeverBlock;
import net.minecraft.block.TrapdoorBlock;
import net.minecraft.block.WallBlock;
import net.minecraft.state.property.Properties;
import net.minecraft.state.property.Property;
import net.minecraft.world.BlockView;

import java.util.Set;

/** Vergleicht die reale Welt mit dem Soll-Zustand eines {@link TargetBlock}. */
public final class WorldScanner {
    private WorldScanner() {}

    /**
     * Eigenschaften, die sich aus der Umgebung ergeben und beim Setzen nicht waehlbar
     * sind: Treppen-Ecken, Doppelkisten, Schienen-Kurven, Mauerformen, Redstone-
     * Verbindungen, an/aus durch Strom, Repeater-Verzoegerung, Notenblock-Ton ...
     * Die zaehlen beim Vergleich nicht - sonst passte ein Block nie und der Bot
     * wuerde ihn endlos abbauen und neu setzen.
     */
    private static final Set<Property<?>> DERIVED = Set.of(
        // Schienenform zaehlt (siehe RailSim): sie entsteht beim Setzen aus den Nachbarn und bleibt dann -
        // eng nebeneinander laufende Gleise wuerden sonst falsch verbunden und trotzdem als fertig gelten.
        // Kistenart zaehlt auch: einzeln oder Doppelkiste entscheidet sich beim Setzen (geduckt = einzeln).
        Properties.STAIR_SHAPE,
        Properties.NORTH_WALL_SHAPE, Properties.EAST_WALL_SHAPE, Properties.SOUTH_WALL_SHAPE, Properties.WEST_WALL_SHAPE,
        Properties.NORTH_WIRE_CONNECTION, Properties.EAST_WIRE_CONNECTION, Properties.SOUTH_WIRE_CONNECTION,
        Properties.WEST_WIRE_CONNECTION, Properties.POWER, Properties.POWERED, Properties.TRIGGERED, Properties.LIT,
        Properties.ENABLED, Properties.EXTENDED, Properties.SHORT, Properties.LOCKED, Properties.IN_WALL,
        Properties.OCCUPIED, Properties.ATTACHED, Properties.DISARMED, Properties.DELAY, Properties.COMPARATOR_MODE,
        Properties.NOTE, Properties.INSTRUMENT, Properties.DISTANCE_1_7, Properties.PERSISTENT, Properties.BOTTOM,
        Properties.CRAFTING, Properties.MOISTURE, Properties.OPEN, Properties.INVERTED,
        // Ergibt sich von selbst bzw. ist Inhalt, nicht Bauform:
        Properties.DISTANCE_0_7, Properties.SNOWY, Properties.LEVEL_3, Properties.LEVEL_8, Properties.CHARGES,
        Properties.HONEY_LEVEL, Properties.BITES, Properties.HATCH, Properties.STAGE, Properties.THICKNESS,
        Properties.BERRIES, Properties.BLOOM, Properties.SCULK_SENSOR_PHASE, Properties.SHRIEKING,
        Properties.CAN_SUMMON, Properties.CRACKED, Properties.HAS_BOOK, Properties.HAS_RECORD,
        Properties.HAS_BOTTLE_0, Properties.HAS_BOTTLE_1, Properties.HAS_BOTTLE_2,
        Properties.SLOT_0_OCCUPIED, Properties.SLOT_1_OCCUPIED, Properties.SLOT_2_OCCUPIED,
        Properties.SLOT_3_OCCUPIED, Properties.SLOT_4_OCCUPIED, Properties.SLOT_5_OCCUPIED,
        Properties.UNSTABLE, Properties.TILT, Properties.DUSTED);

    /** Diese Bloecke verbinden sich selbst (Chorus, Pilzbloecke, Ranken, Flechten) - Seiten zaehlen nicht. */
    private static final Set<Property<?>> ALL_SIDES = Set.of(
        Properties.NORTH, Properties.EAST, Properties.SOUTH, Properties.WEST, Properties.UP, Properties.DOWN);

    /** Verbindungen von Zaeunen, Glasscheiben, Gittern und Mauern ergeben sich aus den Nachbarn. */
    private static final Set<Property<?>> CONNECTIONS = Set.of(
        Properties.NORTH, Properties.EAST, Properties.SOUTH, Properties.WEST, Properties.UP);

    public static BuildStatus status(BlockView world, TargetBlock target) {
        BlockState current = world.getBlockState(target.pos());
        if (matches(current, target.state())) {
            return adjustClicks(current, target.state()) > 0 ? BuildStatus.ADJUST : BuildStatus.CORRECT;
        }
        if (deadCoralOk(world, target.pos(), current, target.state())) return BuildStatus.CORRECT;
        if (fruitSoilOk(world, target.pos(), current, target.state())) return BuildStatus.CORRECT;
        if (current.isAir() || current.isReplaceable()) return BuildStatus.MISSING;
        return BuildStatus.WRONG_BLOCK;
    }

    /**
     * Fertig an {@code pos}? Wie {@link #matchesFully}, aber eine tote Koralle statt der lebenden
     * zaehlt, solange kein Wasser an ihr ist - eine neue stuerbe dort genauso (Endlos-Reparatur).
     * Kommt das Wasser, gilt sie wieder als falsch und wird ersetzt.
     */
    public static boolean done(BlockView world, net.minecraft.util.math.BlockPos pos, BlockState want) {
        BlockState cur = world.getBlockState(pos);
        return matchesFully(cur, want) || deadCoralOk(world, pos, cur, want) || fruitSoilOk(world, pos, cur, want);
    }

    /**
     * Fruchtfeld einer Kuerbis-/Melonenfarm: Ackerboden ohne Pflanze darauf, neben dem schon ein Stiel steht. Waechst dort
     * eine Frucht, macht Minecraft den Boden zu Erde - Erde gilt dann auch als fertig (sonst "repariert" er die laufende Farm
     * endlos und holt dafuer sogar Erde aus der Kiste: holdout2 MacherPumpkin lauf19, 8 Felder).
     */
    private static boolean fruitSoilOk(BlockView world, net.minecraft.util.math.BlockPos pos, BlockState cur, BlockState want) {
        if (!want.isOf(net.minecraft.block.Blocks.FARMLAND) || !cur.isOf(net.minecraft.block.Blocks.DIRT)) return false;
        net.minecraft.util.math.BlockPos up = pos.up();
        BlockState above = world.getBlockState(up);
        if (!above.isAir() && !above.isOf(net.minecraft.block.Blocks.PUMPKIN) && !above.isOf(net.minecraft.block.Blocks.MELON)) return false;
        for (net.minecraft.util.math.Direction d : net.minecraft.util.math.Direction.Type.HORIZONTAL) {
            Block n = world.getBlockState(up.offset(d)).getBlock();
            if (n == net.minecraft.block.Blocks.PUMPKIN_STEM || n == net.minecraft.block.Blocks.ATTACHED_PUMPKIN_STEM
                || n == net.minecraft.block.Blocks.MELON_STEM || n == net.minecraft.block.Blocks.ATTACHED_MELON_STEM) return true;
        }
        return false;
    }

    private static boolean deadCoralOk(BlockView world, net.minecraft.util.math.BlockPos pos, BlockState cur, BlockState want) {
        Block dead = SpecialBlocks.deadForm(want.getBlock());
        return dead != null && cur.isOf(dead) && !SpecialBlocks.touchesWater(world, pos);
    }

    /** Wie {@link #matches(BlockState, BlockState)} und dazu alle Einstellungen richtig - der Block ist fertig. */
    public static boolean matchesFully(BlockState current, BlockState target) {
        return matches(current, target) && adjustClicks(current, target) == 0;
    }

    /**
     * Wie oft muss man den (schon richtig gesetzten) Block noch anklicken, bis er wie in der
     * Schematic eingestellt ist? Verzoegerung am Verstaerker, Modus am Komparator, Ton am
     * Notenblock, Hebel an/aus, Tageslichtsensor umgedreht, Tuer/Falltuer/Zauntor auf/zu.
     * Beim Setzen kommen diese Bloecke immer in der Grundstellung heraus.
     */
    public static int adjustClicks(BlockState cur, BlockState want) {
        Block b = want.getBlock();
        if (cur.getBlock() != b) return 0;
        int n = 0;
        if (want.contains(Properties.DELAY)) n += Math.floorMod(want.get(Properties.DELAY) - cur.get(Properties.DELAY), 4);
        if (want.contains(Properties.COMPARATOR_MODE) && cur.get(Properties.COMPARATOR_MODE) != want.get(Properties.COMPARATOR_MODE)) n++;
        if (want.contains(Properties.NOTE)) n += Math.floorMod(want.get(Properties.NOTE) - cur.get(Properties.NOTE), 25);
        if (b instanceof LeverBlock && cur.get(Properties.POWERED) != want.get(Properties.POWERED)) n++;
        if (want.contains(Properties.INVERTED) && cur.get(Properties.INVERTED) != want.get(Properties.INVERTED)) n++;
        if (want.contains(Properties.OPEN) && openableByHand(want) && cur.get(Properties.OPEN) != want.get(Properties.OPEN)) n++;
        for (var p : SpecialBlocks.AMOUNTS) {
            if (want.contains(p) && cur.contains(p)) n += Math.max(0, want.get(p) - cur.get(p));
        }
        // Doppelte Stufe: erst eine Haelfte, dann die zweite hineinsetzen
        if (doubleSlab(want) && cur.get(Properties.SLAB_TYPE) != net.minecraft.block.enums.SlabType.DOUBLE) n++;
        return n;
    }

    /** Laesst sich per Hand oeffnen/schliessen? (Eisentuer und -falltuer nur mit Strom) */
    private static boolean openableByHand(BlockState s) {
        Block b = s.getBlock();
        if (b instanceof DoorBlock) return DoorBlock.canOpenByHand(s);
        if (b instanceof TrapdoorBlock) return !s.isOf(Blocks.IRON_TRAPDOOR);
        return b instanceof FenceGateBlock;
    }

    /**
     * Aendert sich der Block beim Anklicken schon auf dem Client (Verstaerker, Komparator,
     * Tueren)? Sonst (Notenblock, Hebel, Tageslichtsensor) erst mit der Antwort des Servers.
     */
    /** Wird durch erneutes Setzen desselben Items eingestellt (Anzahl) statt durch Anklicken mit leerer Hand? */
    public static boolean adjustByAdding(BlockState want) {
        for (var p : SpecialBlocks.AMOUNTS) if (want.contains(p)) return true;
        return doubleSlab(want);
    }

    /** Doppelte Stufe (zwei Haelften in einem Block)? */
    public static boolean doubleSlab(BlockState s) {
        return s.contains(Properties.SLAB_TYPE) && s.get(Properties.SLAB_TYPE) == net.minecraft.block.enums.SlabType.DOUBLE;
    }

    /**
     * Auf welche Flaeche einer schon liegenden Haelfte geklickt werden muss, damit die zweite hineinkommt:
     * untere Stufe von oben, obere von unten. Null = keine halbe Stufe, die zur doppelten werden soll.
     */
    public static net.minecraft.util.math.Direction slabAddFace(BlockState cur, BlockState want) {
        if (!doubleSlab(want) || cur.getBlock() != want.getBlock() || !cur.contains(Properties.SLAB_TYPE)) return null;
        return switch (cur.get(Properties.SLAB_TYPE)) {
            case BOTTOM -> net.minecraft.util.math.Direction.UP;
            case TOP -> net.minecraft.util.math.Direction.DOWN;
            case DOUBLE -> null;
        };
    }

    public static boolean adjustPredicted(BlockState s) {
        Block b = s.getBlock();
        return !(b instanceof LeverBlock) && !s.isOf(Blocks.NOTE_BLOCK) && !s.contains(Properties.INVERTED);
    }

    private static boolean isBamboo(BlockState s) {
        return s.isOf(net.minecraft.block.Blocks.BAMBOO) || s.isOf(net.minecraft.block.Blocks.BAMBOO_SAPLING);
    }

    /** Gleicher Block und gleiche waehlbare Eigenschaften (siehe {@link #DERIVED}). */
    public static boolean matches(BlockState current, BlockState target) {
        return matches(current, target, false);
    }

    /** Wie {@link #matches(BlockState, BlockState)}, kann aber Waterlogging ignorieren
     *  (das wird beim Setzen separat per Wassereimer nachgezogen). */
    public static boolean matches(BlockState current, BlockState target, boolean ignoreWaterlogged) {
        if (SpecialBlocks.samePlant(current.getBlock(), target.getBlock())) return true; // Kelp-Stiel = Kelp
        // Bambus: aus dem Item entsteht auf dem Boden zuerst ein Spross, der von selbst zum Stamm waechst
        if (isBamboo(current) && isBamboo(target)) return true;
        if (SpecialBlocks.sameSoil(current.getBlock(), target.getBlock())) return true;  // Gras = Erde
        // Wasserquelle ueber Seelensand/Magma wird von selbst zur Blasensaeule
        if (current.isOf(net.minecraft.block.Blocks.BUBBLE_COLUMN) && target.isOf(net.minecraft.block.Blocks.WATER)
            && target.getFluidState().isStill()) return true;
        Block block = target.getBlock();
        if (current.getBlock() != block) return false;
        boolean connecting = block instanceof HorizontalConnectingBlock || block instanceof WallBlock;
        boolean selfSides = block instanceof net.minecraft.block.ConnectingBlock || block instanceof net.minecraft.block.MushroomBlock
            || block instanceof net.minecraft.block.VineBlock || block instanceof net.minecraft.block.MultifaceBlock;
        for (Property<?> property : target.getProperties()) {
            if (DERIVED.contains(property)) continue;
            if (selfSides && ALL_SIDES.contains(property)) continue;
            if (SpecialBlocks.AMOUNTS.contains(property)) continue; // Anzahl: siehe adjustClicks (nachsetzen)
            if (property == Properties.SLAB_TYPE && doubleSlab(target)) continue; // halbe zaehlt, zweite kommt nach
            if (property.getName().equals("age")) continue; // Pflanzen wachsen selbst, gesetzt wird Alter 0
            if (connecting && CONNECTIONS.contains(property)) continue;
            if (ignoreWaterlogged && property == Properties.WATERLOGGED) continue;
            // Erste Haelfte einer Doppelkiste steht noch einzeln: die zweite dockt beim Setzen an (siehe PlacementSolver).
            if (property == Properties.CHEST_TYPE && current.contains(property)
                && current.get(Properties.CHEST_TYPE) == net.minecraft.block.enums.ChestType.SINGLE) continue;
            if (!current.contains(property)) return false;
            if (!current.get(property).equals(target.get(property))) return false;
        }
        return true;
    }
}
