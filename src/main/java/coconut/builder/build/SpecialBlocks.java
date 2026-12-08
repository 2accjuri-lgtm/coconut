package coconut.builder.build;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FluidBlock;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.state.property.Properties;

import java.util.Map;
import java.util.Set;

/**
 * Bloecke, die man nicht direkt setzen kann, sondern aus einem Grundblock plus
 * Werkzeug-/Eimer-Aktion ableitet: Farmland (Dirt + Hacke), Trampelpfad (Dirt +
 * Schaufel), Waterlogging. Dazu, was gar nicht gebaut wird und welche Bloecke
 * als gleich gelten.
 */
public final class SpecialBlocks {
    private SpecialBlocks() {}

    public enum Post {
        /** Nichts weiter noetig. */
        NONE,
        /** Grundblock mit einer Hacke bearbeiten (-> Farmland). */
        HOE,
        /** Grundblock mit einer Schaufel bearbeiten (-> Trampelpfad). */
        SHOVEL,
        /** Nach dem Setzen mit Wassereimer fluten (waterlogged). */
        WATERLOG,
        /** Kessel mit dem Eimer {@code postItem} fuellen (Wasser, Lava, Pulverschnee). */
        FILL,
        /** Blumentopf mit der Pflanze {@code postItem} bestuecken. */
        POT
    }

    /**
     * Was gesetzt werden muss und welche Folgeaktion den Zielblock erzeugt. {@code postItem}:
     * das Item fuer FILL/POT (Eimer bzw. Pflanze), sonst null.
     */
    public record Recipe(Item placeItem, Post post, Item postItem) {
        public Recipe(Item placeItem, Post post) { this(placeItem, post, null); }
    }

    /**
     * Mengen-Eigenschaften: mehrere Stueck in einem Block (Meeresgurken, Kerzen, Eier,
     * Schneeschichten, Bluetenblaetter ...). Gesetzt wird immer 1 Stueck; weitere kommen
     * durch erneutes Setzen desselben Items in denselben Block dazu.
     */
    public static final java.util.List<net.minecraft.state.property.IntProperty> AMOUNTS = java.util.List.of(
        Properties.PICKLES, Properties.CANDLES, Properties.EGGS, Properties.LAYERS, Properties.FLOWER_AMOUNT,
        Properties.SEGMENT_AMOUNT);

    /** Wie viele Stueck stecken laut Zustand in diesem Block (1 ohne Mengen-Eigenschaft)? */
    public static int amount(BlockState s) {
        for (var p : AMOUNTS) if (s.contains(p)) return s.get(p);
        if (WorldScanner.doubleSlab(s)) return 2; // doppelte Stufe = zwei Stufen-Items
        return 1;
    }

    /**
     * Stiel -> Spitze. Kelp, Ranken usw. bestehen aus einem Spitzen- und einem
     * Stielblock, die das Spiel selbst umwandelt, sobald darueber etwas waechst -
     * gesetzt wird immer das Spitzen-Item, und beide gelten als gleich.
     */
    private static final Map<Block, Block> STEM_TO_TIP = Map.of(
        Blocks.KELP_PLANT, Blocks.KELP,
        Blocks.TWISTING_VINES_PLANT, Blocks.TWISTING_VINES,
        Blocks.WEEPING_VINES_PLANT, Blocks.WEEPING_VINES,
        Blocks.CAVE_VINES_PLANT, Blocks.CAVE_VINES);

    /** Entsteht von selbst oder laesst sich nicht setzen - wird nicht gebaut. */
    private static final Set<Block> NOT_BUILDABLE = Set.of(
        Blocks.BUBBLE_COLUMN, Blocks.PISTON_HEAD, Blocks.MOVING_PISTON, Blocks.FIRE, Blocks.SOUL_FIRE,
        Blocks.NETHER_PORTAL, Blocks.END_PORTAL, Blocks.END_GATEWAY,
        // Im Survival nicht zu bekommen bzw. nur im Kreativmodus setzbar
        Blocks.COMMAND_BLOCK, Blocks.CHAIN_COMMAND_BLOCK, Blocks.REPEATING_COMMAND_BLOCK, Blocks.STRUCTURE_BLOCK,
        Blocks.STRUCTURE_VOID, Blocks.JIGSAW, Blocks.BARRIER, Blocks.LIGHT, Blocks.BEDROCK, Blocks.SPAWNER,
        Blocks.TRIAL_SPAWNER, Blocks.VAULT, Blocks.END_PORTAL_FRAME, Blocks.REINFORCED_DEEPSLATE,
        Blocks.BUDDING_AMETHYST, Blocks.PETRIFIED_OAK_SLAB, Blocks.TEST_BLOCK, Blocks.TEST_INSTANCE_BLOCK);

