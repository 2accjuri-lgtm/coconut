package coconut.util.world;

import coconut.Coconut;
import coconut.event.EventHandler;
import coconut.event.events.game.GameLeftEvent;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.world.BlockUpdateEvent;
import coconut.event.events.world.TickEvent;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Welches Wasser hast du selbst gesetzt? Auto Drain und Auto Replace fragen hier nach -
 * und beide duerfen eigenes Wasser auf keinen Fall zusetzen.
 *
 * <p>Laeuft immer mit, unabhaengig davon, welche Module an sind: sonst waere Wasser, das
 * du bei ausgeschaltetem Auto Drain gesetzt hast, nach dem Einschalten fremd.
 *
 * <p>Drei Wege, die sich ergaenzen:
 * <ul>
 *   <li><b>Zeitfenster:</b> Eine Quelle, die wenige Ticks um den eigenen Eimer herum in der
 *       Naehe auftaucht, ist deine (so taucht die Vorhersage des eigenen Clients auf).</li>
 *   <li><b>Zielblock:</b> Beim Eimer wird wie im Vanilla-Code nachgerechnet, wohin das Wasser
 *       geht. Taucht dort in den naechsten Sekunden eine Quelle auf, ist sie deine - auch wenn
 *       sie erst mit dem Server kommt, etwa bei hohem Ping.</li>
 *   <li><b>Unendliches Wasser:</b> Eine neue Quelle neben einer eigenen ist auch deine.</li>
 * </ul>
 *
 * <p>Verschwindet eigenes Wasser, bleibt es noch kurz eigenes - nimmt der Server etwas
 * zurueck und setzt es gleich wieder, soll das nicht als fremd gelten.
 */
public final class OwnWater {
    /** So lange bleibt eigenes Wasser eigenes (ms). */
    private static final long OWN_MS = 30 * 60_000;

    /** So lange nach dem Verschwinden gilt die Stelle noch als deine (ms). */
    private static final long GONE_GRACE_MS = 5_000;

    /** So lange wartet ein Eimer-Ziel auf sein Wasser (ms) - deckt auch hohen Ping ab. */
    private static final long EXPECT_MS = 3_000;

    /** Eine Quelle, die so viele Ticks vor oder nach dem eigenen Eimer auftaucht, ist die eigene. */
    private static final int WINDOW_TICKS = 2;

    /** So nah muss eine Quelle sein, um ueber das Zeitfenster als die eigene zu gelten. */
    private static final double WINDOW_DISTANCE = 7.0;

    /** Wie weit fliessendes Wasser zu seiner Quelle zurueckverfolgt wird (Bloecke). */
    private static final int FLOW_RANGE = 8;

    /** Eigenes Wasser: Stelle -> gueltig bis (ms). */
    private static final Map<BlockPos, Long> OWN = new ConcurrentHashMap<>();

    /** Wohin der eigene Eimer zielte: Stelle -> gueltig bis (ms). */
    private static final Map<BlockPos, Long> EXPECTED = new ConcurrentHashMap<>();

    /** Eben aufgetauchte Quellen in deiner Naehe, mit Tick. */
    private static final Map<BlockPos, Integer> FRESH = new ConcurrentHashMap<>();

    private static int tickCount;
    private static int lastBucketTick = Integer.MIN_VALUE / 2;

    private OwnWater() {}

    public static void init() {
        Coconut.EVENTS.subscribe(OwnWater.class);
    }

    // ------------------------------------------------------------------ Abfragen

    /** Ist an dieser Stelle eigenes Wasser (oder war es eben noch)? */
    public static boolean isOwn(BlockPos pos) {
        Long until = OWN.get(pos);
        return until != null && until >= System.currentTimeMillis();
    }

