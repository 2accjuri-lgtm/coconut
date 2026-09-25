package coconut.util.world;

import coconut.Coconut;
import coconut.mixin.MinecraftClientAccessor;
import coconut.util.player.Rotations;
import net.minecraft.block.BlockState;
import net.minecraft.block.FluidFillable;
import net.minecraft.block.LeverBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

/**
 * Wasser setzen, waehrend der Kopf in einem Hebel steckt.
 *
 * <p>Der Eimer zielt nicht wie ein Blockklick: der Server wirft seinen eigenen Strahl aus
 * den Augen und setzt das Wasser vor die erste Flaeche, die er trifft. Steckt der Kopf in
 * einem Hebelblock, trifft dieser Strahl oft den Hebel selbst - dann landet das Wasser
 * nirgends. Mit Lever Protect sieht der eigene Client den Hebel aber nicht, zeigt das
 * Wasser trotzdem an, und es ist Geisterwasser. Ohne Lever Protect klappt der Rechtsklick
 * stattdessen den Hebel um.
 *
 * <p>Darum wird hier gezielt: Ziel ist die Flaeche, die man ansieht, als waere der Hebel
 * Luft. Gesucht wird ein Blickwinkel auf genau diese Flaeche, der am echten Hebel vorbei
 * geht - und mit genau diesem Winkel geht der Eimer raus. Der Server trifft dann dieselbe
 * Flaeche, und das Wasser steht dort, wo man hinsieht.
 */
public final class LeverWater {
    /** Fuer eine Rechnung die Hebel-Form erzwingen: TRUE = unsichtbar, FALSE = echt, null = wie das Modul sagt. */
    public static final ThreadLocal<Boolean> SHAPE_OVERRIDE = new ThreadLocal<>();

    /** Raster der Punkte, die auf der Zielflaeche probiert werden (pro Richtung). */
    private static final int GRID = 9;

    private LeverWater() {}

    /**
     * Aus {@code MinecraftClient.doItemUse}: uebernimmt den Rechtsklick, wenn es noetig ist.
     *
     * @return ob der Klick hier erledigt wurde und Vanilla nichts mehr tun soll
     */
    public static boolean tryUse() {
        MinecraftClient mc = Coconut.mc;
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return false;
        if (!mc.player.getMainHandStack().isOf(Items.WATER_BUCKET)) return false;

        Vec3d eyes = mc.player.getEyePos();
        if (!(mc.world.getBlockState(BlockPos.ofFloored(eyes)).getBlock() instanceof LeverBlock)) return false;

        double reach = mc.player.getBlockInteractionRange();
        Vec3d look = mc.player.getRotationVec(1.0F);

        // Was man ansieht, wenn der Hebel Luft waere - dort soll das Wasser hin
        BlockHitResult wanted = raycast(eyes, look, reach, true);
        if (wanted.getType() != HitResult.Type.BLOCK) return false;

        // Trifft der echte Strahl schon dieselbe Flaeche, ist nichts zu tun - ausser den Hebel
        // nicht umzuklappen, falls das Fadenkreuz auf ihm liegt
        BlockHitResult real = raycast(eyes, look, reach, false);
        if (sameFace(real, wanted)) {
            if (!(mc.crosshairTarget instanceof BlockHitResult cross) || !(mc.world.getBlockState(cross.getBlockPos()).getBlock() instanceof LeverBlock)) return false;
            use(mc.player.getYaw(), mc.player.getPitch());
            return true;
        }

        Vec3d aim = findClearAim(eyes, look, reach, target(wanted));
        if (aim != null) use((float) Rotations.getYaw(aim), (float) Rotations.getPitch(aim));
        // Nirgends frei: dann wenigstens ehrlich - der Client rechnet wie der Server, kein Geisterwasser
        else use(mc.player.getYaw(), mc.player.getPitch());
        return true;
    }

