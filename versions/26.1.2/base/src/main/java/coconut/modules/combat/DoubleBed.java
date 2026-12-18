package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.input.KeyEvent;
import coconut.event.events.input.MouseClickEvent;
import coconut.event.events.world.TickEvent;
import coconut.mixin.ClientPlayerEntityAccessor;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.IntSetting;
import coconut.setting.KeybindSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.misc.Keybind;
import coconut.util.misc.input.KeyAction;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import coconut.util.player.SlotUtils;
import coconut.util.world.BlockUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Double Bed: im Nether und im End explodieren Betten beim Benutzen - hier zwei hintereinander.
 *
 * <p>Ablauf je Bett: das Bett auf den Block im Fadenkreuz setzen und im selben Tick
 * anklicken. Der Server arbeitet beides der Reihe nach ab, das Bett steht also, wenn der Klick
 * kommt, und fliegt sofort in die Luft (Staerke 5, mit Feuer). Beim Double Bed danach das
 * Ganze ein zweites Mal: sobald das erste Bett weg ist, wird die Stelle neu gesucht - meist ist
 * dort jetzt ein Krater, dann kommt das zweite Bett in die Naehe, wo es Platz hat.
 *
 * <p>Ob Betten explodieren, entscheidet das Spiel ueber die Umgebungs-Eigenschaft
 * {@code BED_RULE_GAMEPLAY} ({@code BedBlock.onUse}) - dieselbe Frage stellt das Modul, bevor
 * es irgendetwas setzt. In der Oberwelt passiert also nichts.
 *
 * <p>Das Kopfende zeigt in Blickrichtung (so legt das Spiel Betten); dort muss auch Platz sein.
 * Betten stapeln nicht: fuer zwei hintereinander braucht es zwei Betten in der Hotbar - der
 * Refill haelt sie bereit. Achtung: die Explosion trifft auch einen selbst, wenn man nah steht.
 */
