package coconut.util.entity;

import coconut.Coconut;
import coconut.util.player.PlayerUtils;
import coconut.util.render.color.Color;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.fluid.Fluid;
import net.minecraft.fluid.Fluids;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.BlockPos.Mutable;
import net.minecraft.world.GameMode;

public class EntityUtils {
    private static final Mutable testPos = new Mutable();

    private EntityUtils() {
    }

    public static float getTotalHealth(LivingEntity target) {
        return target.getHealth() + target.getAbsorptionAmount();
    }

    public static int getPing(PlayerEntity player) {
        if (Coconut.mc.getNetworkHandler() == null) {
            return 0;
        }

        PlayerListEntry playerListEntry = Coconut.mc.getNetworkHandler().getPlayerListEntry(player.getUuid());
        return playerListEntry == null ? 0 : playerListEntry.getLatency();
    }

    public static GameMode getGameMode(PlayerEntity player) {
        if (player == null) {
            return null;
        }

        PlayerListEntry playerListEntry = Coconut.mc.getNetworkHandler().getPlayerListEntry(player.getUuid());
        return playerListEntry == null ? null : playerListEntry.getGameMode();
    }

    public static boolean isAboveWater(Entity entity) {
        Mutable blockPos = entity.getBlockPos().mutableCopy();
        int bottom = Coconut.mc.world.getBottomY();

        while (blockPos.getY() > bottom) {
            BlockState state = Coconut.mc.world.getBlockState(blockPos);
            if (!state.blocksMovement()) {
                Fluid fluid = state.getFluidState().getFluid();
                if (fluid != Fluids.WATER && fluid != Fluids.FLOWING_WATER) {
                    blockPos.move(0, -1, 0);
                    continue;
                }

                return true;
            }
            break;
        }

        return false;
    }

    public static boolean isInRenderDistance(Entity entity) {
        return entity == null ? false : isInRenderDistance(entity.getX(), entity.getZ());
    }

    public static boolean isInRenderDistance(BlockEntity entity) {
        return entity == null ? false : isInRenderDistance(entity.getPos().getX(), entity.getPos().getZ());
    }

    public static boolean isInRenderDistance(BlockPos pos) {
        return pos == null ? false : isInRenderDistance(pos.getX(), pos.getZ());
    }

    public static boolean isInRenderDistance(double posX, double posZ) {
        double x = Math.abs(Coconut.mc.gameRenderer.getCamera().getCameraPos().x - posX);
        double z = Math.abs(Coconut.mc.gameRenderer.getCamera().getCameraPos().z - posZ);
        double d = (Coconut.mc.options.getViewDistance().getValue() + 1) * 16;
        return x < d && z < d;
    }

    public static String getName(Entity entity) {
        if (entity == null) {
            return null;
        } else {
            return entity instanceof PlayerEntity ? entity.getName().getString() : entity.getType().getName().getString();
        }
    }

    public static Color getColorFromDistance(Entity entity) {
        Color distanceColor = new Color(255, 255, 255);
        double distance = PlayerUtils.distanceToCamera(entity);
        double percent = distance / 60.0;
        if (!(percent < 0.0) && !(percent > 1.0)) {
            int r;
            int g;
            if (percent < 0.5) {
                r = 255;
                g = (int)(255.0 * percent / 0.5);
            } else {
                g = 255;
                r = 255 - (int)(255.0 * (percent - 0.5) / 0.5);
            }

            distanceColor.set(r, g, 0, 255);
            return distanceColor;
        } else {
            distanceColor.set(0, 255, 0, 255);
            return distanceColor;
        }
    }

    public static Color getColorFromHealth(Entity entity, Color nonLivingEntityColor) {
        if (entity instanceof LivingEntity living) {
            float health = living.getHealth();
            float maxHealth = living.getMaxHealth();
            if (maxHealth <= 0.0F) {
                return new Color(nonLivingEntityColor);
            }

            double percent = health / maxHealth;
            percent = Math.max(0.0, Math.min(1.0, percent));
            int r;
            int g;
            if (percent < 0.5) {
                r = 255;
                g = (int)(255.0 * (percent / 0.5));
            } else {
                g = 255;
                r = 255 - (int)(255.0 * ((percent - 0.5) / 0.5));
            }

            return new Color(r, g, 0, 255);
        } else {
            return new Color(nonLivingEntityColor);
        }
    }

    public static EntityType<?> getGroup(Entity entity) {
        return entity.getType();
    }

}
