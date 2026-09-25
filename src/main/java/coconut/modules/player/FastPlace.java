package coconut.modules.player;

import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.mixin.MinecraftClientAccessor;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.RangedWeaponItem;

/**
 * Setzt die Benutzen-Abklingzeit herunter: Vanilla wartet zwischen zwei Rechtsklicks bei
 * gehaltener Taste vier Ticks, mit Fast Place so viele, wie eingestellt.
 *
 * <p>Ausgenommen bleibt, was davon nur Schaden nimmt: Essen, Boegen und Armbrueste, Respawn-
 * Anker und Glowstone (sonst laedt man den Anker ueber und sprengt sich selbst).
 */
public class FastPlace extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks zwischen zwei Rechtsklicks bei gehaltener Taste. Vanilla sind 4.")
        .defaultValue(0)
        .range(0, 4)
        .sliderRange(0, 4)
        .build());

    private final Setting<Boolean> blocks = sgGeneral.add(new BoolSetting.Builder()
        .name("blocks")
        .description("Bei Bloecken wirken.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> items = sgGeneral.add(new BoolSetting.Builder()
        .name("items")
        .description("Bei allem anderen wirken, zum Beispiel Erfahrungsflaschen oder Kristallen.")
        .defaultValue(true)
        .build());

    public FastPlace() {
        super(Categories.Player, "fast-place", "Rechtsklick ohne Wartezeit - schneller setzen und benutzen.", "place", "setzen");
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;

        ItemStack main = mc.player.getMainHandStack();
        ItemStack off = mc.player.getOffHandStack();
        if (excluded(main) || excluded(off)) return;

        boolean block = main.getItem() instanceof BlockItem || off.getItem() instanceof BlockItem;
        if (block ? !blocks.get() : !items.get()) return;

        ((MinecraftClientAccessor) mc).coconut$setItemUseCooldown(delay.get());
    }

    private boolean excluded(ItemStack stack) {
        return stack.contains(DataComponentTypes.FOOD)
            || stack.getItem() instanceof RangedWeaponItem
            || stack.isOf(Items.RESPAWN_ANCHOR)
            || stack.isOf(Items.GLOWSTONE);
    }
}
