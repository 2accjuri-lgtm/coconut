package coconut.util.entity;

import coconut.Coconut;
import coconut.util.player.PlayerUtils;
import coconut.util.render.color.Color;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;

public class EntityUtils {
    private static final MutableBlockPos testPos = new MutableBlockPos();

    private EntityUtils() {
    }

    public static float getTotalHealth(LivingEntity target) {
        return target.getHealth() + target.getAbsorptionAmount();
    }

    public static int getPing(Player player) {
        if (Coconut.mc.getConnection() == null) {
            return 0;
        }

        PlayerInfo playerListEntry = Coconut.mc.getConnection().getPlayerInfo(player.getUUID());
        return playerListEntry == null ? 0 : playerListEntry.getLatency();
    }

    public static GameType getGameMode(Player player) {
        if (player == null) {
            return null;
        }

        PlayerInfo playerListEntry = Coconut.mc.getConnection().getPlayerInfo(player.getUUID());
        return playerListEntry == null ? null : playerListEntry.getGameMode();
    }

    public static boolean isAboveWater(Entity entity) {
        MutableBlockPos blockPos = entity.blockPosition().mutable();
        int bottom = Coconut.mc.level.getMinY();

        while (blockPos.getY() > bottom) {
            BlockState state = Coconut.mc.level.getBlockState(blockPos);
            if (!state.blocksMotion()) {
                Fluid fluid = state.getFluidState().getType();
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
        return entity == null ? false : isInRenderDistance(entity.getBlockPos().getX(), entity.getBlockPos().getZ());
    }

    public static boolean isInRenderDistance(BlockPos pos) {
        return pos == null ? false : isInRenderDistance(pos.getX(), pos.getZ());
    }

    public static boolean isInRenderDistance(double posX, double posZ) {
        double x = Math.abs(Coconut.mc.gameRenderer.mainCamera().position().x - posX);
        double z = Math.abs(Coconut.mc.gameRenderer.mainCamera().position().z - posZ);
        double d = (Coconut.mc.options.renderDistance().get() + 1) * 16;
        return x < d && z < d;
    }

    public static String getName(Entity entity) {
        if (entity == null) {
            return null;
        } else {
            return entity instanceof Player ? entity.getName().getString() : entity.getType().getDescription().getString();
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
