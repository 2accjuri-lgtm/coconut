package coconut.modules.render.blockesp;

import coconut.Coconut;
import coconut.event.events.render.Render3DEvent;
import coconut.module.Modules;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.List;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkSectionPos;
import net.minecraft.util.math.BlockPos.Mutable;
import net.minecraft.world.Heightmap.Type;
import net.minecraft.world.chunk.Chunk;

public class ESPChunk {
    private final int x;
    private final int z;
    public Long2ObjectMap<ESPBlock> blocks;

    public ESPChunk(int x, int z) {
        this.x = x;
        this.z = z;
    }

    public ESPBlock get(int x, int y, int z) {
        return this.blocks == null ? null : this.blocks.get(ESPBlock.getKey(x, y, z));
    }

    public void add(BlockPos blockPos, boolean update) {
        ESPBlock block = new ESPBlock(blockPos.getX(), blockPos.getY(), blockPos.getZ());
        if (this.blocks == null) {
            this.blocks = new Long2ObjectOpenHashMap<>(64);
        }

        this.blocks.put(ESPBlock.getKey(blockPos), block);
        if (update) {
            block.update();
        }
    }

    public void add(BlockPos blockPos) {
        this.add(blockPos, true);
    }

    public void remove(BlockPos blockPos) {
        if (this.blocks != null) {
            ESPBlock block = this.blocks.remove(ESPBlock.getKey(blockPos));
            if (block != null) {
                block.group.remove(block);
            }
        }
    }

    public void update() {
        if (this.blocks != null) {
            for (ESPBlock block : this.blocks.values()) {
                block.update();
            }
        }
    }

    public void update(int x, int y, int z) {
        if (this.blocks != null) {
            ESPBlock block = this.blocks.get(ESPBlock.getKey(x, y, z));
            if (block != null) {
                block.update();
            }
        }
    }

    public int size() {
        return this.blocks == null ? 0 : this.blocks.size();
    }

    public boolean shouldBeDeleted() {
        int viewDist = Modules.get(BlockESP.class).renderDistance.get();
        int chunkX = ChunkSectionPos.getSectionCoord(Coconut.mc.player.getBlockPos().getX());
        int chunkZ = ChunkSectionPos.getSectionCoord(Coconut.mc.player.getBlockPos().getZ());
        return this.x > chunkX + viewDist || this.x < chunkX - viewDist || this.z > chunkZ + viewDist || this.z < chunkZ - viewDist;
    }

    public void render(Render3DEvent event) {
        if (this.blocks != null) {
            for (ESPBlock block : this.blocks.values()) {
                block.render(event);
            }
        }
    }

    public static ESPChunk searchChunk(Chunk chunk, List<Block> blocks) {
        ESPChunk schunk = new ESPChunk(chunk.getPos().x, chunk.getPos().z);
        if (schunk.shouldBeDeleted()) {
            return schunk;
        }

        Mutable blockPos = new Mutable();

        for (int x = chunk.getPos().getStartX(); x <= chunk.getPos().getEndX(); x++) {
            for (int z = chunk.getPos().getStartZ(); z <= chunk.getPos().getEndZ(); z++) {
                int height = chunk.getHeightmap(Type.WORLD_SURFACE).get(x - chunk.getPos().getStartX(), z - chunk.getPos().getStartZ());

                for (int y = Coconut.mc.world.getBottomY(); y < height; y++) {
                    blockPos.set(x, y, z);
                    BlockState bs = chunk.getBlockState(blockPos);
                    if (blocks.contains(bs.getBlock())) {
                        schunk.add(blockPos, false);
                    }
                }
            }
        }

        return schunk;
    }
}
