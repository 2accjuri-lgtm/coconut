package coconut.modules.render.blockesp;

import coconut.Coconut;
import coconut.event.events.render.Render3DEvent;
import coconut.module.Modules;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap.Types;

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
        int chunkX = SectionPos.blockToSectionCoord(Coconut.mc.player.blockPosition().getX());
        int chunkZ = SectionPos.blockToSectionCoord(Coconut.mc.player.blockPosition().getZ());
        return this.x > chunkX + viewDist || this.x < chunkX - viewDist || this.z > chunkZ + viewDist || this.z < chunkZ - viewDist;
    }

    public void render(Render3DEvent event) {
        if (this.blocks != null) {
            // Debris-Farmer laeuft: nur bis 20 Bloecke - weiter weg zeigt der Anti-ESP ohnehin falsche Bloecke
            int limit = coconut.modules.macros.Farmer.espLimit();
            double max = limit > 0 ? (double) limit * limit : Double.MAX_VALUE;
            net.minecraft.world.phys.Vec3 p = Coconut.mc.player.position();
            for (ESPBlock block : this.blocks.values()) {
                if (limit > 0) {
                    double dx = block.x + 0.5 - p.x, dy = block.y + 0.5 - p.y, dz = block.z + 0.5 - p.z;
                    if (dx * dx + dy * dy + dz * dz > max) continue;
                }
                block.render(event);
            }
        }
    }

    public static ESPChunk searchChunk(ChunkAccess chunk, List<Block> blocks) {
        ESPChunk schunk = new ESPChunk(chunk.getPos().x(), chunk.getPos().z());
        if (schunk.shouldBeDeleted()) {
            return schunk;
        }

        MutableBlockPos blockPos = new MutableBlockPos();

        for (int x = chunk.getPos().getMinBlockX(); x <= chunk.getPos().getMaxBlockX(); x++) {
            for (int z = chunk.getPos().getMinBlockZ(); z <= chunk.getPos().getMaxBlockZ(); z++) {
                int height = chunk.getOrCreateHeightmapUnprimed(Types.WORLD_SURFACE).getFirstAvailable(x - chunk.getPos().getMinBlockX(), z - chunk.getPos().getMinBlockZ());

                for (int y = Coconut.mc.level.getMinY(); y < height; y++) {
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
