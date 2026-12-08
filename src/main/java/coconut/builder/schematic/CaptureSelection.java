package coconut.builder.schematic;

import net.minecraft.util.math.BlockPos;

/** Die zwei Ecken fuer "Capture Snapshot" (/sb capture pos1|pos2|save). */
public final class CaptureSelection {
    private CaptureSelection() {}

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
}
