package coconut.modules.render;

import coconut.Coconut;
import coconut.event.EventHandler;
import coconut.modules.macros.AncientFarmer;
import coconut.event.events.render.Render3DEvent;
import coconut.event.events.world.BlockUpdateEvent;
import coconut.event.events.world.ChunkDataEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.ColorSetting;
import coconut.setting.Setting;
import coconut.util.render.color.SettingColor;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;

import static coconut.modules.render.AncientSpotSearch.HEIGHT;
import static coconut.modules.render.AncientSpotSearch.MAX_Y;
import static coconut.modules.render.AncientSpotSearch.MIN_Y;

public class AncientSpotFinder extends Module {
    private static final int CHUNK_WIDTH = 16;
    private static final int SEARCH_RADIUS_CHUNKS = 4;
    private static final int SEARCH_WIDTH = (2 * SEARCH_RADIUS_CHUNKS + 1) * CHUNK_WIDTH;

    private final Setting<SettingColor> outlineColor = settings.getDefaultGroup().add(new ColorSetting.Builder()
        .name("outline-color")
        .description("Farbe der Umrandung fuer gefundene Bereiche.")
        .defaultValue(new SettingColor(255, 170, 60))
        .build());

    private final Long2ObjectMap<int[]> chunks = new Long2ObjectOpenHashMap<>();
    private final AncientSpotTracker tracker = new AncientSpotTracker();
    private final int[] searchColumns = new int[SEARCH_WIDTH * SEARCH_WIDTH];
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private ClientLevel scannedWorld;
    private ChunkPos center;
    private boolean searchDirty;

    public AncientSpotFinder() {
        super(Categories.Render, "ancient-spot-finder",
            "Markiert im Nether Bereiche ab 10x10x5 ohne Luft oder Lava auf Y %d bis %d."
                .formatted(MIN_Y, MAX_Y), "ancient");
        autoSubscribe = false;
        Coconut.EVENTS.subscribe(this);
    }

    public List<AABB> spots(ClientLevel world) {
        if (scannedWorld == null || scannedWorld != world) return List.of();
        List<AABB> result = new ArrayList<>();
        for (var spot : tracker.visible()) result.add(box(spot));
        // A visited box stays hidden, but the farmer can still adopt it when already inside.
        var here = tracker.visitedAt(this::isPlayerInside);
        if (here != null) result.add(box(here));
        return result;
    }

    public boolean surveyReady(ClientLevel world, ChunkPos playerChunk) {
        return world == scannedWorld && playerChunk.equals(center) && !searchDirty
            && chunks.containsKey(playerChunk.pack());
    }

    private static AABB box(AncientSpotSearch.Spot spot) {
        return new AABB(spot.x(), spot.y(), spot.z(), spot.maxX(), spot.y() + HEIGHT, spot.maxZ());
    }

    private void reset(ClientLevel world) {
        chunks.clear();
        tracker.clear();
        center = null;
        scannedWorld = world;
        searchDirty = false;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        boolean forFarmer = AncientFarmer.wantsSpots();
        if (!isActive() && !forFarmer) {
            if (scannedWorld != null) reset(null);
            return;
        }
        ClientLevel world = mc.level;
        if (world != scannedWorld) reset(world);
        if (world == null || mc.player == null || !world.dimension().equals(Level.NETHER)) return;

        tracker.update(this::hasLoadedChunk, this::isPlayerInside);

        ChunkPos playerChunk = mc.player.chunkPosition();
        if (!playerChunk.equals(center)) {
            center = playerChunk;
            searchDirty = true;
            chunks.long2ObjectEntrySet().removeIf(entry -> {
                long key = entry.getLongKey();
                return Math.abs(ChunkPos.getX(key) - center.x()) > SEARCH_RADIUS_CHUNKS
                    || Math.abs(ChunkPos.getZ(key) - center.z()) > SEARCH_RADIUS_CHUNKS;
            });
        }

        // One chunk may be dirtied each tick while mining. Leave budget for fresh terrain.
        int scanBudget = forFarmer ? 2 : 1;
        for (int i = 0; i < scanBudget; i++) {
            LevelChunk next = findChunkToScan(world);
            if (next == null) {
                if (searchDirty) discoverSpots();
                return;
            }
            chunks.put(next.getPos().pack(), scan(world, next));
            searchDirty = true;
        }
    }