    /**
     * Ein Punkt, ueber den das Wasser im Zielblock landet und den der echte Strahl erreicht.
     *
     * <p>Das Wasser kommt in den Block vor der getroffenen Flaeche. In denselben Zielblock
     * fuehrt also jede Flaeche, die an ihn grenzt - die angesehene Wand, aber auch Decke,
     * Boden und Seitenwaende. Verdeckt der Hebel die angesehene Wand ganz (der Kopf steckt
     * ja mitten in seinem Block), geht es oft ueber eine Seitenwand. Genommen wird der Punkt,
     * der am naechsten an der Blickrichtung liegt.
     */
    private static Vec3d findClearAim(Vec3d eyes, Vec3d look, double reach, BlockPos target) {
        Vec3d best = null;
        double bestDot = -2.0;

        for (Direction toFace : Direction.values()) {
            BlockPos neighbour = target.offset(toFace);
            Direction side = toFace.getOpposite();
            Vec3d center = Vec3d.ofCenter(neighbour).add(side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);

            // Zwei Achsen, die in der Flaeche liegen
            Direction.Axis normal = side.getAxis();
            Vec3d u = normal == Direction.Axis.X ? new Vec3d(0, 1, 0) : new Vec3d(1, 0, 0);
            Vec3d v = normal == Direction.Axis.Z ? new Vec3d(0, 1, 0) : new Vec3d(0, 0, 1);

            for (int i = 0; i < GRID; i++) {
                for (int j = 0; j < GRID; j++) {
                    double a = (i + 0.5) / GRID - 0.5;
                    double b = (j + 0.5) / GRID - 0.5;
                    Vec3d point = center.add(u.multiply(a * 0.9)).add(v.multiply(b * 0.9));

                    Vec3d dir = point.subtract(eyes).normalize();
                    double dot = dir.dotProduct(look);
                    if (dot <= bestDot) continue;

                    BlockHitResult hit = raycast(eyes, dir, reach, false);
                    if (hit.getType() != HitResult.Type.BLOCK || !target(hit).equals(target)) continue;

                    best = point;
                    bestDot = dot;
                }
            }
        }
        return best;
    }

    /** Den Eimer mit diesem Blickwinkel benutzen - der Server rechnet mit genau dem. */
    private static void use(float yaw, float pitch) {
        MinecraftClient mc = Coconut.mc;
        ((MinecraftClientAccessor) mc).coconut$setItemUseCooldown(4);

        Rotations.rotate(yaw, pitch, 100, () -> {
            float oldYaw = mc.player.getYaw();
            float oldPitch = mc.player.getPitch();
            mc.player.setYaw(yaw);
            mc.player.setPitch(pitch);
            // Auch der eigene Client rechnet den Eimer mit echter Hebelform - sonst waere es
            // wieder Geisterwasser
            SHAPE_OVERRIDE.set(false);
            try {
                if (mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND).isAccepted()) mc.player.swingHand(Hand.MAIN_HAND);
            } finally {
                SHAPE_OVERRIDE.remove();
                mc.player.setYaw(oldYaw);
                mc.player.setPitch(oldPitch);
            }
        });
    }

    /** Strahl wie beim Eimer - {@code ignoreLevers}: Hebel sind Luft. */
    private static BlockHitResult raycast(Vec3d eyes, Vec3d dir, double reach, boolean ignoreLevers) {
        SHAPE_OVERRIDE.set(ignoreLevers);
        try {
            return Coconut.mc.world.raycast(new RaycastContext(eyes, eyes.add(dir.multiply(reach)),
                RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, Coconut.mc.player));
        } finally {
            SHAPE_OVERRIDE.remove();
        }
    }

    /** Wohin der Eimer das Wasser setzen wuerde - gleicher Zielblock heisst gleicher Treffer. */
    private static boolean sameFace(BlockHitResult hit, BlockHitResult wanted) {
        if (hit.getType() != HitResult.Type.BLOCK) return false;
        return target(hit).equals(target(wanted));
    }

    private static BlockPos target(BlockHitResult hit) {
        BlockState state = Coconut.mc.world.getBlockState(hit.getBlockPos());
        return state.getBlock() instanceof FluidFillable ? hit.getBlockPos() : hit.getBlockPos().offset(hit.getSide());
    }
}
