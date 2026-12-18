package coconut.modules.combat;

import net.minecraft.world.phys.Vec3;
import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import coconut.util.world.BlockUtils;
import coconut.util.world.OwnWater;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.FluidState;

/**
 * Setzt fremdes Wasser mit einem Hebel zu.
 *
 * <p>Ein Hebel verdraengt eine Wasserquelle, ohne selbst Wasser aufzunehmen - damit ist
 * geflutetes Gelaende schneller trocken als mit dem Eimer. Wasser, das man selbst gesetzt
 * hat, bleibt stehen - auf keinen Fall kommt dort ein Hebel hinein. Das gilt ohne Schalter:
 * eigene Quellen und alles Wasser, das aus ihnen fliesst, werden nie angefasst. Was eigenes
 * Wasser ist, weiss {@link OwnWater} - es laeuft auch, solange dieses Modul aus ist.
 *
 * <p>Sind die Hebel alle, kommt Obsidian hinein. Weil Obsidian ein voller Block ist, geht
 * das nur, wenn keine Hitbox (auch nicht die eigene) im Weg steht - solche Stellen werden
 * gar nicht erst versucht. Und jede Stelle bekommt genau einen Versuch: nimmt der Server
 * den Block nicht an, wird dort nicht weiter Obsidian verschossen.
 */
public class AutoDrain extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgAdvanced = this.settings.createGroup("Erweitert", false);

    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
        .name("range")
        .description("Reichweite, in der nach Wasser gesucht wird.")
        .defaultValue(4.5)
        .min(1.0)
        .max(6.0)
        .sliderRange(1.0, 6.0)
        .build());

    private final Setting<Boolean> switchToSlot = sgGeneral.add(new BoolSetting.Builder()
        .name("switch-to-slot")
        .description("Wirklich auf den Platz des Items wechseln und dort bleiben, statt unsichtbar hin und zurueck. Sieht legitimer aus, gesetzt wird dann erst einen Tick spaeter.")
        .defaultValue(false)
        .build());

    private final Setting<Integer> delay = sgAdvanced.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks zwischen zwei Hebeln.")
        .defaultValue(2)
        .min(0)
        .max(20)
        .sliderRange(0, 10)
        .build());

    /** So lange gilt eine Stelle als schon mit Obsidian versucht (ms). */
    private static final long OBSIDIAN_TRIED_MS = 5 * 60_000;

    /** Stellen, an denen schon einmal Obsidian versucht wurde, mit Zeitpunkt (ms). */
    private final Map<BlockPos, Long> obsidianTried = new HashMap<>();

    private int ticks;
    private boolean warned;

    private final Setting<Boolean> onlySingle = sgGeneral.add(new BoolSetting.Builder()
        .name("only-single")
        .description("Nur einzeln stehende Quellen (1x1) zusetzen, keine Seen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> onlySources = sgAdvanced.add(new BoolSetting.Builder()
        .name("only-sources")
        .description("Nur Quellbloecke zusetzen, fliessendes Wasser in Ruhe lassen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> throughWalls = sgAdvanced.add(new BoolSetting.Builder()
        .name("through-walls")
        .description("Auch durch Waende setzen. Vanilla erlaubt das, viele Server mit Anti-Cheat nicht.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> chatInfo = sgAdvanced.add(new BoolSetting.Builder()
        .name("chat-info")
        .description("Melden, wenn keine Hebel (und kein Obsidian) mehr da sind.")
        .defaultValue(true)
        .build());

    public AutoDrain() {
        super(Categories.Combat, "auto-drain", "Setzt fremdes Wasser mit Hebeln zu.");
    }

    @Override
    public void onActivate() {
        ticks = 0;
        warned = false;
        obsidianTried.clear();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        obsidianTried.values().removeIf(at -> System.currentTimeMillis() - at > OBSIDIAN_TRIED_MS);

        if (mc.player == null || mc.level == null || mc.screen != null) return;

        if (++ticks < delay.get()) return;
        ticks = 0;

        // Hebel zuerst - Obsidian nur, wenn keine mehr da sind
        FindItemResult item = InvUtils.findInHotbar(stack -> stack.getItem() instanceof BlockItem block && block.getBlock() == Blocks.LEVER);
        boolean obsidian = !item.found();
        if (obsidian) item = InvUtils.findInHotbar(Items.OBSIDIAN);

        if (!item.found()) {
            if (chatInfo.get() && !warned) {
                warned = true;
                warning("Keine Hebel und kein Obsidian in der Hotbar.");
            }
            return;
        }

        warned = false;

        BlockPos target = findWater(obsidian);
        if (target == null) return;

        // Mit switch-to-slot erst umgreifen - gesetzt wird im naechsten Durchgang
        if (switchToSlot.get() && !InvUtils.holdVisibly(item.slot())) return;

        boolean placed = BlockUtils.place(target, item, true, 50, true, true, !switchToSlot.get());
        if (placed && obsidian) obsidianTried.put(target, System.currentTimeMillis());
    }

    /**
     * Steht die Quelle fuer sich allein? Sobald waagrecht daneben noch Wasser liegt, ist es
     * ein See oder ein Strom - da bringt ein einzelner Hebel nichts.
     */
    private boolean isSingle(BlockPos pos) {
        for (net.minecraft.core.Direction side : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            if (!mc.level.getFluidState(pos.relative(side)).isEmpty()) return false;
        }

        return true;
    }

    /**
     * Naechster Wasserblock in Reichweite, der nicht von mir stammt. Fuer Obsidian nur
     * Stellen, die noch keinen Versuch hatten und an denen keine Hitbox im Weg ist - ein
     * Hebel hat keine Kollision, dem ist das gleich.
     */
    private BlockPos findWater(boolean obsidian) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        double max = range.get();
        int r = (int) Math.ceil(max);
        BlockPos origin = mc.player.blockPosition();

        for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-r, -r, -r), origin.offset(r, r, r))) {
            FluidState fluid = mc.level.getFluidState(pos);
            if (fluid.isEmpty() || !fluid.is(FluidTags.WATER)) continue;
            if (onlySources.get() && !fluid.isSource()) continue;
            if (onlySingle.get() && !isSingle(pos)) continue;
            if (!mc.level.getBlockState(pos).getFluidState().isEmpty() && !mc.level.getBlockState(pos).canBeReplaced()) continue;
            if (obsidian && (obsidianTried.containsKey(pos) || !BlockUtils.canPlaceBlock(pos, true, Blocks.OBSIDIAN))) continue;

            double distance = mc.player.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos));
            if (distance > max * max || distance >= bestDistance) continue;

            // Durch Waende nimmt ein Server mit Anti-Cheat den Klick meist nicht an
            if (!throughWalls.get() && !BlockUtils.hasLineOfSight(pos)) continue;
            // Eigenes Wasser - und was aus ihm fliesst - bleibt auf jeden Fall stehen
            if (OwnWater.belongsToOwn(pos)) continue;

            best = pos.immutable();
            bestDistance = distance;
        }

        return best;
    }
}
