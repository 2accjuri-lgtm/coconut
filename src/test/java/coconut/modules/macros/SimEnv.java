package coconut.modules.macros;

import coconut.modules.macros.SimWorld.Kind;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.function.Predicate;

/**
 * Spieler im nachgebauten Nether: Bewegung wie im Spiel (Laufen, Sprinten, Ducken mit Kantenschutz, Springen, Stufen
 * bis 0,6, Seelensand bremst, Lava), Kopf dreht wie {@link coconut.util.player.SmoothLook}, Abbau mit Netherit-Spitzhacke
 * (Effizienz V) samt Abklingzeit, Drops, Bloecke setzen.
 * <p>
 * Der Server prueft jeden Abbau mit dem Blick, den er zuletzt bekommen hat (Bewegungspaket des Vor-Ticks), und setzt
 * Bloecke in geschuetzten Gebieten zurueck - der Client sieht den Block dann kurz als Luft, danach wieder da.
 */
final class SimEnv implements TunnelEnv {
    static final double WIDTH = 0.6, REACH = 4.5, STEP = 0.6;
    private static final int PICKAXE = 0, BUILD = 8;
    private static final double TAU = 0.07, MAX_SPEED = 540, DT = 0.05;

    final SimWorld world;
    private final Random random;

    double x, y, z, vx, vy, vz;
    float yaw, pitch;
    private Float targetYaw, targetPitch;
    private float sentYaw, sentPitch;
    boolean onGround, horizontalCollision, inLava;
    double fallDistance;
    int age;
    private final boolean[] keys = new boolean[Key.values().length];
    int selected;

    private BlockPos breakingPos;
    private float progress;
    private int cooldown;
    /** Vom Server zurueckgesetzte Bloecke: der Client zeigt sie bis zu diesem Tick als Luft. */
    private final Map<BlockPos, Integer> ghosts = new HashMap<>();

    private final List<SimDrop> drops = new ArrayList<>();
    private int nextDropId = 1;

    /** Hier setzt der Server jeden Abbau zurueck (Grundstueck, Spawnschutz). */
    Predicate<BlockPos> protectedBlock = p -> false;
    /** Server prueft den Blick beim Abbau. */
    boolean strictLook = true;
    int shovelSlot = -1;
    boolean totem = true;
    boolean buildBlocks = true;

    int debrisMined, debrisCollected, blocksBroken, serverResets, lavaTicks, lavaEntries, placed, gravelFalls;
    double maxFall;
    int hardFalls;

    private static final class SimDrop {
        final int id;
        double x, y, z, vy;
        boolean onGround, inLava;
        int age;

        SimDrop(int id, double x, double y, double z) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        Box box() {
            return new Box(x - 0.125, y, z - 0.125, x + 0.125, y + 0.25, z + 0.125);
        }
    }

    SimEnv(SimWorld world, long seed) {
        this.world = world;
        this.random = new Random(seed);
    }

    void teleport(BlockPos feet) {
        x = feet.getX() + 0.5;
        y = feet.getY();
        z = feet.getZ() + 0.5;
        vx = vy = vz = 0;
        fallDistance = 0;
        onGround = true;
        breakingPos = null;
        progress = 0;
        for (Key k : Key.values()) keys[k.ordinal()] = false;
    }

    /** Was der Client an dieser Stelle sieht. */
    Kind kind(BlockPos p) {
        Integer until = ghosts.get(p);
        if (until != null) {
            if (until > age) return Kind.AIR;
            ghosts.remove(p);
        }
        return world.view(p);
    }

    private Kind kind(int x, int y, int z) {
        return ghosts.isEmpty() ? world.view(x, y, z) : kind(new BlockPos(x, y, z));
    }

    private boolean sneaking() {
        return keys[Key.SNEAK.ordinal()];
    }

    private double height() {
        return sneaking() ? 1.5 : 1.8;
    }

    // ------------------------------------------------------------------ TunnelEnv: Welt