public class DoubleBed extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgRefill = settings.createGroup("Refill");

    private final Setting<Keybind> bedKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("bed-key")
        .description("Taste: ein Bett auf den Block im Fadenkreuz setzen und sofort zuenden.")
        .defaultValue(Keybind.none())
        .build());

    private final Setting<Keybind> doubleKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("double-key")
        .description("Taste: zwei Betten hintereinander - setzen, zuenden, dann gleich das zweite.")
        .defaultValue(Keybind.none())
        .build());

    private final Setting<Boolean> switchBack = sgGeneral.add(new BoolSetting.Builder()
        .name("switch-back")
        .description("Danach zurueck auf den Slot von vorher.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> refill = sgRefill.add(new BoolSetting.Builder()
        .name("refill")
        .description("Verbrauchte Betten aus dem Inventar in die Hotbar nachlegen. Betten stapeln nicht - jedes braucht einen Slot.")
        .defaultValue(true)
        .build());

    private final Setting<Integer> bedsInHotbar = sgRefill.add(new IntSetting.Builder()
        .name("beds-in-hotbar")
        .description("So viele Betten sollen in der Hotbar liegen. Nachgelegt wird nur in leere Slots.")
        .defaultValue(2)
        .range(1, 9)
        .sliderRange(1, 5)
        .visible(() -> refill.get() && this.bedSlot.get() == 0 && this.bedSlot2.get() == 0)
        .build());

    private final Setting<Integer> bedSlot = sgRefill.add(new IntSetting.Builder()
        .name("bed-slot")
        .description("Fester Hotbar-Slot (1-9) fuer ein Bett. Liegt dort etwas anderes, wird es ins Inventar getauscht. 0 = automatisch.")
        .defaultValue(0)
        .range(0, 9)
        .sliderRange(0, 9)
        .visible(refill::get)
        .build());

    private final Setting<Integer> bedSlot2 = sgRefill.add(new IntSetting.Builder()
        .name("bed-slot-2")
        .description("Zweiter fester Slot (1-9) fuer ein Bett - fuer Double Bed. 0 = keiner.")
        .defaultValue(0)
        .range(0, 9)
        .sliderRange(0, 9)
        .visible(refill::get)
        .build());

    private final Setting<Integer> refillDelay = sgRefill.add(new IntSetting.Builder()
        .name("refill-delay")
        .description("Ticks zwischen zwei Nachlege-Klicks. 0 = jeden Tick.")
        .defaultValue(0)
        .range(0, 20)
        .sliderRange(0, 10)
        .visible(refill::get)
        .build());

    /** So lange wird auf die Explosion gewartet, dann geht es trotzdem weiter. */
    private static final int BOOM_TIMEOUT = 20;

    /** Ein laufender Ablauf: wie viele Betten noch, wo das letzte stand. */
    private int bedsLeft;
    private BlockPos lastFoot;
    private Direction lastFacing;
    private int waitTicks = -1;
    private int originalSlot = -1;

    private int refillWait;
    private final boolean[] bedSlots = new boolean[9];

    public DoubleBed() {
        super(Categories.Combat, "double-bed", "Setzt und zuendet Betten im Nether/End - einzeln oder zwei hintereinander.", "bed", "bett", "bedbomb");
    }

    @Override
    public void onDeactivate() {
        finish();
    }

    @EventHandler
    private void onKey(KeyEvent event) {
        if (event.action != KeyAction.Press || mc.screen != null) return;
        if (bedKey.get().matches(event.input)) start(1);
        else if (doubleKey.get().matches(event.input)) start(2);
    }

    @EventHandler
    private void onMouse(MouseClickEvent event) {
        if (event.action != KeyAction.Press || mc.screen != null) return;
        if (bedKey.get().matches(event.input)) start(1);
        else if (doubleKey.get().matches(event.input)) start(2);
    }

    private void start(int beds) {
        if (mc.player == null || mc.level == null || bedsLeft > 0) return;

        if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
            warning("Dafuer auf einen Block schauen.");
            return;
        }
        BlockPos foot = hit.getDirection() == Direction.UP ? hit.getBlockPos().above() : hit.getBlockPos().relative(hit.getDirection());
        if (!bedsExplode(foot)) {
            warning("Hier explodieren Betten nicht - nur im Nether und im End.");
            return;
        }
        Direction facing = mc.player.getDirection();
        if (!canPlaceBed(foot, facing)) {
            warning("Kein Platz fuers Bett (Fussende und Kopfende in Blickrichtung muessen frei sein, in Reichweite).");
            return;
        }

        originalSlot = mc.player.getInventory().getSelectedSlot();
        bedsLeft = beds;
        if (!placeAndDetonate(foot, facing)) finish();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.level == null) {
            bedsLeft = 0;
            waitTicks = -1;
            return;
        }

        refillTick();

        if (bedsLeft <= 0 || waitTicks < 0) return;
        if (mc.screen != null) {
            finish();
            return;
        }

        // Warten, bis das letzte Bett weg ist (plus ein Tick fuer die Blockupdates der Explosion)
        waitTicks++;
        boolean gone = !(mc.level.getBlockState(lastFoot).getBlock() instanceof BedBlock);
        if (!(gone && waitTicks >= 2) && waitTicks <= BOOM_TIMEOUT) return;

        BlockPos next = nextFoot();
        if (next == null) {
            warning("Fuer das naechste Bett ist keine Stelle in Reichweite frei.");
            finish();
            return;
        }
        if (!placeAndDetonate(next, lastFacing)) finish();
    }

    /**
     * Bett setzen und im selben Tick anklicken. Gesetzt wird von der Oberseite des Blocks darunter
     * aus - fester Trefferpunkt, nicht das Fadenkreuz; geklickt aufs Fussende.
     */
    private boolean placeAndDetonate(BlockPos foot, Direction facing) {
        FindItemResult bed = InvUtils.findInHotbar(stack -> stack.is(ItemTags.BEDS));
        if (!bed.found()) {
            warning("Kein Bett in der Hotbar.");
            return false;
        }

        BlockHitResult place = new BlockHitResult(new Vec3(foot.getX() + 0.5, foot.getY(), foot.getZ() + 0.5), Direction.UP, foot.below(), false);
        BlockHitResult use = new BlockHitResult(Vec3.atCenterOf(foot), Direction.UP, foot, false);

        InvUtils.swap(bed.slot(), false);
        BlockUtils.interact(place, InteractionHand.MAIN_HAND, true);
        BlockUtils.interact(use, InteractionHand.MAIN_HAND, true);

        bedsLeft--;
        lastFoot = foot;
        lastFacing = facing;
        waitTicks = 0;
        if (bedsLeft <= 0) finish();
        return true;
    }

    /**
     * Stelle fuer das naechste Bett: die alte, wenn dort wieder Platz ist - sonst die naechste
     * in der Naehe (2 Bloecke zur Seite, 3 tief, 1 hoch), die in Reichweite ist, Platz fuers
     * Kopfende hat und einen Block darunter, auf den man es setzen kann.
     */
    private BlockPos nextFoot() {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dy = 1; dy >= -3; dy--) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos pos = lastFoot.offset(dx, dy, dz);
                    double distance = pos.distSqr(lastFoot);
                    if (distance >= bestDistance || !canPlaceBed(pos, lastFacing)) continue;
                    best = pos;
                    bestDistance = distance;
                }
            }
        }
        return best;
    }

    /** Passt hier ein Bett hin: Fuss- und Kopfende frei, fester Block unter dem Fussende, alles in Reichweite. */
    private boolean canPlaceBed(BlockPos foot, Direction facing) {
        BlockPos head = foot.relative(facing);
        return replaceable(foot) && replaceable(head)
            && !mc.level.getBlockState(foot.below()).getCollisionShape(mc.level, foot.below()).isEmpty()
            && mc.player.getEyePosition().distanceTo(Vec3.atCenterOf(foot)) <= mc.player.blockInteractionRange()
            && bedsExplode(foot);
    }

    private boolean replaceable(BlockPos pos) {
        BlockState state = mc.level.getBlockState(pos);
        return state.canBeReplaced() && state.getFluidState().isEmpty();
    }

    /**
     * Explodieren Betten an dieser Stelle? Im Spiel entscheidet {@code BED_RULE_GAMEPLAY}
     * ({@code BedBlock.onUse}) - diese Gameplay-Eigenschaft kennt aber nur der Server, beim
     * Client steht dort der Oberwelt-Standard. Darum zaehlen Nether und End, und die
     * Eigenschaft nur zusaetzlich.
     */
    private boolean bedsExplode(BlockPos pos) {
        var dimension = mc.level.dimension();
        if (dimension == Level.NETHER || dimension == Level.END) return true;
        return mc.level.environmentAttributes().getValue(EnvironmentAttributes.BED_RULE, pos).explodes();
    }

    private void finish() {
        if (switchBack.get() && originalSlot != -1 && mc.player != null) InvUtils.swap(originalSlot, false);
        originalSlot = -1;
        bedsLeft = 0;
        waitTicks = -1;
    }

    // ------------------------------------------------------------------ Nachfuellen

    /**
     * Ein Klick pro Durchgang, wie beim Cart-Refill: Sprint aus, SWAP aus dem Inventar in die
     * Hotbar, sofort "Inventar zu" - so nimmt der Anti-Cheat Inventarklicks auch im Laufen an.
     */
    private void refillTick() {
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getItem(i);
            if (stack.is(ItemTags.BEDS)) bedSlots[i] = true;
            else if (!stack.isEmpty()) bedSlots[i] = false;
        }

        if (!refill.get()) return;
        if (refillWait > 0) {
            refillWait--;
            return;
        }
        if (mc.screen != null || mc.player.isUsingItem() || !mc.player.containerMenu.getCarried().isEmpty()) return;

        if (bedSlot.get() > 0 || bedSlot2.get() > 0) {
            for (int slot : new int[] {bedSlot.get(), bedSlot2.get()}) {
                if (slot > 0 && !mc.player.getInventory().getItem(slot - 1).is(ItemTags.BEDS) && swapInto(slot - 1)) return;
            }
            return;
        }

        int count = 0;
        for (int i = 0; i < 9; i++) if (mc.player.getInventory().getItem(i).is(ItemTags.BEDS)) count++;
        if (count >= bedsInHotbar.get()) return;

        int target = -1;
        for (int i = 0; i < 9; i++) {
            if (!mc.player.getInventory().getItem(i).isEmpty()) continue;
            if (bedSlots[i]) {
                target = i;
                break;
            }
            if (target == -1) target = i;
        }
        if (target != -1) swapInto(target);
    }

    private boolean swapInto(int target) {
        FindItemResult source = InvUtils.find(stack -> stack.is(ItemTags.BEDS), 9, 35);
        if (!source.found()) return false;

        if (mc.player.isSprinting()) {
            mc.player.setSprinting(false);
            ((ClientPlayerEntityAccessor) mc.player).coconut$sendSprintingPacket();
        }
        int syncId = mc.player.inventoryMenu.containerId;
        mc.gameMode.handleContainerInput(syncId, SlotUtils.indexToId(source.slot()), target, ContainerInput.SWAP, mc.player);
        mc.getConnection().send(new ServerboundContainerClosePacket(syncId));
        refillWait = refillDelay.get();
        return true;
    }

    @Override
    public String getInfoString() {
        return bedsLeft > 0 ? "noch " + bedsLeft : null;
    }
}
