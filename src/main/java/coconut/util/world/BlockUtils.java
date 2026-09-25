package coconut.util.world;

import coconut.Coconut;
import coconut.event.events.world.TickEvent;
import coconut.util.Utils;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import coconut.util.player.Rotations;
import coconut.event.EventHandler;
import net.minecraft.block.AbstractPressurePlateBlock;
import net.minecraft.block.AnvilBlock;
import net.minecraft.block.BedBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.BlockWithEntity;
import net.minecraft.block.Blocks;
import net.minecraft.block.ButtonBlock;
import net.minecraft.block.CartographyTableBlock;
import net.minecraft.block.CraftingTableBlock;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.FenceGateBlock;
import net.minecraft.block.GrindstoneBlock;
import net.minecraft.block.LoomBlock;
import net.minecraft.block.NoteBlock;
import net.minecraft.block.ShapeContext;
import net.minecraft.block.StonecutterBlock;
import net.minecraft.block.TrapdoorBlock;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffectUtil;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.HandSwingC2SPacket;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.BlockPos.Mutable;
import net.minecraft.util.math.Direction.Axis;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.util.shape.VoxelShapes;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;

public class BlockUtils {
    public static boolean breaking;
    private static boolean breakingThisTick;
    private static final ThreadLocal<Mutable> EXPOSED_POS = ThreadLocal.withInitial(Mutable::new);

    private BlockUtils() {
    }

    public static void init() {
        Coconut.EVENTS.subscribe(BlockUtils.class);
    }

    public static boolean place(BlockPos blockPos, FindItemResult findItemResult, int rotationPriority) {
        return place(blockPos, findItemResult, rotationPriority, true);
    }

    public static boolean place(BlockPos blockPos, FindItemResult findItemResult, boolean rotate, int rotationPriority) {
        return place(blockPos, findItemResult, rotate, rotationPriority, true);
    }

    public static boolean place(BlockPos blockPos, FindItemResult findItemResult, boolean rotate, int rotationPriority, boolean checkEntities) {
        return place(blockPos, findItemResult, rotate, rotationPriority, true, checkEntities);
    }

    public static boolean place(BlockPos blockPos, FindItemResult findItemResult, int rotationPriority, boolean checkEntities) {
        return place(blockPos, findItemResult, true, rotationPriority, true, checkEntities);
    }

    public static boolean place(
        BlockPos blockPos, FindItemResult findItemResult, boolean rotate, int rotationPriority, boolean swingHand, boolean checkEntities
    ) {
        return place(blockPos, findItemResult, rotate, rotationPriority, swingHand, checkEntities, true);
    }

    public static boolean place(
        BlockPos blockPos, FindItemResult findItemResult, boolean rotate, int rotationPriority, boolean swingHand, boolean checkEntities, boolean swapBack
    ) {
        if (findItemResult.isOffhand()) {
            return place(
                blockPos, Hand.OFF_HAND, Coconut.mc.player.getInventory().getSelectedSlot(), rotate, rotationPriority, swingHand, checkEntities, swapBack
            );
        } else {
            return findItemResult.isHotbar()
                ? place(blockPos, Hand.MAIN_HAND, findItemResult.slot(), rotate, rotationPriority, swingHand, checkEntities, swapBack)
                : false;
        }
    }

    public static boolean place(
        BlockPos blockPos, Hand hand, int slot, boolean rotate, int rotationPriority, boolean swingHand, boolean checkEntities, boolean swapBack
    ) {
        if (slot >= 0 && slot <= 8) {
            Block toPlace = Blocks.OBSIDIAN;
            ItemStack i = hand == Hand.MAIN_HAND ? Coconut.mc.player.getInventory().getStack(slot) : Coconut.mc.player.getInventory().getStack(40);
            if (i.getItem() instanceof BlockItem blockItem) {
                toPlace = blockItem.getBlock();
            }

            if (!canPlaceBlock(blockPos, checkEntities, toPlace)) {
                return false;
            }

            Vec3d hitPos = Vec3d.ofCenter(blockPos);
            Direction side = getPlaceSide(blockPos);
            BlockPos neighbour;
            if (side == null) {
                side = Direction.UP;
                neighbour = blockPos;
            } else {
                neighbour = blockPos.offset(side);
                hitPos = hitPos.add(side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);
            }

            BlockHitResult bhr = new BlockHitResult(hitPos, side.getOpposite(), neighbour, false);
            if (rotate) {
                Rotations.rotate(Rotations.getYaw(hitPos), Rotations.getPitch(hitPos), rotationPriority, () -> {
                    InvUtils.swap(slot, swapBack);
                    interact(bhr, hand, swingHand);
                    if (swapBack) {
                        InvUtils.swapBack();
                    }
                });
            } else {
                InvUtils.swap(slot, swapBack);
                interact(bhr, hand, swingHand);
                if (swapBack) {
                    InvUtils.swapBack();
                }
            }

            return true;
        } else {
            return false;
        }
    }

