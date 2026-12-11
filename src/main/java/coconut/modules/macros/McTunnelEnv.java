package coconut.modules.macros;

import coconut.modules.player.DurabilityGuard;
import coconut.util.entity.EntityUtils;
import coconut.util.player.MacroScreens;
import coconut.util.player.SmoothLook;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.chunk.ChunkStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** {@link TunnelEnv} im Spiel: ClientWorld, eigener Spieler, Tasten, Abbau ueber den InteractionManager. */
final class McTunnelEnv implements TunnelEnv {
    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final SmoothLook head;
    private final Predicate<ItemStack> areaTool;

    McTunnelEnv(SmoothLook head, Predicate<ItemStack> areaTool) {
        this.head = head;
        this.areaTool = areaTool;
    }

    private BlockState state(BlockPos p) {
        return mc.world.getBlockState(p);
    }

    @Override public boolean ready() { return mc.world != null && mc.player != null; }
    @Override public long millis() { return System.currentTimeMillis(); }
    @Override public long nanos() { return System.nanoTime(); }

    // ------------------------------------------------------------------ Welt

    @Override public boolean loadedChunk(int chunkX, int chunkZ) { return mc.world.getChunkManager().isChunkLoaded(chunkX, chunkZ); }
    @Override public int bottomY() { return mc.world.getBottomY(); }
    @Override public int topY() { return mc.world.getTopYInclusive(); }
    @Override public boolean collides(BlockPos p) { return !state(p).getCollisionShape(mc.world, p).isEmpty(); }

    @Override
    public double collisionTop(BlockPos p) {
        var shape = state(p).getCollisionShape(mc.world, p);
        return shape.isEmpty() ? 0 : shape.getMax(Direction.Axis.Y);
    }

    @Override public boolean fluid(BlockPos p) { return !mc.world.getFluidState(p).isEmpty(); }
    @Override public boolean lava(BlockPos p) { return mc.world.getFluidState(p).isIn(FluidTags.LAVA); }

    @Override
    public boolean hazard(BlockPos p) {
        BlockState s = state(p);
        return s.isIn(BlockTags.FIRE) || s.isIn(BlockTags.CAMPFIRES) || s.isOf(Blocks.MAGMA_BLOCK) || s.isOf(Blocks.WITHER_ROSE)
            || s.isOf(Blocks.POINTED_DRIPSTONE) || s.getFluidState().isIn(FluidTags.LAVA);
    }

    @Override public boolean magma(BlockPos p) { return state(p).isOf(Blocks.MAGMA_BLOCK); }
    @Override public float hardness(BlockPos p) { return state(p).getHardness(mc.world, p); }
    @Override public boolean debris(BlockPos p) { return state(p).isOf(Blocks.ANCIENT_DEBRIS); }
    @Override public boolean falling(BlockPos p) { return state(p).getBlock() instanceof FallingBlock; }
    @Override public boolean blockEntity(BlockPos p) { return state(p).hasBlockEntity(); }
    @Override public boolean replaceable(BlockPos p) { return state(p).isReplaceable(); }
    @Override public boolean pickaxeMineable(BlockPos p) { return state(p).isIn(BlockTags.PICKAXE_MINEABLE); }
    @Override public String blockId(BlockPos p) { return Registries.BLOCK.getId(state(p).getBlock()).toString(); }

    @Override
    public boolean sectionHasDebris(int chunkX, int sectionY, int chunkZ) {
        var chunk = mc.world.getChunkManager().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
        if (chunk == null) return false;
        int index = mc.world.sectionCoordToIndex(sectionY);
        if (index < 0 || index >= chunk.getSectionArray().length) return false;
        return chunk.getSection(index).hasAny(state -> state.isOf(Blocks.ANCIENT_DEBRIS));
    }

    // ------------------------------------------------------------------ Spieler

