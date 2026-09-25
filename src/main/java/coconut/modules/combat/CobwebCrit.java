package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

/**
 * Haelt den Sprung so flach, dass der Kopf unter dem Block oder Netz bleibt.
 *
 * <p>Schleichen allein reicht dafuer nicht: es senkt die Hitbox nur von 1,8 auf 1,5, der
 * Sprung geht aber 1,25 Bloecke hoch. Unter einer Decke mit zwei Bloecken Luft stoesst man
 * damit trotzdem an - und im Spinnennetz bleibt man haengen, statt zu fallen.
 *
 * <p>Darum greift das Modul direkt am Absprung an: es rechnet aus, wie viel Luft bis zur
 * Unterkante des Hindernisses bleibt, und deckelt die Sprunggeschwindigkeit auf genau diese
 * Hoehe. Das Schleichen kommt dazu, weil die kleinere Hitbox nochmal Luft schafft.
 *
 * <p>Gefallen wird dadurch frueher und oefter - und Fallen heisst kritischer Treffer.
 */
public class CobwebCrit extends Module {
    /** Aus v = wurzel(h * 0,1416) folgt die Sprunghoehe zur Startgeschwindigkeit. */
    private static final double JUMP_FACTOR = 0.1416;
    private static final double VANILLA_JUMP = 0.42;

    /** Notbremse: laenger als eine Sekunde wird nie geschlichen. */
    private static final int MAX_TICKS = 20;

    /** Ticks nach dem Absprung, bis geschlichen wird. */
    private static final int SNEAK_DELAY = 0;

    /** Sicherheitsabstand zur Unterkante in Bloecken. */
    private static final double MARGIN = 0.05;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> requireWeb = sgGeneral.add(new BoolSetting.Builder()
        .name("require-web")
        .description("Nur, wenn ueber dem Kopf ein Spinnennetz haengt.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> requireHole = sgGeneral.add(new BoolSetting.Builder()
        .name("require-hole")
        .description("Nur im 1x1 - rundherum muessen feste Bloecke stehen.")
        .defaultValue(true)
        .build());

    private boolean jumping;
    private boolean sneaking;
    private int sinceJump;

    public CobwebCrit() {
        super(Categories.Combat, "cobweb-crit", "Deckelt den Sprung, damit der Kopf unter Block oder Netz bleibt.");
    }

    @Override
    public void onActivate() {
        reset();
    }

    @Override
    public void onDeactivate() {
        reset();
    }

    private void reset() {
        if (sneaking) mc.options.sneakKey.setPressed(false);

        jumping = false;
        sneaking = false;
        sinceJump = 0;
    }

    /**
     * Kommt aus dem {@code LivingEntityMixin}, direkt nachdem Vanilla die
     * Sprunggeschwindigkeit gesetzt hat - hier ist der einzige Moment, in dem sich die
     * Hoehe noch sauber begrenzen laesst.
     */
    public void onJump() {
        if (mc.player == null || mc.world == null || !conditionsMet()) return;

        jumping = true;
        sinceJump = 0;


        double headroom = headroom();
        if (headroom < 0) return;   // nichts ueber uns, normaler Sprung

        double capped = Math.min(VANILLA_JUMP, Math.sqrt(Math.max(0.0, headroom) * JUMP_FACTOR));
        Vec3d velocity = mc.player.getVelocity();
        if (velocity.y <= capped) return;

        mc.player.setVelocity(velocity.x, capped, velocity.z);
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) {
            reset();
            return;
        }

        if (!jumping) return;

        if (!sneaking && sinceJump >= SNEAK_DELAY) {
            sneaking = true;
            mc.options.sneakKey.setPressed(true);
        }

        sinceJump++;

        if (mc.player.isOnGround() && sinceJump > SNEAK_DELAY || sinceJump > MAX_TICKS) reset();
    }

    private boolean conditionsMet() {
        return (!requireHole.get() || inHole()) && (!requireWeb.get() || webAbove());
    }

    /**
     * Luft zwischen dem Kopf und der Unterkante des naechsten Hindernisses.
     * Negativ heisst: da ist nichts, was stoeren koennte.
     *
     * <p>Gerechnet wird mit der Hitbox, die der Spieler <em>jetzt</em> hat. Auf die kleinere
     * Schleich-Hitbox zu setzen waere zu optimistisch: das Schleichen greift fruehestens im
     * naechsten Tick, gestiegen wird aber schon in diesem.
     */
    private double headroom() {
        BlockPos feet = mc.player.getBlockPos();
        double head = mc.player.getY() + mc.player.getHeight();

        for (int dy = 1; dy <= 5; dy++) {
            BlockPos check = feet.up(dy);
            BlockState state = mc.world.getBlockState(check);

            // Netze haben keine Kollision, bremsen aber - beide sind Hindernisse
            if (state.isOf(Blocks.COBWEB) || !state.isReplaceable()) return check.getY() - head - MARGIN;
        }

        return -1.0;
    }

    /** Ringsum feste Bloecke, auf Fuss- und Kopfhoehe. */
    private boolean inHole() {
        BlockPos feet = mc.player.getBlockPos();

        for (Direction side : Direction.Type.HORIZONTAL) {
            if (mc.world.getBlockState(feet.offset(side)).isReplaceable()) return false;
            if (mc.world.getBlockState(feet.up().offset(side)).isReplaceable()) return false;
        }

        return true;
    }

    /** Netz direkt ueber dem Kopf - oder schon auf Kopfhoehe. */
    private boolean webAbove() {
        BlockPos head = mc.player.getBlockPos().up();

        return mc.world.getBlockState(head).isOf(Blocks.COBWEB) || mc.world.getBlockState(head.up()).isOf(Blocks.COBWEB);
    }

    @Override
    public String getInfoString() {
        return sneaking ? "schleicht" : null;
    }
}
