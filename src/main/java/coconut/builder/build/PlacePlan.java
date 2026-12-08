package coconut.builder.build;

import net.minecraft.item.Item;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

/**
 * Konkreter Platzierungsplan: gegen welchen Nachbarblock, auf welche Flaeche,
 * mit welchem Trefferpunkt und welcher Blickrichtung geklickt werden muss, damit
 * der gewuenschte (ggf. rotierte) Blockstate entsteht - plus die Folgeaktion.
 * {@code sneak}: der Plan gilt geduckt (an einer Kante, oder der angeklickte Block
 * wuerde sonst selbst reagieren, z.B. eine Kiste aufgehen).
 */
public record PlacePlan(
    BlockPos neighbor,
    Direction face,
    Vec3d hit,
    float yaw,
    float pitch,
    Item placeItem,
    SpecialBlocks.Post post,
    boolean sneak
) {}
