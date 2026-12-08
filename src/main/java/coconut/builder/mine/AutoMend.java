package coconut.builder.mine;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import coconut.builder.build.Aim;
import coconut.builder.build.PlacementEngine;

/**
 * Auto-Mend: ein Werkzeug mit Mending, das fast verbraucht ist, mit XP-Flaschen reparieren, bevor
 * es kaputtgeht. Wie ein Spieler: Werkzeug in die zweite Hand (Taste F im Inventar), XP-Flaschen in
 * die Hand, nach unten schauen und werfen, bis es heil ist - dann zurueck an seinen Platz.
 *
 * <p>Ohne XP-Flaschen passiert hier nichts; das Werkzeug bleibt dann unter 3 % Rest liegen
 * ({@link MineTools#usable}) und geht nie kaputt.
 */
public final class AutoMend {
    private enum Phase { IDLE, TO_OFFHAND, THROW, BACK }

    /** Ab diesem Rest (Anteil der Haltbarkeit) wird repariert. */
    private static final double MEND_BELOW = 0.10;
    /** Werfen hoechstens so lange, dann zurueck (z.B. wenn die Kugeln nicht ankommen). */
    private static final int MAX_TICKS = 600;
    /** Abstand zwischen zwei Wuerfen (wie bei gehaltener rechter Maustaste). */
    private static final int THROW_INTERVAL = 4;
    /** Offslot-Knopf beim Tauschen im Inventar (wie Taste F ueber dem Slot). */
    private static final int OFFHAND_BUTTON = 40;

    private Phase phase = Phase.IDLE;
    private int toolSlot = -1;
    private int ticks;
    private int lastThrow = -100;
    private String info = "";
    /** Schaden des Werkzeugs beim Start - brachte das Werfen nichts, eine Weile nicht wieder versuchen. */
    private int startDamage;
    private long failedAt = -FAIL_PAUSE_MS;
    /** Pause nach einer Reparatur ohne Wirkung (Kugeln kommen nicht an, Server-Plugin) - sonst wirft er endlos. */
    private static final long FAIL_PAUSE_MS = 60_000;

    public boolean isActive() { return phase != Phase.IDLE; }
    public String info() { return info; }

    public static boolean hasMending(ItemStack s) {
        for (RegistryEntry<Enchantment> e : s.getEnchantments().getEnchantments()) {
            if (e.matchesKey(Enchantments.MENDING)) return true;
        }
        return false;
    }

    /** Ab diesem Rest (absolut) wird ebenfalls repariert - deutlich vor dem Haltbarkeits-Schutz ({@link MineTools#DURABILITY_GUARD}). */
    private static final int MEND_BELOW_REST = MineTools.DURABILITY_GUARD + 60;

    /** Muss dieses Werkzeug repariert werden (unter 10 % oder knapp ueber dem Haltbarkeits-Schutz)? */
    private static boolean needsMend(ItemStack s) {
        int rest = s.getMaxDamage() - s.getDamage();
        return rest < MEND_BELOW_REST || rest < s.getMaxDamage() * MEND_BELOW;
    }

    /** Inventarslot des am staerksten abgenutzten Werkzeugs mit Mending, das repariert werden muss, -1 = keins. */
    public static int damagedMendingTool(ClientPlayerEntity p) {
        PlayerInventory inv = p.getInventory();
        int worst = -1;
        int worstRest = Integer.MAX_VALUE;
        for (int i = 0; i < inv.getMainStacks().size(); i++) {
            ItemStack s = inv.getStack(i);
            if (!s.isDamageable() || !(s.isIn(ItemTags.PICKAXES) || s.isIn(ItemTags.SHOVELS) || s.isIn(ItemTags.AXES))) continue;
            int rest = s.getMaxDamage() - s.getDamage();
            if (needsMend(s) && hasMending(s) && rest < worstRest) { worst = i; worstRest = rest; }
        }
        return worst;
    }

