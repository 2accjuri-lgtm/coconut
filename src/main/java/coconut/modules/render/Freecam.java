package coconut.modules.render;

import coconut.event.events.game.GameLeftEvent;
import coconut.event.events.game.OpenScreenEvent;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.event.events.input.MouseScrollEvent;
import coconut.event.events.packet.PacketEvent;
import coconut.event.events.render.Render3DEvent;
import coconut.event.events.world.ChunkOcclusionEvent;
import coconut.event.events.world.TickEvent;
import coconut.render.ShapeMode;
import coconut.setting.BoolSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.util.Utils;
import coconut.util.misc.input.Input;
import coconut.util.misc.input.KeyAction;
import coconut.util.render.color.SettingColor;
import coconut.event.EventHandler;
import net.minecraft.client.option.Perspective;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.ProjectileUtil;
import net.minecraft.network.packet.s2c.play.DeathMessageS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerRespawnS2CPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.hit.HitResult.Type;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.RaycastContext.FluidHandling;
import net.minecraft.world.RaycastContext.ShapeType;
import org.joml.Vector3d;

public class Freecam extends Module {
    /** Wackeln und FOV-Effekte aus, solange die Kamera frei ist. */
    private static final boolean STATIC_VIEW = true;
    /** Chunks beim Umschalten neu laden - sonst verschluckt die Hoehlen-Ausblendung Bloecke. */
    private static final boolean RELOAD_CHUNKS = true;
    /** Beim Verlassen des Servers aus - sonst startet man mit freier Kamera im naechsten. */
    private static final boolean TOGGLE_ON_LOG = true;

    /** Wie stark das Mausrad das Tempo aendert. */
    private static final double SPEED_SCROLL = 1.0;
    /** Abbau-Reichweite, gemessen von der echten Spielerposition. */
    private static final double REACH = 5.0;
    /** Wie schnell die Kamera ausrollt. */
    private static final double FRICTION = 0.8;
    /** Farbe des Blocks, der gerade abgebaut wird. */
    private static final SettingColor REACH_COLOR = new SettingColor(255, 255, 255, 50);

    private final SettingGroup sgGeneral = this.settings.getDefaultGroup();

    private final Setting<Double> speed = this.sgGeneral.add(new DoubleSetting.Builder()
        .name("speed")
        .description("Tempo der Kamera. Mit dem Mausrad aenderbar.")
        .onChanged(aDouble -> this.speedValue = aDouble)
        .defaultValue(1.0)
        .min(0.0)
        .build());

    private final Setting<Boolean> autoWalk = this.sgGeneral.add(new BoolSetting.Builder()
        .name("auto-walk")
        .description("Lief man beim Einschalten, laeuft der Koerper von selbst weiter.")
        .defaultValue(true)
        .build());

    public final Vector3d pos = new Vector3d();
    public final Vector3d prevPos = new Vector3d();
    private Perspective perspective;
    private double speedValue;
    public float yaw;
    public float pitch;
    public float lastYaw;
    public float lastPitch;
    private double velX;
    private double velY;
    private double velZ;
    private double fovScale;
    private boolean bobView;
    private boolean forward;
    private boolean backward;
    private boolean right;
    private boolean left;
    private boolean up;
    private boolean down;
    private boolean isSneaking;
    private boolean attackWasPressed;
    private boolean autoWalking;

    public Freecam() {
        super(Categories.Render, "freecam", "Freie Kamera - abgebaut wird weiter von der echten Position aus.");
    }

