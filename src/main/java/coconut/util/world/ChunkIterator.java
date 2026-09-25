package coconut.util.world;

import coconut.Coconut;
import coconut.mixin.ClientChunkManagerAccessor;
import coconut.mixin.ClientChunkMapAccessor;
import java.util.Iterator;
import net.minecraft.world.chunk.Chunk;

public class ChunkIterator implements Iterator<Chunk> {
    private final ClientChunkMapAccessor map = (ClientChunkMapAccessor)(Object)((ClientChunkManagerAccessor)Coconut.mc.world.getChunkManager()).coconut$getChunks();
    private final boolean onlyWithLoadedNeighbours;
    private int i = 0;
    private Chunk chunk;

    public ChunkIterator(boolean onlyWithLoadedNeighbours) {
        this.onlyWithLoadedNeighbours = onlyWithLoadedNeighbours;
        this.getNext();
    }

    private Chunk getNext() {
        Chunk prev = this.chunk;
        this.chunk = null;

        while (this.i < this.map.coconut$getChunks().length()) {
            this.chunk = this.map.coconut$getChunks().get(this.i++);
            if (this.chunk != null && (!this.onlyWithLoadedNeighbours || this.isInRadius(this.chunk))) {
                break;
            }
        }

        return prev;
    }

    private boolean isInRadius(Chunk chunk) {
        int x = chunk.getPos().x;
        int z = chunk.getPos().z;
        return Coconut.mc.world.getChunkManager().isChunkLoaded(x + 1, z)
            && Coconut.mc.world.getChunkManager().isChunkLoaded(x - 1, z)
            && Coconut.mc.world.getChunkManager().isChunkLoaded(x, z + 1)
            && Coconut.mc.world.getChunkManager().isChunkLoaded(x, z - 1);
    }

    @Override
    public boolean hasNext() {
        return this.chunk != null;
    }

    public Chunk next() {
        return this.getNext();
    }
}
