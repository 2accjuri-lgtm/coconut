package coconut.modules.macros;

import coconut.mixin.ClientPlayerEntityAccessor;
import coconut.mixin.KeyBindingAccessor;
import coconut.util.player.SmoothLook;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.GameOptions;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.PlayerInput;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

final class AncientFarmerMotion {
    /** Normal nur alle so viele Ticks eine Zeile (die Datei reicht dann ~2,5x laenger) ... */
    private static final int SAMPLE_EVERY_TICKS = 10;
    /** ... beim Festhaengen oder in der Luft (Sprung, Sturz) dichter. */
    private static final int SAMPLE_EVERY_TICKS_DETAIL = 4;
    private static final int STALL_START_TICKS = 5;

    private ClientWorld world;
    private Vec3d previousPosition;
    private float previousYaw;
    private int tick;
    private int stallTicks;

    void reset() {
        world = null;
        previousPosition = null;
        stallTicks = 0;
        tick = 0;
    }

    void capture(MinecraftClient client, SmoothLook head, AncientFarmerTrace trace, String phase,
                 Consumer<Map<String, Object>> context) {
        var player = client.player;
        if (client.world == null || player == null || player.input == null) {
            reset();
            return;
        }
        if (world != client.world) {
            reset();
            world = client.world;
        }

        Vec3d position = player.getEntityPos();
        float yaw = player.getYaw();
        float pitch = player.getPitch();
        Vec3d displacement = previousPosition == null ? null : position.subtract(previousPosition);
        boolean discontinuity = displacement != null && displacement.lengthSquared() > 64;
        double yawStep = previousPosition == null ? 0 : angleDelta(yaw, previousYaw);
        previousPosition = position;
        previousYaw = yaw;
        tick++;

        PlayerInput applied = player.input.playerInput;
        PlayerInput requested = requestedInput(client.options);
        double speed = displacement == null ? 0 : displacement.horizontalLength();
        var input = player.input.getMovementInput();
        boolean appliedHorizontal = Math.abs(input.x) + Math.abs(input.y) > 0.01;
        int previousStall = stallTicks;
        stallTicks = isStallTick(appliedHorizontal, player.isOnGround(), displacement != null && !discontinuity, speed)
            ? stallTicks + 1 : 0;
        if (stallTicks == STALL_START_TICKS || stallTicks == 0 && previousStall >= STALL_START_TICKS) {
            trace.event("movement_stall", Map.of(
                "state", stallTicks > 0 ? "started" : "ended",
                "ticks", Math.max(stallTicks, previousStall),
                "collision", player.horizontalCollision, "activity", trace.activityOr(phase)));
        }

        int every = stallTicks > 0 || !player.isOnGround() ? SAMPLE_EVERY_TICKS_DETAIL : SAMPLE_EVERY_TICKS;
        if (tick != 1 && tick % every != 0 && !discontinuity) return;
        var lastSent = (ClientPlayerEntityAccessor) player;
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("phase", phase);
        fields.put("activity", trace.activityOr(phase));
        fields.put("motion_tick", tick);
        fields.put("requested_next", keys(requested));
        fields.put("applied_this_tick", keys(applied));
        fields.put("input_vector", List.of(rounded(input.x), rounded(input.y)));
        fields.put("requested_horizontal", horizontal(requested));
        fields.put("applied_horizontal", appliedHorizontal);
        fields.put("on_ground", player.isOnGround());
        fields.put("horizontal_collision", player.horizontalCollision);
        fields.put("vertical_collision", player.verticalCollision);
        fields.put("sprinting", player.isSprinting());
        fields.put("sneaking", player.isSneaking());
        fields.put("in_lava", player.isInLava());
        fields.put("in_water", player.isTouchingWater());
        fields.put("using_item", player.isUsingItem());
        fields.put("velocity", vector(player.getVelocity()));
        fields.put("discontinuity", discontinuity);
        if (displacement != null && !discontinuity) {
            fields.put("step", vector(displacement));
            fields.put("horizontal_step", rounded(speed));
            fields.put("yaw_step", rounded(yawStep));
        }
        fields.put("stall_ticks", stallTicks);
        fields.put("yaw", rounded(angleDelta(yaw, 0)));
        fields.put("pitch", rounded(pitch));
        fields.put("sent_yaw", rounded(angleDelta(lastSent.coconut$lastYawClient(), 0)));
        fields.put("sent_pitch", rounded(lastSent.coconut$lastPitchClient()));
        fields.put("sent_yaw_error", rounded(angleDelta(yaw, lastSent.coconut$lastYawClient())));
        fields.put("sent_pitch_error", rounded(pitch - lastSent.coconut$lastPitchClient()));
        Float targetYaw = head == null ? null : head.targetYaw();
        Float targetPitch = head == null ? null : head.targetPitch();
        if (targetYaw != null) {
            fields.put("target_yaw", rounded(angleDelta(targetYaw, 0)));
            fields.put("target_yaw_error", rounded(angleDelta(targetYaw, yaw)));
        }
        if (targetPitch != null) {
            fields.put("target_pitch", rounded(targetPitch));
            fields.put("target_pitch_error", rounded(targetPitch - pitch));
        }
        trace.position(fields, "feet", player.getBlockPos());
        context.accept(fields);
        trace.event("motion", fields);
    }

    static double angleDelta(double target, double current) {
        return Math.IEEEremainder(target - current, 360);
    }

    static boolean isStallTick(boolean movingInput, boolean grounded, boolean comparable, double displacement) {
        return movingInput && grounded && comparable && displacement < 0.025;
    }

    static double rounded(double value) {
        return Double.isFinite(value) ? Math.rint(value * 1000) / 1000 : 0;
    }

    private static boolean horizontal(PlayerInput input) {
        return input.forward() != input.backward() || input.left() != input.right();
    }

    private static List<Double> vector(Vec3d v) {
        return List.of(rounded(v.x), rounded(v.y), rounded(v.z));
    }

    private static PlayerInput requestedInput(GameOptions o) {
        return new PlayerInput(down(o.forwardKey), down(o.backKey), down(o.leftKey), down(o.rightKey),
            down(o.jumpKey), down(o.sneakKey), down(o.sprintKey));
    }

    private static boolean down(KeyBinding key) {
        return ((KeyBindingAccessor) key).coconut$isDownRaw();
    }

    private static List<String> keys(PlayerInput input) {
        var keys = new ArrayList<String>(7);
        if (input.forward()) keys.add("forward");
        if (input.backward()) keys.add("back");
        if (input.left()) keys.add("left");
        if (input.right()) keys.add("right");
        if (input.jump()) keys.add("jump");
        if (input.sneak()) keys.add("sneak");
        if (input.sprint()) keys.add("sprint");
        return keys;
    }
}