    public static int bottles(ClientPlayerEntity p) {
        int n = 0;
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < inv.getMainStacks().size(); i++) {
            ItemStack s = inv.getStack(i);
            if (s.isOf(Items.EXPERIENCE_BOTTLE)) n += s.getCount();
        }
        return n;
    }

    /** Reparatur beginnen, falls ein Werkzeug sie braucht und XP-Flaschen da sind. */
    public boolean start(ClientPlayerEntity p) {
        int slot = damagedMendingTool(p);
        if (slot < 0 || bottles(p) == 0) return false;
        if (System.currentTimeMillis() - failedAt < FAIL_PAUSE_MS) return false;
        toolSlot = slot;
        startDamage = p.getInventory().getStack(slot).getDamage();
        phase = Phase.TO_OFFHAND;
        ticks = 0;
        lastThrow = -100;
        info = "Repariert " + p.getInventory().getStack(slot).getName().getString() + " mit XP-Flaschen";
        coconut.builder.BuilderCore.LOG.info("[Builder] Auto-Mend: {} bei {} von {} - wirft XP-Flaschen",
            p.getInventory().getStack(slot).getName().getString(),
            p.getInventory().getStack(slot).getMaxDamage() - p.getInventory().getStack(slot).getDamage(),
            p.getInventory().getStack(slot).getMaxDamage());
        return true;
    }

    public void tick(ClientPlayerEntity p) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.interactionManager == null) return;
        ticks++;
        switch (phase) {
            case IDLE -> {}
            case TO_OFFHAND -> {
                PlayerInventory inv = p.getInventory();
                // Die Hand, mit der geworfen wird, darf nicht der Platz des Werkzeugs sein.
                if (inv.getSelectedSlot() == toolSlot) inv.setSelectedSlot((toolSlot + 1) % 9);
                swapOffhand(mc, p);
                phase = Phase.THROW;
            }
            case THROW -> {
                ItemStack off = p.getOffHandStack();
                boolean healed = !off.isDamageable() || off.getDamage() == 0;
                if (healed || bottles(p) == 0 || ticks > MAX_TICKS) { phase = Phase.BACK; return; }
                if (p.getInventory().getSelectedSlot() == toolSlot) p.getInventory().setSelectedSlot((toolSlot + 1) % 9);
                if (!PlacementEngine.prepareHeld(Items.EXPERIENCE_BOTTLE)) { info = "Nimmt XP-Flaschen in die Hand"; return; }
                Aim.set(p.getYaw(), 90f); // nach unten: die Kugeln landen an den Fuessen
                if (!Aim.settled() || ticks - lastThrow < THROW_INTERVAL) return;
                var r = mc.interactionManager.interactItem(p, Hand.MAIN_HAND);
                if (r.isAccepted()) p.swingHand(Hand.MAIN_HAND);
                lastThrow = ticks;
                int pct = (int) Math.round(100.0 * (off.getMaxDamage() - off.getDamage()) / off.getMaxDamage());
                info = "Repariert " + off.getName().getString() + " mit XP-Flaschen (" + pct + " %)";
            }
            case BACK -> {
                // Kurz warten, bis die letzten Kugeln eingesammelt sind
                if (ticks - lastThrow < 20 && bottles(p) > 0) return;
                ItemStack mended = p.getOffHandStack();
                if (mended.isDamageable() && mended.getDamage() >= startDamage) {
                    failedAt = System.currentTimeMillis();
                    coconut.builder.BuilderCore.LOG.info("[Builder] Auto-Mend: {} wurde nicht repariert - 60 s Pause",
                        mended.getName().getString());
                }
                swapOffhand(mc, p);
                phase = Phase.IDLE;
                info = "Werkzeug repariert";
            }
        }
    }

    /** Abbrechen - das Werkzeug kommt sofort zurueck an seinen Platz. */
    public void stop(ClientPlayerEntity p) {
        if (phase == Phase.THROW || phase == Phase.BACK) {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (p != null && mc.interactionManager != null) swapOffhand(mc, p);
        }
        phase = Phase.IDLE;
    }

    /** Werkzeugplatz und zweite Hand tauschen (wie Taste F ueber dem Slot im Inventar). */
    private void swapOffhand(MinecraftClient mc, ClientPlayerEntity p) {
        mc.interactionManager.clickSlot(p.playerScreenHandler.syncId, MineTools.screenSlot(toolSlot), OFFHAND_BUTTON,
            SlotActionType.SWAP, p);
        p.networkHandler.sendPacket(new CloseHandledScreenC2SPacket(p.playerScreenHandler.syncId));
    }
}