    public static Recipe recipeFor(BlockState target) {
        Block block = tip(target.getBlock());

        if (block == Blocks.FARMLAND) return new Recipe(Items.DIRT, Post.HOE);
        if (block == Blocks.DIRT_PATH) return new Recipe(Items.DIRT, Post.SHOVEL);
        if (block == Blocks.WATER) return new Recipe(Items.WATER_BUCKET, Post.NONE);
        if (block == Blocks.LAVA) return new Recipe(Items.LAVA_BUCKET, Post.NONE);
        // Gefuellte Kessel: leeren Kessel setzen, dann mit dem Eimer fuellen
        if (block == Blocks.WATER_CAULDRON) return new Recipe(Items.CAULDRON, Post.FILL, Items.WATER_BUCKET);
        if (block == Blocks.LAVA_CAULDRON) return new Recipe(Items.CAULDRON, Post.FILL, Items.LAVA_BUCKET);
        if (block == Blocks.POWDER_SNOW_CAULDRON) return new Recipe(Items.CAULDRON, Post.FILL, Items.POWDER_SNOW_BUCKET);
        // Bepflanzter Blumentopf: Topf setzen, Pflanze hineinsetzen
        if (block instanceof net.minecraft.block.FlowerPotBlock pot && block != Blocks.FLOWER_POT) {
            Item plant = pot.getContent().asItem();
            if (plant != Items.AIR) return new Recipe(Items.FLOWER_POT, Post.POT, plant);
        }

        Item item = block.asItem();
        if (target.contains(Properties.WATERLOGGED) && target.get(Properties.WATERLOGGED)) {
            return new Recipe(item, Post.WATERLOG);
        }
        return new Recipe(item, Post.NONE);
    }

    /**
     * Was an dieser Stelle tatsaechlich gesetzt wird - oder null, wenn nichts. Eine Blasensaeule ist
     * eine Wasserquelle ueber Seelensand/Magma: gesetzt wird die Quelle, die Saeule entsteht dann
     * von selbst (und gilt als gleich, siehe {@link WorldScanner#matches}).
     */
    public static BlockState toBuild(BlockState state) {
        if (state.isOf(Blocks.BUBBLE_COLUMN)) return Blocks.WATER.getDefaultState();
        return isBuildable(state) ? state : null;
    }

    /**
     * Soll dieser Block ueberhaupt gebaut werden? Nein bei Fliesswasser/-lava (entsteht
     * aus der Quelle), Blasensaeulen, Kolbenkoepfen, Feuer, Portalen und allem ohne Item.
     */
    public static boolean isBuildable(BlockState state) {
        Block block = state.getBlock();
        if (NOT_BUILDABLE.contains(block)) return false;
        if (block instanceof FluidBlock) return state.getFluidState().isStill();
        Item item = recipeFor(state).placeItem();
        return item != null && item != Items.AIR;
    }

    /**
     * Angewachsener Kuerbis-/Melonenstiel -> normaler Stiel. Den angewachsenen macht das Spiel
     * selbst, sobald eine Frucht waechst; setzen laesst sich nur der normale (per Kerne).
     */
    private static final Map<Block, Block> ATTACHED_TO_STEM = Map.of(
        Blocks.ATTACHED_PUMPKIN_STEM, Blocks.PUMPKIN_STEM,
        Blocks.ATTACHED_MELON_STEM, Blocks.MELON_STEM);

    /** Stiel auf seine Spitze abbilden (angewachsener Stiel auf den normalen), alles andere bleibt. */
    public static Block tip(Block block) {
        Block b = ATTACHED_TO_STEM.getOrDefault(block, block);
        return STEM_TO_TIP.getOrDefault(b, b);
    }

    /**
     * Gras und Erde gelten als gleich: Gras waechst von selbst auf Erde, und Gras unter einem
     * Block wird von selbst zu Erde - der Bot wuerde sonst endlos "reparieren".
     */
    public static boolean sameSoil(Block a, Block b) {
        return (a == Blocks.GRASS_BLOCK || a == Blocks.DIRT) && (b == Blocks.GRASS_BLOCK || b == Blocks.DIRT);
    }

