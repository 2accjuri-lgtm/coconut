package coconut.builder.litematica;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import coconut.builder.BuilderCore;
import coconut.builder.schematic.Schematic;

import java.util.List;
import java.util.Map;

/**
 * Liest die aktive Schematic direkt aus der <b>Litematica-Mod</b> (deren
 * Schematic-Welt), statt eine Datei selbst zu parsen. Vorteil: Litematica
 * rendert den Geist - man SIEHT die Schematic - und Ursprung/Rotation/Spiegelung
 * kommen exakt aus der Platzierung, die man in Litematica gesetzt hat.
 *
 * <p>Zugriff komplett per Reflection auf Litematicas eigene, stabile Methoden
 * (verifiziert gegen litematica-fabric-1.21.11-0.26.16); die Schematic-Welt wird
 * auf die Vanilla-{@link World} gecastet, {@code getBlockState} ist dann normal.
 * Ohne Litematica ist alles ein harmloser No-op.
 */
public final class LitematicaSource {
    private LitematicaSource() {}

    private static final long MAX_VOLUME = 2_000_000L;

    public static boolean available() {
        return FabricLoader.getInstance().isModLoaded("litematica");
    }

    /** Baut aus den aktiven Litematica-Platzierungen ein {@link Schematic} in Weltkoordinaten. */
    public static Schematic snapshot() {
        if (!available()) return null;
        try {
            Object placementMgr = Class.forName("fi.dy.masa.litematica.data.DataManager")
                .getMethod("getSchematicPlacementManager").invoke(null);
            Object worldObj = Class.forName("fi.dy.masa.litematica.world.SchematicWorldHandler")
                .getMethod("getSchematicWorld").invoke(null);
            BuilderCore.LOG.info("[Builder] Litematica: mgr={} world={}", placementMgr, worldObj);
            if (placementMgr == null || worldObj == null) return null;

            World schematicWorld = (World) worldObj;
            List<?> placements = (List<?>) placementMgr.getClass()
                .getMethod("getAllSchematicsPlacements").invoke(placementMgr);
            BuilderCore.LOG.info("[Builder] Litematica: {} Platzierung(en)",
                placements == null ? "null" : placements.size());
            if (placements == null || placements.isEmpty()) return null;

            // Die Region-Boxen (Weltkoordinaten). getEclosingBox() liefert teils keine
            // Ecken - getSubRegionBoxes(ANY) ist die verlaessliche Quelle.
            Class<?> reqEnum = Class.forName("fi.dy.masa.litematica.schematic.placement.SubRegionPlacement$RequiredEnabled");
            Object any = reqEnum.getField("ANY").get(null);

            Schematic schematic = new Schematic("Litematica");
            long count = 0;

            for (Object placement : placements) {
                boolean enabled = (boolean) placement.getClass().getMethod("isEnabled").invoke(placement);
                if (!enabled) continue;

                Map<?, ?> boxes = (Map<?, ?>) placement.getClass()
                    .getMethod("getSubRegionBoxes", reqEnum).invoke(placement, any);
                BuilderCore.LOG.info("[Builder] Litematica: {} Region-Box(en)", boxes == null ? "null" : boxes.size());
                if (boxes == null) continue;

                for (Object box : boxes.values()) {
                    BlockPos p1 = (BlockPos) box.getClass().getMethod("getPos1").invoke(box);
                    BlockPos p2 = (BlockPos) box.getClass().getMethod("getPos2").invoke(box);
                    BuilderCore.LOG.info("[Builder] Litematica: Region-Box ({} .. {})", p1, p2);
                    if (p1 == null || p2 == null) continue;

                    int minX = Math.min(p1.getX(), p2.getX()), maxX = Math.max(p1.getX(), p2.getX());
                    int minY = Math.min(p1.getY(), p2.getY()), maxY = Math.max(p1.getY(), p2.getY());
                    int minZ = Math.min(p1.getZ(), p2.getZ()), maxZ = Math.max(p1.getZ(), p2.getZ());

                    BlockState probe = schematicWorld.getBlockState(
                        new BlockPos((minX + maxX) / 2, (minY + maxY) / 2, (minZ + maxZ) / 2));
                    BuilderCore.LOG.info("[Builder] Litematica: Probe Box-Mitte = {}", probe);

                    BlockPos.Mutable pos = new BlockPos.Mutable();
                    for (int y = minY; y <= maxY; y++) {
                        for (int z = minZ; z <= maxZ; z++) {
                            for (int x = minX; x <= maxX; x++) {
                                if (++count > MAX_VOLUME) {
                                    BuilderCore.LOG.warn("[Builder] Litematica-Bereich zu gross, abgeschnitten bei {}", MAX_VOLUME);
                                    return schematic.isEmpty() ? null : schematic;
                                }
                                pos.set(x, y, z);
                                BlockState state = schematicWorld.getBlockState(pos);
                                if (state.isAir()) continue;
                                schematic.put(pos.toImmutable(), state);
                            }
                        }
                    }
                }
            }
            BuilderCore.LOG.info("[Builder] Litematica: gesammelt {} Bloecke", schematic.size());
            return schematic.isEmpty() ? null : schematic;
        } catch (Throwable t) {
            BuilderCore.LOG.warn("[Builder] Litematica-Zugriff fehlgeschlagen: {}", t.toString());
            return null;
        }
    }
}
