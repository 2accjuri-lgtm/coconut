package coconut.builder.build;

import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;

/** Ein Soll-Block an einer konkreten Weltposition. */
public record TargetBlock(BlockPos pos, BlockState state) {
}
