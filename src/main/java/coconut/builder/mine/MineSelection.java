package coconut.builder.mine;

import net.minecraft.util.math.BlockPos;

/** Die zwei Ecken des Abbaubereichs (/sb mine pos1|pos2, GUI-Reiter "Abbau"). */
public final class MineSelection {
    private MineSelection() {}

    private static BlockPos pos1;
    private static BlockPos pos2;

    public static void setPos1(BlockPos p) { pos1 = p.toImmutable(); }
    public static void setPos2(BlockPos p) { pos2 = p.toImmutable(); }
    public static BlockPos pos1() { return pos1; }
    public static BlockPos pos2() { return pos2; }
    public static boolean complete() { return pos1 != null && pos2 != null; }

    public static void clear() {
        pos1 = null;
        pos2 = null;
    }

    /** Groesse "x × y × z" oder null, solange eine Ecke fehlt. */
    public static int[] size() {
        if (!complete()) return null;
        return new int[] {Math.abs(pos1.getX() - pos2.getX()) + 1, Math.abs(pos1.getY() - pos2.getY()) + 1,
            Math.abs(pos1.getZ() - pos2.getZ()) + 1};
    }
}