    @Override
    public void onActivate() {
        // Aus dem Hauptmenue heraus gibt es nichts, wovon die Kamera sich loesen koennte
        if (this.mc.player == null || this.mc.world == null) {
            this.toggle();
            return;
        }

        this.fovScale = this.mc.options.getFovEffectScale().getValue();
        this.bobView = this.mc.options.getBobView().getValue();
        if (STATIC_VIEW) {
            this.mc.options.getFovEffectScale().setValue(0.0);
            this.mc.options.getBobView().setValue(false);
        }

        this.yaw = this.mc.player.getYaw();
        this.pitch = this.mc.player.getPitch();
        this.perspective = this.mc.options.getPerspective();
        this.speedValue = this.speed.get();
        Utils.set(this.pos, this.mc.gameRenderer.getCamera().getCameraPos());
        Utils.set(this.prevPos, this.mc.gameRenderer.getCamera().getCameraPos());
        if (this.mc.options.getPerspective() == Perspective.THIRD_PERSON_FRONT) {
            this.yaw += 180.0F;
            this.pitch *= -1.0F;
        }

        this.lastYaw = this.yaw;
        this.lastPitch = this.pitch;
        this.velX = this.velY = this.velZ = 0.0;
        this.isSneaking = this.mc.options.sneakKey.isPressed();
        // Neben der echten Taste zaehlt auch, was ein anderes Modul gerade haelt
        this.forward = held(this.mc.options.forwardKey);
        this.backward = held(this.mc.options.backKey);
        this.right = held(this.mc.options.rightKey);
        this.left = held(this.mc.options.leftKey);
        this.up = held(this.mc.options.jumpKey);
        this.down = held(this.mc.options.sneakKey);
        this.attackWasPressed = false;

        // Wer beim Umschalten losgelaufen ist, soll nicht mitten im Schritt einfrieren
        this.autoWalking = this.autoWalk.get() && this.forward;

        this.unpress();
        if (RELOAD_CHUNKS) {
            this.mc.worldRenderer.reload();
        }
    }

    @Override
    public void onDeactivate() {
        if (RELOAD_CHUNKS) {
            this.mc.execute(this.mc.worldRenderer::reload);
        }

        this.mc.options.setPerspective(this.perspective);
        if (STATIC_VIEW) {
            this.mc.options.getFovEffectScale().setValue(this.fovScale);
            this.mc.options.getBobView().setValue(this.bobView);
        }

        this.isSneaking = false;

        if (this.autoWalking) {
            this.mc.options.forwardKey.setPressed(false);
            this.autoWalking = false;
        }
    }

    @EventHandler
    private void onOpenScreen(OpenScreenEvent event) {
        this.unpress();
        this.prevPos.set(this.pos);
        this.lastYaw = this.yaw;
        this.lastPitch = this.pitch;
    }

    private static boolean held(net.minecraft.client.option.KeyBinding key) {
        return Input.isPressed(key) || key.isPressed();
    }

    private void unpress() {
        this.mc.options.forwardKey.setPressed(false);
        this.mc.options.backKey.setPressed(false);
        this.mc.options.rightKey.setPressed(false);
        this.mc.options.leftKey.setPressed(false);
        this.mc.options.jumpKey.setPressed(false);
        this.mc.options.sneakKey.setPressed(false);
    }

