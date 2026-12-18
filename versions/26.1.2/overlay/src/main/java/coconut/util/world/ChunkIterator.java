package coconut.util.world;

import coconut.Coconut;
import coconut.mixin.ClientChunkManagerAccessor;
import coconut.mixin.ClientChunkMapAccessor;
import java.util.Iterator;
import net.minecraft.world.level.chunk.ChunkAccess;

public class ChunkIterator implements Iterator<ChunkAccess> {
    private final ClientChunkMapAccessor map = (ClientChunkMapAccessor)(Object)((ClientChunkManagerAccessor)Coconut.mc.level.getChunkSource()).coconut$getChunks();
    private final boolean onlyWithLoadedNeighbours;
    private int i = 0;
    private ChunkAccess chunk;

    public ChunkIterator(boolean onlyWithLoadedNeighbours) {
        this.onlyWithLoadedNeighbours = onlyWithLoadedNeighbours;
        this.getNext();
    }

    private ChunkAccess getNext() {
        ChunkAccess prev = this.chunk;
        this.chunk = null;

        while (this.i < this.map.coconut$getChunks().length()) {
            this.chunk = this.map.coconut$getChunks().get(this.i++);
            if (this.chunk != null && (!this.onlyWithLoadedNeighbours || this.isInRadius(this.chunk))) {
                break;
            }
        }

        return prev;
    }

    private boolean isInRadius(ChunkAccess chunk) {
        int x = chunk.getPos().x();
        int z = chunk.getPos().z();
        return Coconut.mc.level.getChunkSource().hasChunk(x + 1, z)
            && Coconut.mc.level.getChunkSource().hasChunk(x - 1, z)
            && Coconut.mc.level.getChunkSource().hasChunk(x, z + 1)
            && Coconut.mc.level.getChunkSource().hasChunk(x, z - 1);
    }

    @Override
    public boolean hasNext() {
        return this.chunk != null;
    }

    public ChunkAccess next() {
        return this.getNext();
    }
}
