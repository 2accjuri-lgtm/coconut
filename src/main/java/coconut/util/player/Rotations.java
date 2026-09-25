package coconut.util.player;

import coconut.Coconut;
import coconut.event.events.entity.SendMovementPacketsEvent;
import coconut.event.events.world.TickEvent;
import coconut.config.Config;
import coconut.util.entity.Target;
import coconut.util.misc.Pool;
import java.util.ArrayList;
import java.util.List;
import coconut.event.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket.LookAndOnGround;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

public class Rotations {
    private static final Pool<Rotations.Rotation> rotationPool = new Pool<>(Rotations.Rotation::new);
    private static final List<Rotations.Rotation> rotations = new ArrayList<>();
    public static float serverYaw;
    public static float serverPitch;
    public static int rotationTimer;
    private static float preYaw;
    private static float prePitch;
    private static int i = 0;
    private static Rotations.Rotation lastRotation;
    private static int lastRotationTimer;
    private static boolean sentLastRotation;
    public static boolean rotating = false;

    private Rotations() {
    }

    public static void init() {
        Coconut.EVENTS.subscribe(Rotations.class);
    }

    public static void rotate(double yaw, double pitch, int priority, boolean clientSide, Runnable callback) {
        Rotations.Rotation rotation = rotationPool.get();
        rotation.set(yaw, pitch, priority, clientSide, callback);
        int i = 0;

        while (i < rotations.size() && priority <= rotations.get(i).priority) {
            i++;
        }

        rotations.add(i, rotation);
    }

    public static void rotate(double yaw, double pitch, int priority, Runnable callback) {
        rotate(yaw, pitch, priority, false, callback);
    }

    public static void rotate(double yaw, double pitch, Runnable callback) {
        rotate(yaw, pitch, 0, callback);
    }

    public static void rotate(double yaw, double pitch, int priority) {
        rotate(yaw, pitch, priority, null);
    }

    public static void rotate(double yaw, double pitch) {
        rotate(yaw, pitch, 0, null);
    }

    private static void resetLastRotation() {
        if (lastRotation != null) {
            rotationPool.free(lastRotation);
            lastRotation = null;
            lastRotationTimer = 0;
        }
    }

    @EventHandler
    private static void onSendMovementPacketsPre(SendMovementPacketsEvent.Pre event) {
        if (Coconut.mc.getCameraEntity() == Coconut.mc.player) {
            sentLastRotation = false;
            if (!rotations.isEmpty()) {
                rotating = true;
                resetLastRotation();
                Rotations.Rotation rotation = rotations.get(i);
                setupMovementPacketRotation(rotation);
                if (rotations.size() > 1) {
                    rotationPool.free(rotation);
                }

                i++;
            } else if (lastRotation != null) {
                if (lastRotationTimer >= Config.get().rotationHoldTicks.get()) {
                    resetLastRotation();
                    rotating = false;
                } else {
                    setupMovementPacketRotation(lastRotation);
                    sentLastRotation = true;
                    lastRotationTimer++;
                }
            }
        }
    }

    private static void setupMovementPacketRotation(Rotations.Rotation rotation) {
        setClientRotation(rotation);
        setCamRotation(rotation.yaw, rotation.pitch);
    }

    private static void setClientRotation(Rotations.Rotation rotation) {
        preYaw = Coconut.mc.player.getYaw();
        prePitch = Coconut.mc.player.getPitch();
        Coconut.mc.player.setYaw((float)rotation.yaw);
        Coconut.mc.player.setPitch((float)rotation.pitch);
    }

    @EventHandler
    private static void onSendMovementPacketsPost(SendMovementPacketsEvent.Post event) {
        if (!rotations.isEmpty()) {
            if (Coconut.mc.getCameraEntity() == Coconut.mc.player) {
                rotations.get(i - 1).runCallback();
                if (rotations.size() == 1) {
                    lastRotation = rotations.get(i - 1);
                }

                resetPreRotation();
            }

            for (; i < rotations.size(); i++) {
                Rotations.Rotation rotation = rotations.get(i);
                setCamRotation(rotation.yaw, rotation.pitch);
                if (rotation.clientSide) {
                    setClientRotation(rotation);
                }

                rotation.sendPacket();
                if (rotation.clientSide) {
                    resetPreRotation();
                }

                if (i == rotations.size() - 1) {
                    lastRotation = rotation;
                } else {
                    rotationPool.free(rotation);
                }
            }

            rotations.clear();
            i = 0;
        } else if (sentLastRotation) {
            resetPreRotation();
        }
    }

    private static void resetPreRotation() {
        Coconut.mc.player.setYaw(preYaw);
        Coconut.mc.player.setPitch(prePitch);
    }

