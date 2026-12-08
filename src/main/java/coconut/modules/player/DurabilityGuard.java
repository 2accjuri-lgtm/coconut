package coconut.modules.player;

import coconut.event.EventHandler;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.module.Modules;
import coconut.setting.IntSetting;
import coconut.setting.ItemListSetting;
import coconut.setting.Setting;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;

import java.util.List;

public class DurabilityGuard extends Module {
    private final Setting<List<Item>> tools = settings.getDefaultGroup().add(new ItemListSetting.Builder()
        .name("tools")
        .description("Werkzeuge, die vor zu geringer Haltbarkeit geschuetzt werden.")
        .defaultValue(Items.DIAMOND_PICKAXE, Items.NETHERITE_PICKAXE)
        .filter(item -> item.getDefaultStack().isDamageable())
        .build());

    private final Setting<Integer> remainingDurability = settings.getDefaultGroup().add(new IntSetting.Builder()
        .name("remaining-durability")
        .description("Bei so vielen verbleibenden Haltbarkeitspunkten oder weniger wird die Benutzung blockiert.")
        .defaultValue(10)
        .min(1)
        .sliderMax(100)
        .build());

    public DurabilityGuard() {
        super(Categories.Player, "durability-guard",
            "Blockiert die Benutzung ausgewaehlter Werkzeuge bei zu geringer Haltbarkeit.", "anti-break");
    }

    public static boolean blocks(ItemStack stack) {
        DurabilityGuard guard = Modules.get(DurabilityGuard.class);
        return guard != null && guard.isActive()
            && guard.shouldBlockStack(stack);
    }

    private boolean shouldBlockStack(ItemStack stack) {
        int maxDamage = stack.isDamageable() ? stack.getMaxDamage() : 0;
        return shouldBlock(tools.get().contains(stack.getItem()), maxDamage, stack.getDamage(),
            remainingDurability.get());
    }

    static boolean shouldBlock(boolean selected, int maxDamage, int damage, int threshold) {
        return selected && maxDamage > 0 && maxDamage - damage <= threshold;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.interactionManager == null || !mc.player.isUsingItem()) return;

        ItemStack stack = mc.player.getActiveItem();
        // Releasing a charged item such as a bow would use it.
        if (shouldBlockStack(stack) && !stack.isUsedOnRelease()) {
            mc.interactionManager.stopUsingItem(mc.player);
        }
    }
}
