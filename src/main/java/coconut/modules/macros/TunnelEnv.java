package coconut.modules.macros;

import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.List;

/**
 * Alles, was {@link DebrisTunnel} von Welt und Spieler wissen und tun muss. Im Spiel steckt {@link McTunnelEnv} dahinter
 * (ClientWorld, Spieler, Tasten), in den Tests ein nachgebauter Nether - so laufen Szenarien ohne Minecraft.
 * <p>
 * Bewusst nur einfache Werte (keine BlockState/ItemStack): die brauchen die Minecraft-Registries, die im Test fehlen.
 */
interface TunnelEnv {
    enum Key { FORWARD, BACK, LEFT, RIGHT, JUMP, SNEAK, SPRINT }

    /** Ein Debris-Drop am Boden. */
    record Drop(int id, Vec3d pos, BlockPos blockPos, boolean onGround, boolean inFluid, Box box) {}

    /** Welt und Spieler da (im Spiel: nicht im Hauptmenue, nicht beim Trennen). */
    boolean ready();
    /** Uhr fuer Fristen (im Test: Spielticks * 50 ms, damit Wartezeiten wie im Spiel ablaufen). */
    long millis();
    long nanos();

    // ------------------------------------------------------------------ Welt

    /** Chunk (Chunk-Koordinaten) geladen. */
    boolean loadedChunk(int chunkX, int chunkZ);
    int bottomY();
    int topY();
    /** Hat eine Kollisionsform (man kann nicht hindurch). */
    boolean collides(BlockPos p);
    /** Oberkante der Kollisionsform (Seelensand 0,875, Stufe 0,5, Block 1); 0 = keine. */
    double collisionTop(BlockPos p);
    /** Irgendeine Fluessigkeit im Feld. */
    boolean fluid(BlockPos p);
    boolean lava(BlockPos p);
    /** Tut weh: Feuer, Lagerfeuer, Magma, Wither-Rose, Tropfstein, Lava (ohne die Anti-Xray-Regel fuer Magma). */
    boolean hazard(BlockPos p);
    boolean magma(BlockPos p);
    /** Haerte (-1 = unzerstoerbar). */
    float hardness(BlockPos p);
    boolean debris(BlockPos p);
    /** Faellt herunter (Kies, Sand). */
    boolean falling(BlockPos p);
    boolean blockEntity(BlockPos p);
    boolean replaceable(BlockPos p);
    boolean pickaxeMineable(BlockPos p);
    String blockId(BlockPos p);
    /** Im Abschnitt (16er-Wuerfel, Chunk-/Abschnitt-Koordinaten) liegt irgendwo Debris; false bei ungeladenem Chunk. */
    boolean sectionHasDebris(int chunkX, int sectionY, int chunkZ);

    // ------------------------------------------------------------------ Spieler

    Vec3d pos();
    BlockPos blockPos();
    boolean onGround();
    double fallDistance();
    Vec3d eyePos();
    double reach();
    int age();
    float yaw();
    Vec3d rotationVector();
    boolean inLava();
    boolean horizontalCollision();
    Box box();
    Direction facing();
    boolean totemInOffhand();
    int food();
    int ping();
    boolean holdingAreaTool();

    // ------------------------------------------------------------------ Eingaben, Blick

    void press(Key key, boolean down);
    void look(float yaw, float pitch);
    void lookAt(Vec3d point);
    boolean aligned(float tolerance);

    // ------------------------------------------------------------------ Handeln

    /** Block im Fadenkreuz (Spieler-Blick), null = keiner in Reichweite. */
    BlockHitResult crosshair();
    /** Block, den der Server mit dem zuletzt gesendeten Blick sieht; null = keiner. */
    BlockHitResult serverLook();
    /** Sichtstrahl (Umrisse, ohne Fluessigkeit); MISS-Ergebnis, wenn nichts getroffen. */
    BlockHitResult raycast(Vec3d from, Vec3d to);
    void cancelBreaking();
    boolean breaking();
    /** Einen Tick am Block abbauen (mit Partikeln und Armschwung). */
    void breakStep(BlockPos pos, Direction side);
    /** Abbaufortschritt je Tick mit dem Werkzeug in der Hand (1 = sofort). */
    float breakDelta(BlockPos p);
    /** Block an die getroffene Seite setzen; true = angenommen (dann mit Armschwung). */
    boolean place(BlockHitResult hit);
    int selectedSlot();
    void selectSlot(int slot);
    /** Ein Werkzeug in der Schnellleiste baut {@code b} deutlich schneller ab als die Spitzhacke (Schaufel fuer Seelensand). */
    int fasterHotbarToolSlot(BlockPos b);
    List<Drop> debrisDrops(Box area);
    boolean dropAlive(int id);
}