    @EventHandler
    private void onTickPre(TickEvent.Pre event) {
        while (this.mc.options.attackKey.wasPressed()) {
            this.attackWasPressed = true;
        }

        // Der Tastendruck wird fuer die Kamera abgefangen - fuer den Koerper wird er hier gehalten
        if (this.autoWalking && this.mc.currentScreen == null) {
            this.mc.options.forwardKey.setPressed(true);
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (this.mc.player != null && this.mc.world != null && this.mc.interactionManager != null && this.mc.options.attackKey.isPressed()) {
            Vec3d eyePos = this.mc.player.getEyePos();
            Vec3d lookVec = this.lookVector();
            Vec3d targetVec = eyePos.add(lookVec.multiply(REACH));
            HitResult ray = this.mc.world.raycast(new RaycastContext(eyePos, targetVec, ShapeType.OUTLINE, FluidHandling.NONE, this.mc.player));
            if (ray.getType() == Type.BLOCK) {
                BlockHitResult blockHit = (BlockHitResult)ray;
                BlockPos targetPos = blockHit.getBlockPos();
                if (this.attackWasPressed) {
                    this.mc.interactionManager.attackBlock(targetPos, blockHit.getSide());
                }

                if (this.mc.interactionManager.updateBlockBreakingProgress(targetPos, blockHit.getSide())) {
                    this.mc.player.swingHand(Hand.MAIN_HAND);
                }
            }

            EntityHitResult entityRay = ProjectileUtil.raycast(
                this.mc.player,
                eyePos,
                targetVec,
                this.mc.player.getBoundingBox().stretch(lookVec.multiply(REACH)).expand(1.0),
                e -> !e.isSpectator() && e.canHit(),
                REACH * REACH
            );
            if (entityRay != null && this.attackWasPressed) {
                this.mc.interactionManager.attackEntity(this.mc.player, entityRay.getEntity());
                this.mc.player.swingHand(Hand.MAIN_HAND);
            }
        }

        this.attackWasPressed = false;
        if (this.mc.getCameraEntity().isInsideWall()) {
            this.mc.getCameraEntity().noClip = true;
        }

        if (!this.perspective.isFirstPerson()) {
            this.mc.options.setPerspective(Perspective.FIRST_PERSON);
        }

        Vec3d forward = Vec3d.fromPolar(0.0F, this.yaw);
        Vec3d right = Vec3d.fromPolar(0.0F, this.yaw + 90.0F);
        double targetVelX = 0.0;
        double targetVelY = 0.0;
        double targetVelZ = 0.0;

        double s = 0.5;
        if (Input.isPressed(this.mc.options.sprintKey)) {
            s = 1.0;
        }

        boolean moveForward = false;
        if (this.forward) {
            targetVelX += forward.x * s * this.speedValue;
            targetVelZ += forward.z * s * this.speedValue;
            moveForward = true;
        }

        if (this.backward) {
            targetVelX -= forward.x * s * this.speedValue;
            targetVelZ -= forward.z * s * this.speedValue;
            moveForward = true;
        }

        boolean moveRight = false;
        if (this.right) {
            targetVelX += right.x * s * this.speedValue;
            targetVelZ += right.z * s * this.speedValue;
            moveRight = true;
        }

        if (this.left) {
            targetVelX -= right.x * s * this.speedValue;
            targetVelZ -= right.z * s * this.speedValue;
            moveRight = true;
        }

        if (moveForward && moveRight) {
            double diagonal = 1.0 / Math.sqrt(2.0);
            targetVelX *= diagonal;
            targetVelZ *= diagonal;
        }

        if (this.up) {
            targetVelY += s * this.speedValue;
        }

        if (this.down) {
            targetVelY -= s * this.speedValue;
        }

        double f = FRICTION;
        this.velX = this.velX * f + targetVelX * (1.0 - f);
        this.velY = this.velY * f + targetVelY * (1.0 - f);
        this.velZ = this.velZ * f + targetVelZ * (1.0 - f);
        this.prevPos.set(this.pos);
        this.pos.set(this.pos.x + this.velX, this.pos.y + this.velY, this.pos.z + this.velZ);
    }

    @EventHandler(priority = 100)
    public void onKey(KeyEvent event) {
        if (!Input.isKeyPressed(292)) {
            if (!this.checkGuiMove()) {
                if (this.onInput(event.key(), event.action)) {
                    event.cancel();
                }
            }
        }
    }

    @EventHandler(priority = 100)
    private void onMouseClick(MouseClickEvent event) {
        if (!this.checkGuiMove()) {
            if (this.onInput(event.button(), event.action)) {
                event.cancel();
            }
        }
    }

    private boolean onInput(int key, KeyAction action) {
        if (Input.getKey(this.mc.options.forwardKey) == key) {
            this.forward = action != KeyAction.Release;
            this.mc.options.forwardKey.setPressed(false);
        } else if (Input.getKey(this.mc.options.backKey) == key) {
            this.backward = action != KeyAction.Release;
            this.mc.options.backKey.setPressed(false);
        } else if (Input.getKey(this.mc.options.rightKey) == key) {
            this.right = action != KeyAction.Release;
            this.mc.options.rightKey.setPressed(false);
        } else if (Input.getKey(this.mc.options.leftKey) == key) {
            this.left = action != KeyAction.Release;
            this.mc.options.leftKey.setPressed(false);
        } else if (Input.getKey(this.mc.options.jumpKey) == key) {
            this.up = action != KeyAction.Release;
            this.mc.options.jumpKey.setPressed(false);
        } else {
            if (Input.getKey(this.mc.options.sneakKey) != key) {
                return false;
            }

            this.down = action != KeyAction.Release;
            this.mc.options.sneakKey.setPressed(false);
        }

        return true;
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (this.mc.options.attackKey.isPressed() && this.mc.player != null) {
            Vec3d eyePos = this.mc.player.getEyePos();
            Vec3d targetVec = eyePos.add(this.lookVector().multiply(REACH));
            HitResult ray = this.mc.world.raycast(new RaycastContext(eyePos, targetVec, ShapeType.OUTLINE, FluidHandling.NONE, this.mc.player));
            if (ray.getType() == Type.BLOCK) {
                BlockPos targetPos = ((BlockHitResult)ray).getBlockPos();
                event.renderer.box(targetPos, REACH_COLOR, REACH_COLOR, ShapeMode.Both, 0);
            }
        }
    }

    @EventHandler(priority = -100)
    private void onMouseScroll(MouseScrollEvent event) {
        if (SPEED_SCROLL > 0.0 && this.mc.currentScreen == null) {
            this.speedValue = this.speedValue + event.value * 0.25 * (SPEED_SCROLL * this.speedValue);
            if (this.speedValue < 0.1) {
                this.speedValue = 0.1;
            }

            event.cancel();
        }
    }

    @EventHandler
    private void onChunkOcclusion(ChunkOcclusionEvent event) {
        event.cancel();
    }

    @EventHandler
    private void onGameLeft(GameLeftEvent event) {
        if (TOGGLE_ON_LOG) {
            this.toggle();
        }
    }

    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        if (event.packet instanceof DeathMessageS2CPacket packet) {
            Entity entity = this.mc.world.getEntityById(packet.playerId());
            if (entity == this.mc.player) {
                this.toggle();
                this.info("Aus, weil du gestorben bist.");
            }
        } else if (event.packet instanceof PlayerRespawnS2CPacket && this.isActive()) {
            this.toggle();
            this.info("Aus, weil du die Dimension gewechselt hast.");
        }
    }