    @Override public boolean ready() { return true; }
    @Override public long millis() { return age * 50L; }
    @Override public long nanos() { return age * 50_000_000L; }
    @Override public boolean loadedChunk(int cx, int cz) { return world.inside(cx << 4, cz << 4) && world.inside((cx << 4) + 15, (cz << 4) + 15); }
    @Override public int bottomY() { return 0; }
    @Override public int topY() { return world.sy - 1; }
    @Override public boolean collides(BlockPos p) { return kind(p).collides(); }
    @Override public double collisionTop(BlockPos p) { return kind(p).top(); }
    @Override public boolean fluid(BlockPos p) { return kind(p) == Kind.LAVA; }
    @Override public boolean lava(BlockPos p) { return kind(p) == Kind.LAVA; }
    @Override public boolean hazard(BlockPos p) { Kind k = kind(p); return k == Kind.LAVA || k == Kind.MAGMA; }
    @Override public boolean magma(BlockPos p) { return kind(p) == Kind.MAGMA; }
    @Override public float hardness(BlockPos p) { return kind(p).hardness; }
    @Override public boolean debris(BlockPos p) { return kind(p) == Kind.DEBRIS; }
    @Override public boolean falling(BlockPos p) { return kind(p) == Kind.GRAVEL; }
    @Override public boolean blockEntity(BlockPos p) { return false; }
    @Override public boolean replaceable(BlockPos p) { Kind k = kind(p); return k == Kind.AIR || k == Kind.LAVA; }
    @Override public boolean pickaxeMineable(BlockPos p) { return kind(p).pickaxe; }
    @Override public String blockId(BlockPos p) { return kind(p).id(); }
    @Override public boolean sectionHasDebris(int cx, int sy, int cz) { return world.sectionHasDebris(cx, sy, cz); }

    // ------------------------------------------------------------------ TunnelEnv: Spieler

    @Override public Vec3d pos() { return new Vec3d(x, y, z); }
    @Override public BlockPos blockPos() { return BlockPos.ofFloored(x, y, z); }
    @Override public boolean onGround() { return onGround; }
    @Override public double fallDistance() { return fallDistance; }
    @Override public Vec3d eyePos() { return new Vec3d(x, y + (sneaking() ? 1.27 : 1.62), z); }
    @Override public double reach() { return REACH; }
    @Override public int age() { return age; }
    @Override public float yaw() { return yaw; }

    String debugKeys() {
        StringBuilder b = new StringBuilder();
        for (Key k : Key.values()) if (keys[k.ordinal()]) b.append(k.name().charAt(0)).append(k == Key.SNEAK ? "n" : k == Key.SPRINT ? "p" : "");
        return b.toString();
    }
    @Override public Vec3d rotationVector() { return Vec3d.fromPolar(pitch, yaw); }
    @Override public boolean inLava() { return inLava; }
    @Override public boolean horizontalCollision() { return horizontalCollision; }
    @Override public Box box() { return new Box(x - WIDTH / 2, y, z - WIDTH / 2, x + WIDTH / 2, y + height(), z + WIDTH / 2); }
    @Override public boolean totemInOffhand() { return totem; }
    @Override public int food() { return 20; }
    @Override public int ping() { return 50; }
    @Override public boolean holdingAreaTool() { return false; }

    @Override
    public Direction facing() {
        return switch (Math.floorMod(Math.round(yaw / 90f), 4)) {
            case 0 -> Direction.SOUTH;
            case 1 -> Direction.WEST;
            case 2 -> Direction.NORTH;
            default -> Direction.EAST;
        };
    }

    // ------------------------------------------------------------------ TunnelEnv: Eingaben

    @Override public void press(Key key, boolean down) { keys[key.ordinal()] = down; }

    @Override
    public void look(float yaw, float pitch) {
        targetYaw = yaw;
        targetPitch = MathHelper.clamp(pitch, -90, 90);
    }