    /**
     * Ausloeser: Bloecke, die beim Setzen Maschinen in Gang bringen koennen (Observer melden jede
     * Aenderung, Stromquellen schalten Kolben). Die kommen erst, wenn ringsum alles steht.
     */
    public static boolean isTrigger(BlockState s) {
        Block b = s.getBlock();
        return b == Blocks.OBSERVER || b == Blocks.REDSTONE_BLOCK || b == Blocks.REDSTONE_TORCH
            || b == Blocks.REDSTONE_WALL_TORCH || b == Blocks.LEVER || b == Blocks.DAYLIGHT_DETECTOR
            || b == Blocks.TARGET || b instanceof net.minecraft.block.ButtonBlock
            || b instanceof net.minecraft.block.AbstractPressurePlateBlock;
    }

    /** Stiel/Spitze derselben Pflanze? Dann zaehlt es als richtig, egal welcher Teil und welches Alter. */
    public static boolean samePlant(Block a, Block b) {
        Block ta = tip(a);
        return ta == tip(b) && (STEM_TO_TIP.containsValue(ta) || ATTACHED_TO_STEM.containsValue(ta));
    }

    // ------------------------------------------------------------------ Abhaengigkeiten (fuer den Planer)

    /**
     * Was beim Setzen zuerst entsteht (bevor Hacke, Eimer oder Pflanze dran sind): Erde fuer
     * Ackerboden/Trampelpfad, leerer Kessel, leerer Topf - sonst der Zielblock selbst.
     */
    public static BlockState baseState(BlockState want) {
        Recipe r = recipeFor(want);
        return switch (r.post()) {
            case HOE, SHOVEL -> Blocks.DIRT.getDefaultState();
            case FILL -> Blocks.CAULDRON.getDefaultState();
            case POT -> Blocks.FLOWER_POT.getDefaultState();
            default -> want;
        };
    }

    /**
     * Zweiter Teil eines Doppelblocks (obere Tuerhaelfte, oberer Teil hoher Pflanzen, Kopfteil
     * des Betts): der entsteht beim Setzen des ersten Teils von selbst. Liefert die Position des
     * ersten Teils - oder null, wenn der Block selbst gesetzt wird.
     */
    public static net.minecraft.util.math.BlockPos primaryPart(BlockState s, net.minecraft.util.math.BlockPos pos) {
        if (s.contains(Properties.DOUBLE_BLOCK_HALF)
            && s.get(Properties.DOUBLE_BLOCK_HALF) == net.minecraft.block.enums.DoubleBlockHalf.UPPER) {
            return pos.down();
        }
        if (s.contains(Properties.BED_PART) && s.get(Properties.BED_PART) == net.minecraft.block.enums.BedPart.HEAD
            && s.contains(Properties.HORIZONTAL_FACING)) {
            return pos.offset(s.get(Properties.HORIZONTAL_FACING).getOpposite());
        }
        return null;
    }

    /**
     * Tote Form einer lebenden Koralle (Block, Pflanze, Faecher) - {@code brain_coral_block} ->
     * {@code dead_brain_coral_block}; sonst null. Lebende Korallen sterben 3-5 s nach dem Setzen,
     * wenn dann kein Wasser an ihnen ist.
     */
    public static Block deadForm(Block b) {
        net.minecraft.util.Identifier id = net.minecraft.registry.Registries.BLOCK.getId(b);
        if (!id.getPath().contains("coral") || id.getPath().startsWith("dead_")) return null;
        net.minecraft.util.Identifier dead = net.minecraft.util.Identifier.of(id.getNamespace(), "dead_" + id.getPath());
        return net.minecraft.registry.Registries.BLOCK.containsId(dead) ? net.minecraft.registry.Registries.BLOCK.get(dead) : null;
    }

    /** Lebende Koralle, die ohne Wasser abstirbt? */
    public static boolean needsWater(BlockState s) {
        return deadForm(s.getBlock()) != null;
    }

    /** Ist an der Zelle Wasser (selbst durchnaesst oder ein Nachbar) - so prueft es die Koralle? */
    public static boolean touchesWater(net.minecraft.world.BlockView world, net.minecraft.util.math.BlockPos pos) {
        if (world.getFluidState(pos).isIn(net.minecraft.registry.tag.FluidTags.WATER)
            && !(world.getBlockState(pos).getBlock() instanceof FluidBlock)) return true;
        for (net.minecraft.util.math.Direction d : net.minecraft.util.math.Direction.values()) {
            if (world.getFluidState(pos.offset(d)).isIn(net.minecraft.registry.tag.FluidTags.WATER)) return true;
        }
        return false;
    }

    /** Faellt herunter, wenn darunter nichts ist (Sand, Kies, Betonpulver, Amboss ...)? */
    public static boolean falls(BlockState s) {
        return s.getBlock() instanceof net.minecraft.block.FallingBlock;
    }
}
