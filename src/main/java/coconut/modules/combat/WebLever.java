package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.entity.SendMovementPacketsEvent;
import coconut.event.events.entity.StartBreakingBlockEvent;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.world.BlockUpdateEvent;
import coconut.event.events.world.TickEvent;
import coconut.iface.IClientPlayerInteractionManager;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import coconut.util.player.Rotations;
import coconut.util.world.OwnWater;
import coconut.util.world.PlacePlan;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import net.minecraft.block.Blocks;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

/**
 * Steckst du in einem Netz und baust selbst einen Block ab, kommt ein Hebel in die Luecke -
 * so kann der Gegner sie nicht zusetzen (frueher {@code lever-in-web} in Auto Replace).
 *
 * <p>Der Hebel kommt am liebsten an die Rueckwand, also an den Block gegenueber der Seite,
 * von der du abgebaut hast; sonst an den Boden, eine Seite oder die Decke. Wie bei Auto
 * Replace gibt es genau einen Klick, und nur einen, der auch durchgeht (siehe
 * {@link PlacePlan}). In eigenes Wasser kommt nie ein Hebel.
 *
 * <p>Steht der Hebel, gilt er fuer Auto Replace als gewoehnlicher Hebel: baut der Gegner ihn
 * ab, kommt er zurueck.
 */
public class WebLever extends Module {
    /** So lange gilt eine Stelle, die du selbst angeschlagen hast, als deine (ms). */
    private static final long OWN_MS = 10_000;

    /** So lange wartet eine Luecke auf ihren Hebel (Ticks). */
    private static final int MEMORY = 40;

    /** Eine Stelle, die du selbst angeschlagen hast: wann, und auf welche Seite du geklickt hast. */
    private record Own(long at, Direction face) {}

    /** Eine Luecke, die einen Hebel bekommen soll. */
    private static final class Gap {
        final Direction clicked;
        int ttl = MEMORY;
        int waitUntil;
        boolean queued;

        Gap(Direction clicked) {
            this.clicked = clicked;
        }
    }

    private final SettingGroup sgAdvanced = settings.createGroup("Erweitert", false);

    private final Setting<Double> range = sgAdvanced.add(new DoubleSetting.Builder()
        .name("range")
        .description("Wie weit die Flaeche, an die der Hebel kommt, von deinen Augen weg sein darf.")
        .defaultValue(4.5)
        .min(1.0)
        .max(6.0)
        .sliderRange(2.0, 6.0)
        .build());