    @EventHandler
    private static void onTick(TickEvent.Pre event) {
        rotationTimer++;
    }

    public static double getYaw(Entity entity) {
        return Coconut.mc.player.getYaw()
            + MathHelper.wrapDegrees(
                (float)Math.toDegrees(Math.atan2(entity.getZ() - Coconut.mc.player.getZ(), entity.getX() - Coconut.mc.player.getX()))
                    - 90.0F
                    - Coconut.mc.player.getYaw()
            );
    }

    public static double getYaw(Vec3d pos) {
        return Coconut.mc.player.getYaw()
            + MathHelper.wrapDegrees(
                (float)Math.toDegrees(Math.atan2(pos.getZ() - Coconut.mc.player.getZ(), pos.getX() - Coconut.mc.player.getX()))
                    - 90.0F
                    - Coconut.mc.player.getYaw()
            );
    }

    public static double getPitch(Vec3d pos) {
        double diffX = pos.getX() - Coconut.mc.player.getX();
        double diffY = pos.getY() - (Coconut.mc.player.getY() + Coconut.mc.player.getEyeHeight(Coconut.mc.player.getPose()));
        double diffZ = pos.getZ() - Coconut.mc.player.getZ();
        double diffXZ = Math.sqrt(diffX * diffX + diffZ * diffZ);
        return Coconut.mc.player.getPitch()
            + MathHelper.wrapDegrees((float)(-Math.toDegrees(Math.atan2(diffY, diffXZ))) - Coconut.mc.player.getPitch());
    }

    public static double getPitch(Entity entity, Target target) {
        double y;
        if (target == Target.Head) {
            y = entity.getEyeY();
        } else if (target == Target.Body) {
            y = entity.getY() + entity.getHeight() / 2.0F;
        } else {
            y = entity.getY();
        }

        double diffX = entity.getX() - Coconut.mc.player.getX();
        double diffY = y - (Coconut.mc.player.getY() + Coconut.mc.player.getEyeHeight(Coconut.mc.player.getPose()));
        double diffZ = entity.getZ() - Coconut.mc.player.getZ();
        double diffXZ = Math.sqrt(diffX * diffX + diffZ * diffZ);
        return Coconut.mc.player.getPitch()
            + MathHelper.wrapDegrees((float)(-Math.toDegrees(Math.atan2(diffY, diffXZ))) - Coconut.mc.player.getPitch());
    }

    public static double getPitch(Entity entity) {
        return getPitch(entity, Target.Body);
    }

    public static double getYaw(BlockPos pos) {
        return Coconut.mc.player.getYaw()
            + MathHelper.wrapDegrees(
                (float)Math.toDegrees(Math.atan2(pos.getZ() + 0.5 - Coconut.mc.player.getZ(), pos.getX() + 0.5 - Coconut.mc.player.getX()))
                    - 90.0F
                    - Coconut.mc.player.getYaw()
            );
    }

    public static double getPitch(BlockPos pos) {
        double diffX = pos.getX() + 0.5 - Coconut.mc.player.getX();
        double diffY = pos.getY() + 0.5 - (Coconut.mc.player.getY() + Coconut.mc.player.getEyeHeight(Coconut.mc.player.getPose()));
        double diffZ = pos.getZ() + 0.5 - Coconut.mc.player.getZ();
        double diffXZ = Math.sqrt(diffX * diffX + diffZ * diffZ);
        return Coconut.mc.player.getPitch()
            + MathHelper.wrapDegrees((float)(-Math.toDegrees(Math.atan2(diffY, diffXZ))) - Coconut.mc.player.getPitch());
    }

    public static void setCamRotation(double yaw, double pitch) {
        serverYaw = (float)yaw;
        serverPitch = (float)pitch;
        rotationTimer = 0;
    }

    private static class Rotation {
        public double yaw;
        public double pitch;
        public int priority;
        public boolean clientSide;
        public Runnable callback;

        public void set(double yaw, double pitch, int priority, boolean clientSide, Runnable callback) {
            this.yaw = yaw;
            this.pitch = pitch;
            this.priority = priority;
            this.clientSide = clientSide;
            this.callback = callback;
        }

        public void sendPacket() {
            Coconut.mc
                .getNetworkHandler()
                .sendPacket(
                    new LookAndOnGround((float)this.yaw, (float)this.pitch, Coconut.mc.player.isOnGround(), Coconut.mc.player.horizontalCollision)
                );
            this.runCallback();
        }

        public void runCallback() {
            if (this.callback != null) {
                this.callback.run();
            }
        }
    }
}
