package coconut.util.world;

import coconut.Coconut;
import coconut.util.player.InvUtils;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

/**
 * Ein Setz-Klick, der so auch beim Server durchgeht: auf die Flaeche eines Nachbarblocks, die
 * voll und fest ist (sonst landet der Block woanders), die beim Anklicken nichts oeffnet, die
 * dir zugewandt ist, in Reichweite liegt und - ohne {@code throughWalls} - frei sichtbar ist.
 * Genau das rechnet auch ein Anti-Cheat nach.
 *
 * <p>Auto Replace und Web Lever setzen damit ihren einen Klick.
 *
 * @param support der Nachbarblock, auf den geklickt wird
 * @param side    die angeklickte Flaeche (zeigt vom Nachbarn zur Zielstelle)
 * @param hit     Mitte dieser Flaeche - dorthin wird geschaut
 */
public record PlacePlan(BlockPos support, Direction side, Vec3d hit) {
    /** Die Richtung von der Zielstelle zum angeklickten Nachbarn. */
    public Direction toSupport() {
        return side.getOpposite();
    }

    /**
     * Taugt der Nachbar in dieser Richtung fuer den Klick? {@code null}, wenn nicht.
     *
     * @param range Reichweite bis zur Flaeche (Augen bis Flaechenmitte)
     */
    public static PlacePlan of(BlockPos pos, Direction toSupport, double range, boolean throughWalls) {
        MinecraftClient mc = Coconut.mc;
        BlockPos support = pos.offset(toSupport);
        Direction side = toSupport.getOpposite();
        BlockState state = mc.world.getBlockState(support);

        if (state.isReplaceable() || !state.getFluidState().isEmpty()) return null;
        if (BlockUtils.isClickable(state.getBlock())) return null;
        if (!state.isSideSolidFullSquare(mc.world, support, side)) return null;

        Vec3d hit = Vec3d.ofCenter(support).add(side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);
        return facesYou(support, side, hit, range, throughWalls) ? new PlacePlan(support, side, hit) : null;
    }

    /** Die naechste taugliche Nachbarflaeche, oder {@code null}. */
    public static PlacePlan nearest(BlockPos pos, double range, boolean throughWalls) {
        PlacePlan best = null;
        double bestDistance = Double.MAX_VALUE;

        for (Direction toSupport : Direction.values()) {
            PlacePlan plan = of(pos, toSupport, range, throughWalls);
            if (plan == null) continue;

            double distance = Coconut.mc.player.getEyePos().squaredDistanceTo(plan.hit());
            if (distance < bestDistance) {
                best = plan;
                bestDistance = distance;
            }
        }

        return best;
    }

    /** Ist diese Flaeche (noch) klickbar - etwa im Moment des Klicks nachgeprueft? */
    public boolean stillValid(BlockPos pos, double range, boolean throughWalls) {
        return of(pos, toSupport(), range, throughWalls) != null;
    }

    /** Klicken - mit {@code silent} kurz auf den Platz und gleich wieder zurueck. */
    public void click(int slot, boolean silent) {
        if (silent) InvUtils.swap(slot, true);
        BlockUtils.interact(new BlockHitResult(hit, side, support, false), Hand.MAIN_HAND, true);
        if (silent) InvUtils.swapBack();
    }

    private static boolean facesYou(BlockPos support, Direction side, Vec3d hit, double range, boolean throughWalls) {
        MinecraftClient mc = Coconut.mc;
        Vec3d eyes = mc.player.getEyePos();
        Vec3d toEyes = eyes.subtract(hit);

        // Auf eine Flaeche, die von dir wegzeigt, kann man nicht klicken
        if (toEyes.x * side.getOffsetX() + toEyes.y * side.getOffsetY() + toEyes.z * side.getOffsetZ() <= 0.02) return false;
        if (eyes.distanceTo(hit) > range) return false;
        if (throughWalls) return true;

        // Knapp in den Nachbarn hinein zielen: der Strahl muss genau ihn auf dieser Flaeche treffen
        Vec3d inside = hit.subtract(side.getOffsetX() * 0.05, side.getOffsetY() * 0.05, side.getOffsetZ() * 0.05);
        BlockHitResult result = mc.world.raycast(new RaycastContext(
            eyes, inside, RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player));

        return result.getType() == HitResult.Type.BLOCK && result.getBlockPos().equals(support) && result.getSide() == side;
    }
}