    /**
     * Gehoert das Wasser an dieser Stelle zu deinem? Eine Quelle muss selbst deine sein;
     * fliessendes Wasser zaehlt, sobald es mit einer eigenen Quelle verbunden ist - im
     * Zweifel lieber deins als fremd.
     */
    public static boolean belongsToOwn(BlockPos pos) {
        Minecraft mc = Coconut.mc;
        if (isOwn(pos)) return true;
        if (mc.level == null) return false;

        FluidState fluid = mc.level.getFluidState(pos);
        if (fluid.isEmpty() || !fluid.is(FluidTags.WATER) || fluid.isSource()) return false;

        // Durch das verbundene Wasser zurueck zu einer eigenen Quelle
        Set<BlockPos> seen = new HashSet<>();
        Queue<BlockPos> open = new ArrayDeque<>();
        open.add(pos.immutable());
        seen.add(pos.immutable());

        while (!open.isEmpty() && seen.size() < 512) {
            BlockPos current = open.poll();
            if (isOwn(current)) return true;

            for (Direction side : Direction.values()) {
                BlockPos next = current.relative(side);
                if (seen.contains(next) || next.distManhattan(pos) > FLOW_RANGE * 2) continue;
                if (Math.abs(next.getX() - pos.getX()) > FLOW_RANGE || Math.abs(next.getZ() - pos.getZ()) > FLOW_RANGE) continue;
                if (!mc.level.getFluidState(next).is(FluidTags.WATER)) continue;

                seen.add(next);
                open.add(next);
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ Beobachten

    @EventHandler
    private static void onTick(TickEvent.Pre event) {
        tickCount++;

        long now = System.currentTimeMillis();
        FRESH.values().removeIf(tick -> tickCount - tick > WINDOW_TICKS);
        EXPECTED.values().removeIf(until -> until < now);
        OWN.values().removeIf(until -> until < now);
    }

    @EventHandler
    private static void onGameLeft(GameLeftEvent event) {
        OWN.clear();
        EXPECTED.clear();
        FRESH.clear();
    }

    @EventHandler
    private static void onBlockUpdate(BlockUpdateEvent event) {
        Minecraft mc = Coconut.mc;
        if (mc.player == null || event.oldState == null) return;

        BlockPos pos = event.pos.immutable();
        boolean wasSource = isSource(event.oldState.getFluidState());
        boolean isSource = isSource(event.newState.getFluidState());
        long now = System.currentTimeMillis();

        if (wasSource && !isSource) {
            // Nicht sofort vergessen - kommt es gleich wieder, bleibt es deins
            OWN.computeIfPresent(pos, (p, until) -> Math.min(until, now + GONE_GRACE_MS));
            return;
        }
        if (!isSource || wasSource) return;

        if (OWN.containsKey(pos) || EXPECTED.containsKey(pos) || besideOwn(pos)) {
            OWN.put(pos, now + OWN_MS);
            return;
        }

        if (mc.player.getEyePosition().distanceTo(Vec3.atCenterOf(pos)) <= WINDOW_DISTANCE) {
            // Kam der eigene Eimer gerade eben schon raus, ist es sicher die eigene Quelle
            if (tickCount - lastBucketTick <= WINDOW_TICKS) OWN.put(pos, now + OWN_MS);
            else FRESH.put(pos, tickCount);
        }
    }

    /** Der eigene Eimer geht raus: alles, was eben aufgetaucht ist, ist deins - und dort, wo er hinzielt. */
    @EventHandler
    private static void onSend(PacketEvent.Send event) {
        Minecraft mc = Coconut.mc;
        if (!(event.packet instanceof ServerboundUseItemPacket packet) || mc.player == null) return;

        // Nach dem Setzen haelt man (im Ueberleben) schon den leeren Eimer
        ItemStack hand = mc.player.getItemInHand(packet.getHand());
        if (!hand.is(Items.WATER_BUCKET) && !hand.is(Items.BUCKET)) return;

        lastBucketTick = tickCount;
        long now = System.currentTimeMillis();
        FRESH.forEach((pos, tick) -> {
            if (tickCount - tick <= WINDOW_TICKS) OWN.put(pos, now + OWN_MS);
        });

        expectTarget(packet.getYRot(), packet.getXRot());
    }

    /**
     * Wohin geht das Wasser? Nachgerechnet wie im Eimer selbst: Strahl ohne Fluessigkeiten,
     * dann in den getroffenen Block (wenn er Wasser aufnimmt) oder davor. Beide Stellen
     * werden vorgemerkt - lieber eine zu viel als das eigene Wasser fuer fremd halten.
     */
    private static void expectTarget(float yaw, float pitch) {
        Minecraft mc = Coconut.mc;
        if (mc.level == null) return;

        Vec3 eyes = mc.player.getEyePosition();
        Vec3 end = eyes.add(Vec3.directionFromRotation(pitch, yaw).scale(mc.player.blockInteractionRange()));
        BlockHitResult hit = mc.level.clip(new ClipContext(
            eyes, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, mc.player));
        if (hit.getType() != HitResult.Type.BLOCK) return;

        long until = System.currentTimeMillis() + EXPECT_MS;
        BlockPos hitPos = hit.getBlockPos().immutable();
        BlockState state = mc.level.getBlockState(hitPos);

        EXPECTED.put(hitPos.relative(hit.getDirection()), until);
        if (state.getBlock() instanceof LiquidBlockContainer || state.canBeReplaced()) EXPECTED.put(hitPos, until);
    }

    private static boolean besideOwn(BlockPos pos) {
        for (Direction side : Direction.Plane.HORIZONTAL) {
            if (isOwn(pos.relative(side))) return true;
        }
        return false;
    }

    private static boolean isSource(FluidState fluid) {
        return !fluid.isEmpty() && fluid.isSource() && fluid.is(FluidTags.WATER);
    }
}