    public static void interact(BlockHitResult blockHitResult, Hand hand, boolean swing) {
        boolean wasSneaking = Coconut.mc.player.isSneaking();
        Coconut.mc.player.setSneaking(false);
        ActionResult result = Coconut.mc.interactionManager.interactBlock(Coconut.mc.player, hand, blockHitResult);
        if (result.isAccepted()) {
            if (swing) {
                Coconut.mc.player.swingHand(hand);
            } else {
                Coconut.mc.getNetworkHandler().sendPacket(new HandSwingC2SPacket(hand));
            }
        }

        Coconut.mc.player.setSneaking(wasSneaking);
    }

    public static boolean canPlaceBlock(BlockPos blockPos, boolean checkEntities, Block block) {
        if (blockPos == null) {
            return false;
        } else if (!World.isValid(blockPos)) {
            return false;
        } else {
            return !Coconut.mc.world.getBlockState(blockPos).isReplaceable()
                ? false
                : !checkEntities || Coconut.mc.world.canPlace(block.getDefaultState(), blockPos, ShapeContext.absent());
        }
    }

    public static boolean canPlace(BlockPos blockPos, boolean checkEntities) {
        return canPlaceBlock(blockPos, checkEntities, Blocks.OBSIDIAN);
    }

    public static boolean canPlace(BlockPos blockPos) {
        return canPlace(blockPos, true);
    }

    /**
     * Ob zwischen den Augen und dem Block nichts im Weg steht.
     *
     * <p>Geprueft wird der Strahl auf die Seite, auf die auch geklickt wuerde. Ein Server
     * nimmt einen Klick durch eine Wand nicht an - er wirkt hoechstens fuer einen Moment
     * so, als haette er geklappt, weil der eigene Client den Block schon zeichnet.
     */
    public static boolean hasLineOfSight(BlockPos blockPos) {
        if (Coconut.mc.player == null || Coconut.mc.world == null) return false;

        Direction side = getPlaceSide(blockPos);
        Vec3d target = blockPos.toCenterPos();
        if (side != null) {
            target = target.add(side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);
        }

        Vec3d eyes = Coconut.mc.player.getEyePos();
        BlockHitResult hit = Coconut.mc.world.raycast(new RaycastContext(
            eyes, target, RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, Coconut.mc.player));

        if (hit.getType() == HitResult.Type.MISS) return true;

        BlockPos struck = hit.getBlockPos();

        // Der Zielblock selbst und der Nachbar, auf den geklickt wird, sind kein Hindernis
        return struck.equals(blockPos) || side != null && struck.equals(blockPos.offset(side));
    }

    public static Direction getPlaceSide(BlockPos blockPos) {
        Vec3d lookVec = blockPos.toCenterPos().subtract(Coconut.mc.player.getEyePos());
        double bestRelevancy = -Double.MAX_VALUE;
        Direction bestSide = null;

        for (Direction side : Direction.values()) {
            BlockPos neighbor = blockPos.offset(side);
            BlockState state = Coconut.mc.world.getBlockState(neighbor);
            if (!state.isAir() && !isClickable(state.getBlock()) && state.getFluidState().isEmpty()) {
                double relevancy = side.getAxis().choose(lookVec.getX(), lookVec.getY(), lookVec.getZ()) * side.getDirection().offset();
                if (relevancy > bestRelevancy) {
                    bestRelevancy = relevancy;
                    bestSide = side;
                }
            }
        }

        return bestSide;
    }

    public static Direction getClosestPlaceSide(BlockPos blockPos) {
        return getClosestPlaceSide(blockPos, Coconut.mc.player.getEyePos());
    }

    public static Direction getClosestPlaceSide(BlockPos blockPos, Vec3d pos) {
        Direction closestSide = null;
        double closestDistance = Double.MAX_VALUE;

        for (Direction side : Direction.values()) {
            BlockPos neighbor = blockPos.offset(side);
            BlockState state = Coconut.mc.world.getBlockState(neighbor);
            if (!state.isAir() && !isClickable(state.getBlock()) && state.getFluidState().isEmpty()) {
                double distance = pos.squaredDistanceTo(neighbor.getX(), neighbor.getY(), neighbor.getZ());
                if (distance < closestDistance) {
                    closestDistance = distance;
                    closestSide = side;
                }
            }
        }

        return closestSide;
    }

    @EventHandler(priority = 300)
    private static void onTickPre(TickEvent.Pre event) {
        breakingThisTick = false;
    }

    @EventHandler(priority = -300)
    private static void onTickPost(TickEvent.Post event) {
        if (!breakingThisTick && breaking) {
            breaking = false;
            if (Coconut.mc.interactionManager != null) {
                Coconut.mc.interactionManager.cancelBlockBreaking();
            }
        }
    }

