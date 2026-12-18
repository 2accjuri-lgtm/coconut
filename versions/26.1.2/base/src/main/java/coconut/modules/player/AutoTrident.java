package coconut.modules.player;

import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.module.Modules;
import coconut.setting.BoolSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.Utils;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import coconut.util.player.Rotations;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.phys.Vec3;

/**
 * Auto Trident: Riptide ueberall. Will man mit einem Riptide-Dreizack schiessen und steht nicht im
 * Wasser (und es regnet nicht), kommt Wasser auf den Block vor einem; laesst man los, wird es
 * wieder aufgenommen - der Eimer ist beim naechsten Mal wieder voll.
 *
 * <p>Warum vor einem und nicht auf der Stelle: so wollte es der Nutzer. Das Wasser fliesst dann
 * in einen hinein - Minecraft laesst Wasser alle 5 Ticks weiterfliessen, also kann man etwa eine
 * Viertelsekunde nach dem Druecken losspannen (Rechtsklick einfach gedrueckt halten, Vanilla
 * versucht es von selbst weiter). Ist vorne kein Platz, kommt das Wasser auf die eigene Stelle.
 *
 * <p>Riptide prueft das Wasser zweimal ({@code TridentItem.use} und {@code onStoppedUsing}):
 * beim Spannen und beim Loslassen. Aufgenommen wird darum erst direkt nach dem Loslassen - am
 * Ende von {@code stopUsingItem} (Mixin), wenn der Schub schon gegeben ist, man sich aber noch
 * nicht bewegt hat und das Wasser noch in Reichweite liegt.
 *
 * <p>Der Eimer zielt beim Server mit dem Blickwinkel aus seinem Wurfpaket
 * ({@code onPlayerInteractItem} setzt ihn daraus). Fuer den einen Eimer-Klick wird darum kurz
 * auf die Stelle geschaut und sofort zurueckgedreht - die Kamera bewegt sich nicht.
 */
public class AutoTrident extends Module {
    /** So lange darf das gesetzte Wasser ungenutzt liegen, dann wird es wieder aufgenommen. */
    private static final int UNUSED_TIMEOUT = 40;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> pickUp = sgGeneral.add(new BoolSetting.Builder()
        .name("pick-up")
        .description("Das Wasser nach dem Loslassen wieder in den Eimer nehmen.")
        .defaultValue(true)
        .build());

    /** Wo das eigene Wasser liegt, sonst {@code null}. */
    private BlockPos placed;

    /** Ticks, seit das Wasser liegt, ohne dass gespannt wurde. */
    private int unusedTicks;

    public AutoTrident() {
        super(Categories.Player, "auto-trident", "Setzt fuer Riptide Wasser vor dich und nimmt es nach dem Schuss wieder auf.", "trident", "riptide", "dreizack");
    }

    @Override
    public void onDeactivate() {
        if (placed != null && mc.player != null) pickUpWater();
        placed = null;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.level == null || mc.gameMode == null) {
            placed = null;
            return;
        }

        if (placed != null) {
            // Schon weg (selbst aufgenommen, weggeflossen)? Dann nichts mehr zu tun
            if (!mc.level.getFluidState(placed).isSource() || !mc.level.getFluidState(placed).is(FluidTags.WATER)) {
                placed = null;
            } else if (mc.player.isUsingItem()) {
                unusedTicks = 0;
            } else if (!mc.options.keyUse.isDown() || ++unusedTicks > UNUSED_TIMEOUT) {
                // Losgelassen, ohne zu spannen - oder zu lange nichts passiert: wieder einsammeln
                pickUpWater();
            }
            return;
        }

        if (mc.screen != null || !mc.options.keyUse.isDown() || mc.player.isUsingItem()) return;
        if (!holdsRiptide() || mc.player.isInWaterOrRain()) return;

        placeWater();
    }

    /** Vom Mixin am Ende von {@code stopUsingItem}: der Schuss ist raus, jetzt das Wasser holen. */
    public static void afterRelease() {
        AutoTrident module = Modules.get(AutoTrident.class);
        if (module != null && module.isActive() && module.placed != null && module.mc.player != null) module.pickUpWater();
    }

    private boolean holdsRiptide() {
        return isRiptide(mc.player.getMainHandItem()) || isRiptide(mc.player.getOffhandItem());
    }

    private static boolean isRiptide(ItemStack stack) {
        return stack.is(Items.TRIDENT) && Utils.hasEnchantment(stack, Enchantments.RIPTIDE);
    }

    // ------------------------------------------------------------------ Wasser

    private void placeWater() {
        FindItemResult bucket = InvUtils.findInHotbar(Items.WATER_BUCKET);
        if (!bucket.found()) return;

        BlockPos feet = mc.player.blockPosition();
        BlockPos front = feet.relative(mc.player.getDirection());
        BlockPos target = canHoldWater(front) ? front : canHoldWater(feet) ? feet : null;
        if (target == null) return;

        // Auf die Oberseite des Blocks darunter schauen: dort setzt der Eimer das Wasser ab
        if (useBucket(bucket.slot(), new Vec3(target.getX() + 0.5, target.getY(), target.getZ() + 0.5))) {
            placed = target;
            unusedTicks = 0;
        }
    }

    private void pickUpWater() {
        BlockPos pos = placed;
        placed = null;
        if (!pickUp.get() || pos == null || !mc.level.getFluidState(pos).isSource()) return;
        if (mc.player.getEyePosition().distanceTo(Vec3.atCenterOf(pos)) > mc.player.blockInteractionRange()) return;

        FindItemResult bucket = InvUtils.findInHotbar(Items.BUCKET);
        if (bucket.found()) useBucket(bucket.slot(), Vec3.atCenterOf(pos));
    }

    /** Passt hier ein Wassereimer hin: leer und ein fester Block darunter, auf den man zielt. */
    private boolean canHoldWater(BlockPos pos) {
        return mc.level.getBlockState(pos).canBeReplaced() && mc.level.getFluidState(pos).isEmpty()
            && !mc.level.getBlockState(pos.below()).getCollisionShape(mc.level, pos.below()).isEmpty();
    }

    /**
     * Eimer im gegebenen Slot benutzen, als wuerde man auf {@code at} schauen: kurz hindrehen,
     * werfen, zurueckdrehen. Das Wurfpaket traegt den Blick, der Server zielt damit.
     */
    private boolean useBucket(int slot, Vec3 at) {
        int before = mc.player.getInventory().getSelectedSlot();
        float yaw = mc.player.getYRot();
        float pitch = mc.player.getXRot();

        mc.player.setYRot((float) Rotations.getYaw(at));
        mc.player.setXRot((float) Rotations.getPitch(at));
        InvUtils.swap(slot, false);
        boolean done = mc.gameMode.useItem(mc.player, InteractionHand.MAIN_HAND).consumesAction();
        if (done) mc.player.swing(InteractionHand.MAIN_HAND);
        InvUtils.swap(before, false);
        mc.player.setYRot(yaw);
        mc.player.setXRot(pitch);
        return done;
    }

    @Override
    public String getInfoString() {
        return placed != null ? "Wasser" : null;
    }
}
