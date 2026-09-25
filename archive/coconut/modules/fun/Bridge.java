package coconut.modules.fun;

import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.EnumSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.player.FindItemResult;
import coconut.util.player.InvUtils;
import coconut.util.world.BlockUtils;
import net.minecraft.block.Block;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Baut den Boden unter den eigenen Fuessen mit.
 *
 * <p>Das Muehsame am Brueckenbauen von Hand ist die Haltung: man muss schleichen, damit man
 * nicht ueber die Kante laeuft, nach unten zielen und im Takt klicken. Das Modul nimmt
 * beides ab - es setzt den Block, bevor der Fuss ins Leere tritt.
 *
 * <p>Der God-Modus setzt zusaetzlich ein Stueck in Laufrichtung voraus: so hat der naechste
 * Schritt schon Boden, und man kann durchlaufen, statt an jeder Kante zu warten.

 */
public class Bridge extends Module {
    private enum Mode {
        /** Nur den Block direkt unter den Fuessen. */
        Normal,
        /** Flache Haltung nach hinten-unten, setzt ein Stueck voraus. */
        God
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgAdvanced = settings.createGroup("Erweitert", false);

    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("Normal setzt unter die Fuesse, God baut rueckwaerts durch.")
        .defaultValue(Mode.God)
        .build());

    private final Setting<Integer> lookahead = sgGeneral.add(new IntSetting.Builder()
        .name("lookahead")
        .description("Wie viele Bloecke in Laufrichtung vorgesetzt werden.")
        .defaultValue(1)
        .min(0)
        .max(4)
        .sliderRange(0, 3)
        .build());

    private final Setting<Boolean> rotate = sgGeneral.add(new BoolSetting.Builder()
        .name("rotate")
        .description("Zum Block drehen. Ohne das lehnen viele Server den Klick ab.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> keepY = sgGeneral.add(new BoolSetting.Builder()
        .name("keep-y")
        .description("Nur auf der Hoehe bauen, auf der das Modul angeschaltet wurde.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> tower = sgGeneral.add(new BoolSetting.Builder()
        .name("tower")
        .description("Beim Springen auch nach oben bauen.")
        .defaultValue(false)
        .build());

    private final Setting<Integer> delay = sgAdvanced.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks zwischen zwei Bloecken.")
        .defaultValue(0)
        .min(0)
        .max(10)
        .sliderRange(0, 5)
        .build());

    private final Setting<Integer> perTick = sgAdvanced.add(new IntSetting.Builder()
        .name("blocks-per-tick")
        .description("Wie viele Bloecke ein Tick hoechstens setzen darf.")
        .defaultValue(2)
        .min(1)
        .max(8)
        .sliderRange(1, 4)
        .build());

    private final Setting<Boolean> onlyWhenMoving = sgAdvanced.add(new BoolSetting.Builder()
        .name("only-when-moving")
        .description("Nur bauen, solange man sich bewegt.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> chatInfo = sgAdvanced.add(new BoolSetting.Builder()
        .name("chat-info")
        .description("Melden, wenn die Bloecke ausgehen.")
        .defaultValue(true)
        .build());

    private int floorY;
    private int ticks;
    private boolean warned;

    public Bridge() {
        super(Categories.Fun, "bridge", "Setzt den Boden unter den Fuessen selbst.");
    }

    @Override
    public void onActivate() {
        floorY = mc.player == null ? 0 : mc.player.getBlockPos().getY() - 1;
        ticks = 0;
        warned = false;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;

        if (ticks > 0) {
            ticks--;
            return;
        }

        FindItemResult blocks = InvUtils.findInHotbar(this::usable);
        if (!blocks.found()) {
            if (chatInfo.get() && !warned) {
                warned = true;
                warning("Keine Bloecke in der Hotbar.");
            }
            return;
        }

        warned = false;

        if (tower.get() && mc.options.jumpKey.isPressed() && !mc.player.isOnGround()) {
            place(mc.player.getBlockPos().down(), blocks);
            return;
        }

        Vec3d movement = motion();
        if (onlyWhenMoving.get() && movement.lengthSquared() < 1.0E-4) return;

        int placed = 0;

        for (BlockPos pos : targets(movement)) {
            if (!mc.world.getBlockState(pos).isReplaceable()) continue;
            if (!place(pos, blocks)) continue;

            if (++placed >= perTick.get()) break;
        }

        if (placed > 0) ticks = delay.get();
    }

    /** Der Boden unter den Fuessen und, je nach Einstellung, ein Stueck in Laufrichtung. */
    private Iterable<BlockPos> targets(Vec3d movement) {
        BlockPos feet = mc.player.getBlockPos();
        int y = keepY.get() ? floorY : feet.getY() - 1;

        java.util.List<BlockPos> list = new java.util.ArrayList<>();
        list.add(new BlockPos(feet.getX(), y, feet.getZ()));

        if (mode.get() == Mode.Normal || lookahead.get() == 0) return list;

        // In Laufrichtung vorbauen, damit der naechste Schritt schon Boden hat
        double length = movement.horizontalLength();
        if (length < 1.0E-4) return list;

        double stepX = movement.x / length;
        double stepZ = movement.z / length;

        for (int i = 1; i <= lookahead.get(); i++) {
            BlockPos ahead = new BlockPos(
                MathHelper.floor(mc.player.getX() + stepX * i),
                y,
                MathHelper.floor(mc.player.getZ() + stepZ * i));

            if (!list.contains(ahead)) list.add(ahead);
        }

        return list;
    }

    /**
     * Setzt den Block.
     *
     * <p>Gedreht wird dabei genau einmal - naemlich von {@link BlockUtils}, das den Blick
     * auf den Klickpunkt legt. Eine eigene Drehung davorzusetzen klingt nach der richtigen
     * Haltung, hebt sich aber mit der zweiten auf: der Klick kam dann nie an.
     */
    private boolean place(BlockPos pos, FindItemResult blocks) {
        return BlockUtils.place(pos, blocks, rotate.get(), 50);
    }

    /** Wohin der Spieler gerade laeuft - die eigene Geschwindigkeit reicht als Richtung. */
    private Vec3d motion() {
        Vec3d velocity = mc.player.getVelocity();

        return new Vec3d(velocity.x, 0.0, velocity.z);
    }

    /** Taugt als Boden: ein voller Block, keine Fackel und keine Treppe. */
    private boolean usable(ItemStack stack) {
        if (!(stack.getItem() instanceof BlockItem item)) return false;

        Block block = item.getBlock();
        return block.getDefaultState().isFullCube(mc.world, BlockPos.ORIGIN);
    }

    @Override
    public String getInfoString() {
        return mode.get().name();
    }
}