    private boolean checkGuiMove() {
        return this.mc.currentScreen != null;
    }

    public void changeLookDirection(double deltaX, double deltaY) {
        this.lastYaw = this.yaw;
        this.lastPitch = this.pitch;
        this.yaw += (float)deltaX;
        this.pitch += (float)deltaY;
        this.pitch = MathHelper.clamp(this.pitch, -90.0F, 90.0F);
    }

    /**
     * Wohin der Strahl zum Abbauen geht.
     *
     * <p>Ausgangspunkt sind immer die echten Augen - abgebaut wird also nur, was in
     * Reichweite des Koerpers liegt. Die Richtung ist die des Koerpers, denn der bleibt
     * stehen und schaut weiter dorthin, wohin man vor dem Umschalten sah.
     */
    private Vec3d lookVector() {
        return this.mc.player.getRotationVec(1.0F);
    }

    @Override
    public String getInfoString() {
        return String.format("%.1fx", this.speedValue);
    }

    public boolean staySneaking() {
        return this.isActive() && !this.mc.player.getAbilities().flying && this.isSneaking;
    }

    public double getX(float tickDelta) {
        return MathHelper.lerp(tickDelta, this.prevPos.x, this.pos.x);
    }

    public double getY(float tickDelta) {
        return MathHelper.lerp(tickDelta, this.prevPos.y, this.pos.y);
    }

    public double getZ(float tickDelta) {
        return MathHelper.lerp(tickDelta, this.prevPos.z, this.pos.z);
    }

    public double getYaw(float tickDelta) {
        return MathHelper.lerp(tickDelta, this.lastYaw, this.yaw);
    }

    public double getPitch(float tickDelta) {
        return MathHelper.lerp(tickDelta, this.lastPitch, this.pitch);
    }
}