    public static boolean canBreak(BlockPos blockPos, BlockState state) {
        return !Coconut.mc.player.isCreative() && state.getHardness(Coconut.mc.world, blockPos) < 0.0F
            ? false
            : state.getOutlineShape(Coconut.mc.world, blockPos) != VoxelShapes.empty();
    }

    public static boolean canBreak(BlockPos blockPos) {
        return canBreak(blockPos, Coconut.mc.world.getBlockState(blockPos));
    }

    public static boolean canInstaBreak(BlockPos blockPos, float breakSpeed) {
        return Coconut.mc.player.isCreative() || calcBlockBreakingDelta2(blockPos, breakSpeed) >= 1.0F;
    }

    public static boolean canInstaBreak(BlockPos blockPos) {
        BlockState state = Coconut.mc.world.getBlockState(blockPos);
        return canInstaBreak(blockPos, Coconut.mc.player.getBlockBreakingSpeed(state));
    }

    public static float calcBlockBreakingDelta2(BlockPos blockPos, float breakSpeed) {
        BlockState state = Coconut.mc.world.getBlockState(blockPos);
        float f = state.getHardness(Coconut.mc.world, blockPos);
        if (f == -1.0F) {
            return 0.0F;
        }

        int i = Coconut.mc.player.canHarvest(state) ? 30 : 100;
        return breakSpeed / f / i;
    }

    public static boolean isClickable(Block block) {
        return block instanceof CraftingTableBlock
            || block instanceof AnvilBlock
            || block instanceof LoomBlock
            || block instanceof CartographyTableBlock
            || block instanceof GrindstoneBlock
            || block instanceof StonecutterBlock
            || block instanceof ButtonBlock
            || block instanceof AbstractPressurePlateBlock
            || block instanceof BlockWithEntity
            || block instanceof BedBlock
            || block instanceof FenceGateBlock
            || block instanceof DoorBlock
            || block instanceof NoteBlock
            || block instanceof TrapdoorBlock;
    }

    public static Direction getDirection(BlockPos pos) {
        double eyePos = Coconut.mc.player.getY() + Coconut.mc.player.getEyeHeight(Coconut.mc.player.getPose());
        VoxelShape outline = Coconut.mc.world.getBlockState(pos).getCollisionShape(Coconut.mc.world, pos);
        if (eyePos > pos.getY() + outline.getMax(Axis.Y) && Coconut.mc.world.getBlockState(pos.up()).isReplaceable()) {
            return Direction.UP;
        } else if (eyePos < pos.getY() + outline.getMin(Axis.Y) && Coconut.mc.world.getBlockState(pos.down()).isReplaceable()) {
            return Direction.DOWN;
        } else {
            BlockPos difference = pos.subtract(Coconut.mc.player.getBlockPos());
            if (Math.abs(difference.getX()) > Math.abs(difference.getZ())) {
                return difference.getX() > 0 ? Direction.WEST : Direction.EAST;
            } else {
                return difference.getZ() > 0 ? Direction.NORTH : Direction.SOUTH;
            }
        }
    }

    private static double getBlockBreakingSpeed(int slot, BlockState block) {
        double speed = Coconut.mc.player.getInventory().getMainStacks().get(slot).getMiningSpeedMultiplier(block);
        if (speed > 1.0) {
            ItemStack tool = Coconut.mc.player.getInventory().getStack(slot);
            int efficiency = Utils.getEnchantmentLevel(tool, Enchantments.EFFICIENCY);
            if (efficiency > 0 && !tool.isEmpty()) {
                speed += efficiency * efficiency + 1;
            }
        }

        if (StatusEffectUtil.hasHaste(Coconut.mc.player)) {
            speed *= 1.0F + (StatusEffectUtil.getHasteAmplifier(Coconut.mc.player) + 1) * 0.2F;
        }

        if (Coconut.mc.player.hasStatusEffect(StatusEffects.MINING_FATIGUE)) {
            float k = switch (Coconut.mc.player.getStatusEffect(StatusEffects.MINING_FATIGUE).getAmplifier()) {
                case 0 -> 0.3F;
                case 1 -> 0.09F;
                case 2 -> 0.0027F;
                default -> 8.1E-4F;
            };
            speed *= k;
        }

        if (Coconut.mc.player.isSubmergedIn(FluidTags.WATER)) {
            speed *= Coconut.mc.player.getAttributeValue(EntityAttributes.SUBMERGED_MINING_SPEED);
        }

        if (!Coconut.mc.player.isOnGround()) {
            speed /= 5.0;
        }

        return speed;
    }

    public enum MobSpawn {
        Never,
        Potential,
        Always;
    }
}