    // Pick the closest chunk that needs a scan. Drop any snapshots whose chunks have unloaded.
    private LevelChunk findChunkToScan(ClientLevel world) {
        LevelChunk next = null;
        for (int distance = 0; distance <= SEARCH_RADIUS_CHUNKS; distance++) {
            for (int dz = -distance; dz <= distance; dz++) {
                for (int dx = -distance; dx <= distance; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != distance) continue;
                    int chunkX = center.x() + dx;
                    int chunkZ = center.z() + dz;
                    long key = ChunkPos.pack(chunkX, chunkZ);
                    LevelChunk chunk = world.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
                    if (chunk == null) invalidate(key);
                    else if (next == null && !chunks.containsKey(key)) next = chunk;
                }
            }
        }
        return next;
    }

    private int[] scan(ClientLevel world, LevelChunk chunk) {
        int[] columns = new int[CHUNK_WIDTH * CHUNK_WIDTH];
        int startX = chunk.getPos().getMinBlockX();
        int startZ = chunk.getPos().getMinBlockZ();

        for (int z = 0; z < CHUNK_WIDTH; z++) {
            for (int x = 0; x < CHUNK_WIDTH; x++) {
                int mask = 0;
                for (int y = MIN_Y; y <= MAX_Y; y++) {
                    pos.set(startX + x, y, startZ + z);
                    BlockState state = chunk.getBlockState(pos);
                    if (state.getFluidState().is(FluidTags.LAVA)) mask |= 1 << (y - MIN_Y + AncientSpotSearch.LAVA_SHIFT);
                    if (isOpen(state)) continue;
                    if (!world.getBiome(pos).is(Biomes.BASALT_DELTAS)) mask |= 1 << (y - MIN_Y);
                }
                columns[z * CHUNK_WIDTH + x] = mask;
            }
        }
        return columns;
    }

    private void discoverSpots() {
        int firstChunkX = center.x() - SEARCH_RADIUS_CHUNKS;
        int firstChunkZ = center.z() - SEARCH_RADIUS_CHUNKS;
        Arrays.fill(searchColumns, 0);

        for (var entry : chunks.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            int x = (ChunkPos.getX(key) - firstChunkX) * CHUNK_WIDTH;
            int z = (ChunkPos.getZ(key) - firstChunkZ) * CHUNK_WIDTH;
            for (int row = 0; row < CHUNK_WIDTH; row++) {
                System.arraycopy(entry.getValue(), row * CHUNK_WIDTH,
                    searchColumns, (z + row) * SEARCH_WIDTH + x, CHUNK_WIDTH);
            }
        }

        tracker.discover(searchColumns, SEARCH_WIDTH,
            firstChunkX * CHUNK_WIDTH, firstChunkZ * CHUNK_WIDTH, this::isPlayerInside);
        searchDirty = false;
    }

    @EventHandler
    private void onChunkData(ChunkDataEvent event) {
        if (scannedWorld != mc.level) return;

        ChunkPos chunk = event.chunk().getPos();
        // Biome interpolation can also use neighboring chunks.
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) invalidate(ChunkPos.pack(chunk.x() + dx, chunk.z() + dz));
        }
    }

    @EventHandler
    private void onBlockUpdate(BlockUpdateEvent event) {
        int y = event.pos.getY();
        if (scannedWorld != mc.level || y < MIN_Y || y > MAX_Y || event.oldState == null
            || isOpen(event.oldState) == isOpen(event.newState)) return;

        invalidate(ChunkPos.pack(event.pos.getX() >> 4, event.pos.getZ() >> 4));
    }

    private void invalidate(long key) {
        if (chunks.remove(key) != null) searchDirty = true;
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (!isActive() || scannedWorld == null || scannedWorld != mc.level) return;

        SettingColor color = outlineColor.get();
        for (AncientSpotSearch.Spot spot : tracker.visible()) {
            event.renderer.boxLines(spot.x(), spot.y(), spot.z(),
                spot.maxX(), spot.y() + HEIGHT, spot.maxZ(), color, 0);
        }
    }

    private boolean hasLoadedChunk(AncientSpotSearch.Spot spot) {
        int lastChunkX = (spot.maxX() - 1) >> 4;
        int lastChunkZ = (spot.maxZ() - 1) >> 4;
        for (int z = spot.z() >> 4; z <= lastChunkZ; z++) {
            for (int x = spot.x() >> 4; x <= lastChunkX; x++) {
                if (scannedWorld.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) != null) return true;
            }
        }
        return false;
    }

    private boolean isPlayerInside(AncientSpotSearch.Spot spot) {
        return mc.player.getBoundingBox().intersects(
            spot.x(), spot.y(), spot.z(), spot.maxX(), spot.y() + HEIGHT, spot.maxZ());
    }

    private static boolean isOpen(BlockState state) {
        return state.isAir() || state.getFluidState().is(FluidTags.LAVA);
    }
}