    private final Setting<Boolean> switchToSlot = sgAdvanced.add(new BoolSetting.Builder()
        .name("switch-to-slot")
        .description("Wirklich auf den Platz des Hebels wechseln und dort bleiben, statt unsichtbar hin und zurueck. Gesetzt wird dann erst einen Tick spaeter.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> throughWalls = sgAdvanced.add(new BoolSetting.Builder()
        .name("through-walls")
        .description("Auch durch Waende setzen. Vanilla erlaubt das, viele Server mit Anti-Cheat nicht.")
        .defaultValue(false)
        .build());

    private final Map<BlockPos, Own> own = new HashMap<>();
    private final Map<BlockPos, Gap> gaps = new HashMap<>();

    private int tickCount;
    private boolean warned;

    public WebLever() {
        super(Categories.Combat, "web-lever", "Steckst du im Netz und baust selbst ab, kommt ein Hebel in die Luecke.",
            "lever-in-web");
    }

    @Override
    public void onActivate() {
        own.clear();
        gaps.clear();
        warned = false;
    }

    // ------------------------------------------------------------------ Eigener Abbau

    @EventHandler
    private void onStartBreaking(StartBreakingBlockEvent event) {
        markOwn(event.blockPos, event.direction);
    }

    /** Auch Abbau-Pakete, die ein anderes Modul direkt schickt, sind deine. */
    @EventHandler
    private void onSend(PacketEvent.Send event) {
        if (!(event.packet instanceof PlayerActionC2SPacket packet)) return;

        switch (packet.getAction()) {
            case START_DESTROY_BLOCK -> markOwn(packet.getPos(), packet.getDirection());
            case STOP_DESTROY_BLOCK, ABORT_DESTROY_BLOCK -> markOwn(packet.getPos(), null);
            default -> {
            }
        }
    }

    private void markOwn(BlockPos blockPos, Direction face) {
        BlockPos pos = blockPos.toImmutable();
        Own before = own.get(pos);
        own.put(pos, new Own(System.currentTimeMillis(), face != null || before == null ? face : before.face()));
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;
        tickCount++;

        // Solange du an einem Block baust, ist er deiner - auch wenn das dauert
        if (mc.interactionManager != null && mc.interactionManager.isBreakingBlock()) {
            BlockPos breaking = ((IClientPlayerInteractionManager) mc.interactionManager).coconut$breakingPos();
            if (breaking != null) markOwn(breaking, null);
        }

        long now = System.currentTimeMillis();
        own.values().removeIf(mark -> now - mark.at() > OWN_MS);
        gaps.values().removeIf(gap -> !gap.queued && --gap.ttl <= 0);
    }

    /** Ein eigener Block ist weg, und du steckst im Netz: die Luecke bekommt einen Hebel. */
    @EventHandler
    private void onBlockUpdate(BlockUpdateEvent event) {
        if (mc.player == null || mc.world == null || event.oldState == null || event.correction) return;
        if (event.oldState.isReplaceable() || !event.newState.isReplaceable()) return;
        if (!event.newState.getFluidState().isEmpty()) return;

        // Ein Netz oder ein Hebel ist keine Luecke in der Wand
        if (event.oldState.isOf(Blocks.COBWEB) || event.oldState.isOf(Blocks.LEVER)) return;

        BlockPos pos = event.pos.toImmutable();
        Own mark = own.get(pos);
        if (mark == null || System.currentTimeMillis() - mark.at() > OWN_MS || !inWeb()) return;

        gaps.put(pos, new Gap(mark.face()));
    }

    /** Stecke ich gerade in einem Netz? */
    private boolean inWeb() {
        Box box = mc.player.getBoundingBox();
        BlockPos min = BlockPos.ofFloored(box.minX, box.minY, box.minZ);
        BlockPos max = BlockPos.ofFloored(box.maxX - 1e-7, box.maxY - 1e-7, box.maxZ - 1e-7);

        for (BlockPos pos : BlockPos.iterate(min, max)) {
            if (mc.world.getBlockState(pos).isOf(Blocks.COBWEB)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ Setzen

    /** Nach der Bewegung, direkt vor dem Bewegungspaket - wie bei Auto Replace. */
    @EventHandler(priority = 190)
    private void onSendMovementPre(SendMovementPacketsEvent.Pre event) {
        if (mc.player == null || mc.world == null || mc.currentScreen instanceof HandledScreen<?>) return;

        for (Iterator<Map.Entry<BlockPos, Gap>> it = gaps.entrySet().iterator(); it.hasNext();) {
            Map.Entry<BlockPos, Gap> entry = it.next();
            BlockPos pos = entry.getKey();
            Gap gap = entry.getValue();

            if (gap.queued) continue;

            // Schon wieder zu - von wem auch immer
            if (!mc.world.getBlockState(pos).isReplaceable()) {
                it.remove();
                continue;
            }

            // In eigenes Wasser kommt auf keinen Fall ein Hebel
            if (ownWater(pos)) {
                it.remove();
                continue;
            }

            if (tickCount < gap.waitUntil) continue;

            PlacePlan plan = plan(pos, gap.clicked);
            if (plan == null) continue;

            if (queue(pos, gap, plan)) return;   // einer pro Durchgang
        }
    }

    /**
     * Wohin der Hebel kommt: an die Rueckwand (gegenueber der Seite, von der du abgebaut
     * hast), sonst Boden, Seiten, Decke - die erste Flaeche, die der Server auch annimmt.
     */
    private PlacePlan plan(BlockPos pos, Direction clicked) {
        List<Direction> order = new ArrayList<>();
        if (clicked != null) order.add(clicked.getOpposite());
        order.add(Direction.DOWN);
        for (Direction side : Direction.Type.HORIZONTAL) {
            if (!order.contains(side)) order.add(side);
        }
        if (!order.contains(Direction.UP)) order.add(Direction.UP);

        for (Direction toSupport : order) {
            PlacePlan plan = PlacePlan.of(pos, toSupport, range.get(), throughWalls.get());
            if (plan != null) return plan;
        }
        return null;
    }

    /** @return ob ein Klick eingereiht wurde (bzw. umgegriffen wurde) */
    private boolean queue(BlockPos pos, Gap gap, PlacePlan plan) {
        FindItemResult lever = InvUtils.findInHotbar(Items.LEVER);
        if (!lever.found()) {
            if (!warned) {
                warned = true;
                warning("Keine Hebel in der Hotbar.");
            }
            return false;
        }
        warned = false;

        if (switchToSlot.get() && !InvUtils.holdVisibly(lever.slot())) {
            gap.waitUntil = tickCount + 1;
            return true;
        }

        int slot = lever.slot();
        boolean silent = !switchToSlot.get();
        gap.queued = true;

        Rotations.rotate(Rotations.getYaw(plan.hit()), Rotations.getPitch(plan.hit()), 50, () -> click(pos, gap, plan, slot, silent));
        return true;
    }

    /** Der eine Klick - im Moment des Klicks noch einmal geprueft. Danach ist die Luecke erledigt. */
    private void click(BlockPos pos, Gap gap, PlacePlan plan, int slot, boolean silent) {
        gap.queued = false;
        if (mc.player == null || mc.world == null || gaps.get(pos) != gap) return;

        boolean valid = mc.world.getBlockState(pos).isReplaceable()
            && !ownWater(pos)
            && plan.stillValid(pos, range.get(), throughWalls.get())
            && mc.player.getInventory().getStack(slot).isOf(Items.LEVER);
        if (!valid) return;

        plan.click(slot, silent);
        gaps.remove(pos);
    }

    private boolean ownWater(BlockPos pos) {
        return mc.world.getFluidState(pos).isIn(FluidTags.WATER) && OwnWater.belongsToOwn(pos);
    }

    @Override
    public String getInfoString() {
        return gaps.isEmpty() ? null : gaps.size() + " offen";
    }
}
