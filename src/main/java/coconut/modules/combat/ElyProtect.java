package coconut.modules.combat;

import coconut.event.EventHandler;
import coconut.event.events.entity.InteractEntityEvent;
import coconut.event.events.packet.PacketEvent;
import coconut.mixin.PlayerInteractEntityC2SPacketAccessor;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.Entity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;

/**
 * Haelt die eigene Ruestung von Armor Stands fern.
 *
 * <p>Ein Rechtsklick auf einen Armor Stand mit Elytra oder Ruestung in der Hand zieht sie
 * dem Stand an - einmal falsch geklickt und die Elytra haengt im Ding. Das Modul bricht
 * genau diesen Klick ab, sobald ein anziehbares Teil in der Hand liegt. Mit leerer Hand
 * bleibt alles wie gewohnt, man kann also weiter alles abnehmen.
 */
public class ElyProtect extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> onlyElytra = sgGeneral.add(new BoolSetting.Builder()
        .name("only-elytra")
        .description("Nur die Elytra schuetzen, andere Ruestung darf weiter drauf.")
        .defaultValue(false)
        .build());

    public ElyProtect() {
        super(Categories.Combat, "ely-protect", "Verhindert, dass Ruestung auf Armor Stands landet.");
    }

    @EventHandler
    private void onInteractEntity(InteractEntityEvent event) {
        if (!(event.entity instanceof ArmorStandEntity)) return;

        ItemStack stack = mc.player.getStackInHand(event.hand);
        if (!isArmor(stack)) return;

        event.cancel();
        info("Klick auf Armor Stand abgefangen - %s bleibt bei dir.", stack.getName().getString());
    }

    /**
     * Zweite Sperre, direkt vor dem Absenden: falls ein anderer Weg den Klick doch bis zum
     * Paket bringt, endet er hier. Das Paket nennt nur die Entity-ID - die Entity holt der
     * Client aus der Welt.
     */
    @EventHandler
    private void onPacketSend(PacketEvent.Send event) {
        if (!(event.packet instanceof PlayerInteractEntityC2SPacket packet)) return;
        if (mc.world == null || mc.player == null) return;

        PlayerInteractEntityC2SPacketAccessor accessor = (PlayerInteractEntityC2SPacketAccessor) packet;

        // Zuschlagen bleibt erlaubt - nur das Benutzen legt Ruestung an
        if (accessor.coconut$getType().getType() == PlayerInteractEntityC2SPacket.InteractType.ATTACK) return;

        Entity entity = mc.world.getEntityById(accessor.coconut$getEntityId());
        if (!(entity instanceof ArmorStandEntity)) return;

        if (isArmor(mc.player.getMainHandStack()) || isArmor(mc.player.getOffHandStack())) event.cancel();
    }

    /** Anziehbar heisst: das Spiel wuerde es dem Stand in einen Ruestungsslot stecken. */
    private boolean isArmor(ItemStack stack) {
        if (stack.isEmpty()) return false;
        if (onlyElytra.get()) return stack.isOf(net.minecraft.item.Items.ELYTRA);

        return stack.get(DataComponentTypes.EQUIPPABLE) != null;
    }
}