    @Override
    public void lookAt(Vec3d point) {
        Vec3d d = point.subtract(eyePos());
        look((float) Math.toDegrees(Math.atan2(-d.x, d.z)), (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z))));
    }

    @Override
    public boolean aligned(float tolerance) {
        return (targetYaw == null || Math.abs(MathHelper.wrapDegrees(targetYaw - yaw)) <= tolerance)
            && (targetPitch == null || Math.abs(targetPitch - pitch) <= tolerance);
    }

    // ------------------------------------------------------------------ TunnelEnv: Handeln

    @Override
    public BlockHitResult crosshair() {
        Vec3d eye = eyePos();
        BlockHitResult h = raycast(eye, eye.add(rotationVector().multiply(REACH)));
        return h.getType() == BlockHitResult.Type.BLOCK ? h : null;
    }

    @Override
    public BlockHitResult serverLook() {
        Vec3d eye = eyePos();
        BlockHitResult h = raycast(eye, eye.add(Vec3d.fromPolar(sentPitch, sentYaw).multiply(REACH)));
        return h.getType() == BlockHitResult.Type.BLOCK ? h : null;
    }

    @Override
    public BlockHitResult raycast(Vec3d from, Vec3d to) {
        return SimRay.cast(from, to, (bx, by, bz) -> {
            Kind k = kind(bx, by, bz);
            return k != Kind.AIR && k != Kind.LAVA;
        });
    }

    @Override
    public void cancelBreaking() {
        breakingPos = null;
        progress = 0;
    }

    @Override public boolean breaking() { return breakingPos != null; }

    @Override
    public void breakStep(BlockPos pos, Direction side) {
        if (cooldown > 0) {
            cooldown--;
            return;
        }
        if (!pos.equals(breakingPos)) {
            breakingPos = pos.toImmutable();
            progress = 0;
            if (breakDelta(pos) >= 1) {
                finishBreak(breakingPos);
                breakingPos = null;
            }
            return;
        }
        progress += breakDelta(pos);
        if (progress >= 1) {
            finishBreak(breakingPos);
            breakingPos = null;
            progress = 0;
            cooldown = 5;
        }
    }

    @Override
    public float breakDelta(BlockPos p) {
        Kind k = kind(p);
        if (k.hardness < 0) return 0;
        if (k.hardness == 0) return 1;
        float speed;
        if (selected == PICKAXE && k.pickaxe) speed = 35 / k.hardness / 30;
        else if (selected == shovelSlot && (k == Kind.SOUL_SAND || k == Kind.GRAVEL)) speed = 8 / k.hardness / 30;
        else speed = k.pickaxe ? 1 / k.hardness / 100 : 1 / k.hardness / 30;
        if (inLava) speed /= 5;
        if (!onGround) speed /= 5;
        return speed;
    }

    private void finishBreak(BlockPos p) {
        Kind seen = kind(p);
        if (seen == Kind.AIR || seen == Kind.LAVA) return;
        Vec3d eye = eyePos();
        boolean far = eye.squaredDistanceTo(Vec3d.ofCenter(p)) > 36;
        boolean lookOk = true;
        if (strictLook) {
            BlockHitResult h = SimRay.cast(eye, eye.add(Vec3d.fromPolar(sentPitch, sentYaw).multiply(REACH + 1)),
                (bx, by, bz) -> world.truth(bx, by, bz).collides() || world.truth(bx, by, bz) == Kind.DEBRIS);
            lookOk = h.getType() == BlockHitResult.Type.BLOCK && h.getBlockPos().equals(p);
        }
        if (far || !lookOk || protectedBlock.test(p)) {
            serverResets++;
            ghosts.put(p.toImmutable(), age + 2);
            return;
        }
        Kind real = world.truth(p);
        world.set(p, Kind.AIR);
        blocksBroken++;
        if (real == Kind.DEBRIS) {
            debrisMined++;
            drops.add(new SimDrop(nextDropId++, p.getX() + 0.5 + (random.nextDouble() - 0.5) * 0.5, p.getY() + 0.25,
                p.getZ() + 0.5 + (random.nextDouble() - 0.5) * 0.5));
        }
        // Kies darueber faellt nach
        BlockPos up = p.up();
        while (world.truth(up) == Kind.GRAVEL) {
            BlockPos land = up.down();
            while (land.getY() > 0 && !world.truth(land.down()).collides()) land = land.down();
            world.set(up, Kind.AIR);
            world.set(land, Kind.GRAVEL);
            gravelFalls++;
            up = up.up();
        }
    }

    @Override
    public boolean place(BlockHitResult hit) {
        if (!buildBlocks || selected != BUILD) return false;
        BlockPos at = hit.getBlockPos().offset(hit.getSide());
        Kind k = kind(at);
        if (k != Kind.AIR && k != Kind.LAVA) return false;
        if (box().intersects(new Box(at))) return false;
        if (eyePos().squaredDistanceTo(Vec3d.ofCenter(at)) > 36) return false;
        world.set(at, Kind.COBBLE);
        placed++;
        return true;
    }

    @Override public int selectedSlot() { return selected; }
    @Override public void selectSlot(int slot) { selected = slot; }

    @Override
    public int fasterHotbarToolSlot(BlockPos b) {
        Kind k = kind(b);
        return shovelSlot >= 0 && (k == Kind.SOUL_SAND || k == Kind.GRAVEL) ? shovelSlot : -1;
    }

    @Override
    public List<Drop> debrisDrops(Box area) {
        List<Drop> out = new ArrayList<>();
        for (SimDrop d : drops) {
            Box b = d.box();
            if (!area.intersects(b)) continue;
            out.add(new Drop(d.id, new Vec3d(d.x, d.y, d.z), BlockPos.ofFloored(d.x, d.y, d.z), d.onGround, d.inLava, b));
        }
        return out;
    }

    @Override
    public boolean dropAlive(int id) {
        for (SimDrop d : drops) if (d.id == id) return true;
        return false;
    }

    int dropsLeft() {
        return drops.size();
    }

    /** Verlorene Debris-Drops (verschwunden oder am Ende noch liegend): wo, wie weit vom Spieler. */
    final List<String> lostDrops = new ArrayList<>();

    List<String> lostDrops() {
        List<String> out = new ArrayList<>(lostDrops);
        for (SimDrop d : drops) out.add(describe(d, "liegt noch"));
        return out;
    }

    private String describe(SimDrop d, String what) {
        BlockPos at = BlockPos.ofFloored(d.x, d.y, d.z);
        return String.format(Locale.ROOT, "Drop %s bei %s (Alter %d, Boden %b, Lava %b, Spieler %.1f weg, dy %d)", what,
            at.toShortString(), d.age, d.onGround, d.inLava, Math.sqrt(at.getSquaredDistance(blockPos())), at.getY() - blockPos().getY());
    }

    // ------------------------------------------------------------------ Ein Tick Physik (nach der Logik des Bots)

    void physics() {
        world.flowTick();
        turnHead();
        Box start = box();
        inLava = touches(start, Kind.LAVA);
        if (inLava) {
            if (lavaTicks++ == 0 || !wasInLava) lavaEntries++;
        }
        boolean sneak = sneaking();
        double fwd = (keys[Key.FORWARD.ordinal()] ? 1 : 0) - (keys[Key.BACK.ordinal()] ? 1 : 0);
        double side = (keys[Key.LEFT.ordinal()] ? 1 : 0) - (keys[Key.RIGHT.ordinal()] ? 1 : 0);
        boolean sprint = keys[Key.SPRINT.ordinal()] && fwd > 0 && !sneak;
        if (sneak) {
            fwd *= 0.3;
            side *= 0.3;
        }
        fwd *= 0.98;
        side *= 0.98;
        double rad = Math.toRadians(yaw);
        if (keys[Key.JUMP.ordinal()]) {
            if (inLava) vy += 0.04;
            else if (onGround) {
                vy = 0.42;
                if (sprint) {
                    vx += -Math.sin(rad) * 0.2;
                    vz += Math.cos(rad) * 0.2;
                }
            }
        }
        double speed = inLava ? 0.02 : onGround ? (sprint ? 0.13 : 0.1) : (sprint ? 0.026 : 0.02);
        double len = Math.hypot(fwd, side);
        if (len > 1) {
            fwd /= len;
            side /= len;
        }
        // Wie Minecraft: Eingabe relativ zum Blick
        vx += (side * Math.cos(rad) - fwd * Math.sin(rad)) * speed;
        vz += (fwd * Math.cos(rad) + side * Math.sin(rad)) * speed;
        double slip = onGround ? 0.6 * 0.91 : 0.91;
        move(vx, vy, vz, sneak);
        if (inLava) {
            vx *= 0.5;
            vz *= 0.5;
            vy = vy * 0.5 - 0.02;
        } else {
            vy = (vy - 0.08) * 0.98;
            vx *= slip;
            vz *= slip;
        }
        if (onGround && world.view(BlockPos.ofFloored(x, y - 0.2, z)) == Kind.SOUL_SAND) {
            vx *= 0.4;
            vz *= 0.4;
        }
        wasInLava = inLava;
        tickDrops();
        sentYaw = yaw;
        sentPitch = pitch;
        age++;
    }

    private boolean wasInLava;

    private void turnHead() {
        double dy = targetYaw == null ? 0 : MathHelper.wrapDegrees(targetYaw - yaw);
        double dp = targetPitch == null ? 0 : targetPitch - pitch;
        double k = 1 - Math.exp(-DT / TAU), max = MAX_SPEED * DT;
        yaw += (float) (Math.abs(dy) < 0.05 ? dy : MathHelper.clamp(dy * k, -max, max));
        pitch = MathHelper.clamp(pitch + (float) (Math.abs(dp) < 0.05 ? dp : MathHelper.clamp(dp * k, -max, max)), -90, 90);
    }

    private boolean touches(Box b, Kind k) {
        for (int bx = MathHelper.floor(b.minX); bx <= MathHelper.floor(b.maxX - 1e-7); bx++) {
            for (int by = MathHelper.floor(b.minY); by <= MathHelper.floor(b.maxY - 1e-7); by++) {
                for (int bz = MathHelper.floor(b.minZ); bz <= MathHelper.floor(b.maxZ - 1e-7); bz++) {
                    if (kind(bx, by, bz) == k) return true;
                }
            }
        }
        return false;
    }

    private List<Box> solids(Box area) {
        List<Box> out = new ArrayList<>();
        for (int bx = MathHelper.floor(area.minX) - 1; bx <= MathHelper.floor(area.maxX) + 1; bx++) {
            for (int by = MathHelper.floor(area.minY) - 1; by <= MathHelper.floor(area.maxY) + 1; by++) {
                for (int bz = MathHelper.floor(area.minZ) - 1; bz <= MathHelper.floor(area.maxZ) + 1; bz++) {
                    double top = kind(bx, by, bz).top();
                    if (top > 0) out.add(new Box(bx, by, bz, bx + 1, by + top, bz + 1));
                }
            }
        }
        return out;
    }

    private void move(double dx, double dy, double dz, boolean sneak) {
        Box box = box();
        List<Box> boxes = solids(box.stretch(dx, dy, dz).expand(0, STEP, 0));
        if (sneak && onGround && dy <= 0) {
            // Kantenschutz wie im Spiel: nicht ueber eine Kante laufen
            while (dx != 0 && free(box.offset(dx, -STEP, 0), boxes)) dx = shrink(dx);
            while (dz != 0 && free(box.offset(0, -STEP, dz), boxes)) dz = shrink(dz);
            while (dx != 0 && dz != 0 && free(box.offset(dx, -STEP, dz), boxes)) {
                dx = shrink(dx);
                dz = shrink(dz);
            }
        }
        double[] r = slide(box, boxes, dx, dy, dz);
        boolean hitX = r[0] != dx, hitZ = r[2] != dz;
        if ((onGround || r[1] != dy && dy < 0) && (hitX || hitZ)) {
            // Stufe hoch (bis 0,6)
            double up = clip(Direction.Axis.Y, box, boxes, STEP);
            Box raised = box.offset(0, up, 0);
            double sx = clip(Direction.Axis.X, raised, boxes, dx);
            raised = raised.offset(sx, 0, 0);
            double sz = clip(Direction.Axis.Z, raised, boxes, dz);
            raised = raised.offset(0, 0, sz);
            double down = clip(Direction.Axis.Y, raised, boxes, -up + Math.min(0, dy));
            if (sx * sx + sz * sz > r[0] * r[0] + r[2] * r[2] + 1e-9) {
                r = new double[] {sx, up + down, sz};
                hitX = sx != dx;
                hitZ = sz != dz;
            }
        }
        x += r[0];
        y += r[1];
        z += r[2];
        horizontalCollision = hitX || hitZ;
        boolean vertical = r[1] != dy;
        boolean landed = vertical && dy < 0;
        if (landed) {
            if (fallDistance > maxFall) maxFall = fallDistance;
            if (fallDistance > 3.5 && !inLava) hardFalls++;
            fallDistance = 0;
        } else if (r[1] < 0) fallDistance -= r[1];
        if (inLava) fallDistance = 0;
        onGround = landed;
        if (vertical) vy = 0;
        if (hitX) vx = 0;
        if (hitZ) vz = 0;
    }

    private static double shrink(double d) {
        return Math.abs(d) < 0.05 ? 0 : d - Math.signum(d) * 0.05;
    }

    private static boolean free(Box b, List<Box> boxes) {
        for (Box s : boxes) if (s.intersects(b)) return false;
        return true;
    }

    private static double[] slide(Box box, List<Box> boxes, double dx, double dy, double dz) {
        double my = clip(Direction.Axis.Y, box, boxes, dy);
        box = box.offset(0, my, 0);
        double mx, mz;
        if (Math.abs(dx) >= Math.abs(dz)) {
            mx = clip(Direction.Axis.X, box, boxes, dx);
            box = box.offset(mx, 0, 0);
            mz = clip(Direction.Axis.Z, box, boxes, dz);
        } else {
            mz = clip(Direction.Axis.Z, box, boxes, dz);
            box = box.offset(0, 0, mz);
            mx = clip(Direction.Axis.X, box, boxes, dx);
        }
        return new double[] {mx, my, mz};
    }

    static double clip(Direction.Axis axis, Box me, List<Box> boxes, double d) {
        final double e = 1e-7;
        for (Box b : boxes) {
            switch (axis) {
                case X -> {
                    if (me.maxY <= b.minY + e || me.minY >= b.maxY - e || me.maxZ <= b.minZ + e || me.minZ >= b.maxZ - e) continue;
                    if (d > 0 && me.maxX <= b.minX + e) d = Math.min(d, b.minX - me.maxX);
                    else if (d < 0 && me.minX >= b.maxX - e) d = Math.max(d, b.maxX - me.minX);
                }
                case Y -> {
                    if (me.maxX <= b.minX + e || me.minX >= b.maxX - e || me.maxZ <= b.minZ + e || me.minZ >= b.maxZ - e) continue;
                    if (d > 0 && me.maxY <= b.minY + e) d = Math.min(d, b.minY - me.maxY);
                    else if (d < 0 && me.minY >= b.maxY - e) d = Math.max(d, b.maxY - me.minY);
                }
                case Z -> {
                    if (me.maxX <= b.minX + e || me.minX >= b.maxX - e || me.maxY <= b.minY + e || me.minY >= b.maxY - e) continue;
                    if (d > 0 && me.maxZ <= b.minZ + e) d = Math.min(d, b.minZ - me.maxZ);
                    else if (d < 0 && me.minZ >= b.maxZ - e) d = Math.max(d, b.maxZ - me.minZ);
                }
            }
        }
        return d;
    }

    private void tickDrops() {
        Box grab = box().expand(1, 0.5, 1);
        for (Iterator<SimDrop> it = drops.iterator(); it.hasNext(); ) {
            SimDrop d = it.next();
            d.age++;
            d.inLava = world.view(BlockPos.ofFloored(d.x, d.y + 0.1, d.z)) == Kind.LAVA;
            if (d.inLava) d.vy = 0.05; // Netherit-Zeug brennt nicht und schwimmt oben
            else d.vy = (d.vy - 0.04) * 0.98;
            double ny = d.y + d.vy;
            BlockPos below = BlockPos.ofFloored(d.x, ny, d.z);
            double top = world.view(below).top();
            if (d.vy < 0 && top > 0 && ny < below.getY() + top) {
                ny = below.getY() + top;
                d.vy = 0;
                d.onGround = true;
            } else d.onGround = false;
            d.y = ny;
            if (d.age >= 10 && grab.intersects(d.box())) {
                debrisCollected++;
                it.remove();
            } else if (d.age > 6000 || d.y < -10) {
                lostDrops.add(describe(d, "verschwunden"));
                it.remove();
            }
        }
    }
}