    @Override public Vec3d pos() { return mc.player.getEntityPos(); }
    @Override public BlockPos blockPos() { return mc.player.getBlockPos(); }
    @Override public boolean onGround() { return mc.player.isOnGround(); }
    @Override public double fallDistance() { return mc.player.fallDistance; }
    @Override public Vec3d eyePos() { return mc.player.getEyePos(); }
    @Override public double reach() { return mc.player.getBlockInteractionRange(); }
    @Override public int age() { return mc.player.age; }
    @Override public float yaw() { return mc.player.getYaw(); }
    @Override public Vec3d rotationVector() { return mc.player.getRotationVector(); }
    @Override public boolean inLava() { return mc.player.isInLava(); }
    @Override public boolean horizontalCollision() { return mc.player.horizontalCollision; }
    @Override public Box box() { return mc.player.getBoundingBox(); }
    @Override public Direction facing() { return mc.player.getHorizontalFacing(); }
    @Override public boolean totemInOffhand() { return mc.player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING); }
    @Override public int food() { return mc.player.getHungerManager().getFoodLevel(); }
    @Override public int ping() { return EntityUtils.getPing(mc.player); }
    @Override public boolean holdingAreaTool() { return areaTool.test(mc.player.getMainHandStack()); }

    // ------------------------------------------------------------------ Eingaben, Blick

    @Override
    public void press(Key key, boolean down) {
        (switch (key) {
            case FORWARD -> mc.options.forwardKey;
            case BACK -> mc.options.backKey;
            case LEFT -> mc.options.leftKey;
            case RIGHT -> mc.options.rightKey;
            case JUMP -> mc.options.jumpKey;
            case SNEAK -> mc.options.sneakKey;
            case SPRINT -> mc.options.sprintKey;
        }).setPressed(down);
    }

    @Override public void look(float yaw, float pitch) { head.look(yaw, pitch); }
    @Override public void lookAt(Vec3d point) { head.lookAt(mc.player, point); }
    @Override public boolean aligned(float tolerance) { return head.aligned(mc.player, tolerance); }

    // ------------------------------------------------------------------ Handeln

    @Override public BlockHitResult crosshair() { return MacroScreens.look(mc); }

    @Override
    public BlockHitResult serverLook() {
        var acc = (coconut.mixin.ClientPlayerEntityAccessor) mc.player;
        Vec3d eye = mc.player.getEyePos();
        Vec3d end = eye.add(Vec3d.fromPolar(acc.coconut$lastPitchClient(), acc.coconut$lastYawClient()).multiply(mc.player.getBlockInteractionRange()));
        BlockHitResult h = raycast(eye, end);
        return h.getType() == HitResult.Type.BLOCK ? h : null;
    }

    @Override
    public BlockHitResult raycast(Vec3d from, Vec3d to) {
        return mc.world.raycast(new RaycastContext(from, to, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, mc.player));
    }

    @Override public void cancelBreaking() { mc.interactionManager.cancelBlockBreaking(); }
    @Override public boolean breaking() { return mc.interactionManager.isBreakingBlock(); }

    @Override
    public void breakStep(BlockPos pos, Direction side) {
        if (mc.interactionManager.updateBlockBreakingProgress(pos, side)) {
            mc.world.spawnBlockBreakingParticle(pos, side);
            mc.player.swingHand(Hand.MAIN_HAND);
        }
    }

    @Override public float breakDelta(BlockPos p) { return state(p).calcBlockBreakingDelta(mc.player, mc.world, p); }

    @Override
    public boolean place(BlockHitResult hit) {
        if (!mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit).isAccepted()) return false;
        mc.player.swingHand(Hand.MAIN_HAND);
        return true;
    }

    @Override public int selectedSlot() { return mc.player.getInventory().getSelectedSlot(); }
    @Override public void selectSlot(int slot) { mc.player.getInventory().setSelectedSlot(slot); }

    @Override
    public int fasterHotbarToolSlot(BlockPos b) {
        BlockState st = state(b);
        if (st.isIn(BlockTags.PICKAXE_MINEABLE) || st.getHardness(mc.world, b) <= 0.1f) return -1;
        var inv = mc.player.getInventory();
        int best = -1;
        float bestSpeed = 1.5f; // Spitzhacke/Hand: 1 - erst deutlich schneller lohnt der Wechsel
        for (int i = 0; i < 9; i++) {
            var stack = inv.getStack(i);
            if (stack.isEmpty() || stack.isIn(ItemTags.PICKAXES) || areaTool.test(stack)
                || DurabilityGuard.blocks(stack) || stack.isDamageable() && stack.getMaxDamage() - stack.getDamage() <= 2) continue;
            float speed = stack.getMiningSpeedMultiplier(st);
            if (speed > bestSpeed) {
                bestSpeed = speed;
                best = i;
            }
        }
        return best;
    }

    @Override
    public List<Drop> debrisDrops(Box area) {
        List<Drop> out = new ArrayList<>();
        for (ItemEntity e : mc.world.getEntitiesByClass(ItemEntity.class, area, e -> e.getStack().isOf(Items.ANCIENT_DEBRIS))) {
            out.add(new Drop(e.getId(), e.getEntityPos(), e.getBlockPos(), e.isOnGround(),
                !e.getBlockStateAtPos().getFluidState().isEmpty(), e.getBoundingBox()));
        }
        return out;
    }

    @Override
    public boolean dropAlive(int id) {
        var e = mc.world.getEntityById(id);
        return e != null && e.isAlive();
    }
}
