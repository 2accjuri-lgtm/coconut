package coconut.modules.player;

import coconut.event.EventHandler;
import coconut.event.events.entity.StartBreakingBlockEvent;
import coconut.event.events.world.TickEvent;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.setting.BoolSetting;
import coconut.setting.EnumSetting;
import coconut.setting.IntSetting;
import coconut.setting.ItemListSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.util.Utils;
import coconut.util.player.InvUtils;
import coconut.util.world.BlockUtils;
import java.util.List;
import net.minecraft.block.BambooBlock;
import net.minecraft.block.BambooShootBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.CropBlock;
import net.minecraft.block.LeavesBlock;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ShearsItem;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.ItemTags;

/**
 * Nimmt beim Abbauen das beste Werkzeug aus der Hotbar (aus Coconut Full uebernommen).
 *
 * <p>"Bestes" heisst: am schnellsten fuer diesen Block, bei Gleichstand das mit mehr
 * Haltbarkeit, Effizienz und Reparatur - und je nach Wunsch Glueck oder Behutsamkeit.
 * Schwerter zaehlen nur bei Bambus, Scheren bei Laub und Wolle.
 */
public class AutoTool extends Module {
    public enum Enchant { Keine, Glueck, Behutsamkeit }

    public enum ListMode { Whitelist, Blacklist }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgAdvanced = settings.createGroup("Erweitert", false);

    private final Setting<Enchant> prefer = sgGeneral.add(new EnumSetting.Builder<Enchant>()
        .name("prefer")
        .description("Bei gleich schnellen Werkzeugen das mit dieser Verzauberung nehmen.")
        .defaultValue(Enchant.Glueck)
        .build());

    private final Setting<Boolean> antiBreak = sgGeneral.add(new BoolSetting.Builder()
        .name("anti-break")
        .description("Fast kaputte Werkzeuge nicht mehr nehmen - und nicht mit ihnen weiterbauen.")
        .defaultValue(false)
        .build());

    private final Setting<Integer> breakDurability = sgGeneral.add(new IntSetting.Builder()
        .name("anti-break-percentage")
        .description("Unter so viel Prozent Haltbarkeit gilt ein Werkzeug als fast kaputt.")
        .defaultValue(10)
        .range(1, 100)
        .sliderRange(1, 100)
        .visible(antiBreak::get)
        .build());

    private final Setting<Boolean> switchBack = sgGeneral.add(new BoolSetting.Builder()
        .name("switch-back")
        .description("Nach dem Abbauen wieder auf das vorherige Item wechseln.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> silkTouchForEnderChest = sgAdvanced.add(new BoolSetting.Builder()
        .name("silk-touch-for-ender-chest")
        .description("Endertruhen nur mit Behutsamkeit abbauen - sonst bleibt nur Obsidian.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> fortuneForOres = sgAdvanced.add(new BoolSetting.Builder()
        .name("fortune-for-ores-and-crops")
        .description("Erze und Feldfruechte nur mit Glueck abbauen.")
        .defaultValue(false)
        .build());

    private final Setting<Integer> switchDelay = sgAdvanced.add(new IntSetting.Builder()
        .name("switch-delay")
        .description("Ticks bis zum Wechsel.")
        .defaultValue(0)
        .range(0, 20)
        .sliderRange(0, 10)
        .build());

    private final Setting<ListMode> listMode = sgAdvanced.add(new EnumSetting.Builder<ListMode>()
        .name("list-mode")
        .description("Whitelist: nur diese Werkzeuge. Blacklist: alle ausser diesen.")
        .defaultValue(ListMode.Blacklist)
        .build());

    private final Setting<List<Item>> whitelist = sgAdvanced.add(new ItemListSetting.Builder()
        .name("whitelist")
        .description("Nur diese Werkzeuge nehmen.")
        .visible(() -> listMode.get() == ListMode.Whitelist)
        .filter(AutoTool::isTool)
        .build());

    private final Setting<List<Item>> blacklist = sgAdvanced.add(new ItemListSetting.Builder()
        .name("blacklist")
        .description("Diese Werkzeuge nie nehmen.")
        .visible(() -> listMode.get() == ListMode.Blacklist)
        .filter(AutoTool::isTool)
        .build());

    private boolean wasPressed;
    private boolean shouldSwitch;
    private int ticks;
    private int bestSlot = -1;

    public AutoTool() {
        super(Categories.Player, "auto-tool", "Nimmt beim Abbauen automatisch das beste Werkzeug.", "tool", "werkzeug");
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null) return;

        if (switchBack.get() && !mc.options.attackKey.isPressed() && wasPressed && InvUtils.previousSlot != -1) {
            InvUtils.swapBack();
            wasPressed = false;
            return;
        }

        if (ticks <= 0 && shouldSwitch && bestSlot != -1) {
            InvUtils.swap(bestSlot, switchBack.get());
            shouldSwitch = false;
        } else {
            ticks--;
        }

        wasPressed = mc.options.attackKey.isPressed();
    }

    @EventHandler(priority = 100)
    private void onStartBreakingBlock(StartBreakingBlockEvent event) {
        var ancientFarmer = coconut.module.Modules.get(coconut.modules.macros.AncientFarmer.class);
        if (ancientFarmer != null && ancientFarmer.mining()) return;
        if (mc.player == null || mc.world == null || mc.player.isCreative()) return;

        BlockState state = mc.world.getBlockState(event.blockPos);
        if (!BlockUtils.canBreak(event.blockPos, state)) return;

        ItemStack current = mc.player.getMainHandStack();
        double bestScore = -1.0;
        bestSlot = -1;

        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (listMode.get() == ListMode.Whitelist && !whitelist.get().contains(stack.getItem())) continue;
            if (listMode.get() == ListMode.Blacklist && blacklist.get().contains(stack.getItem())) continue;

            double score = score(stack, state);
            if (score >= 0.0 && score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }

        boolean better = bestSlot != -1 && bestScore > score(current, state);
        if (better || shouldStopUsing(current) || DurabilityGuard.blocks(current) || !isTool(current)) {
            ticks = switchDelay.get();
            if (ticks == 0) InvUtils.swap(bestSlot, true);
            else shouldSwitch = true;
        }

        // Mit einem fast kaputten Werkzeug gar nicht erst anfangen
        current = mc.player.getMainHandStack();
        if (shouldStopUsing(current) && isTool(current)) {
            mc.options.attackKey.setPressed(false);
            event.cancel();
        }
    }

    private boolean shouldStopUsing(ItemStack stack) {
        return antiBreak.get() && stack.getMaxDamage() - stack.getDamage() < stack.getMaxDamage() * breakDurability.get() / 100;
    }

    /** Wie gut passt das Werkzeug zu diesem Block? Negativ heisst: gar nicht. */
    private double score(ItemStack stack, BlockState state) {
        if (!isTool(stack) || shouldStopUsing(stack) || DurabilityGuard.blocks(stack)) return -1.0;

        Block block = state.getBlock();
        boolean bamboo = block instanceof BambooBlock || block instanceof BambooShootBlock;
        boolean suitable = stack.isSuitableFor(state)
            || stack.isIn(ItemTags.SWORDS) && bamboo
            || stack.getItem() instanceof ShearsItem && (block instanceof LeavesBlock || state.isIn(BlockTags.WOOL));
        if (!suitable) return -1.0;

        if (silkTouchForEnderChest.get() && block == Blocks.ENDER_CHEST && !Utils.hasEnchantment(stack, Enchantments.SILK_TOUCH)) return -1.0;
        if (fortuneForOres.get() && isFortunable(block) && !Utils.hasEnchantment(stack, Enchantments.FORTUNE)) return -1.0;

        double score = stack.getMiningSpeedMultiplier(state) * 1000.0;
        score += Utils.getEnchantmentLevel(stack, Enchantments.UNBREAKING);
        score += Utils.getEnchantmentLevel(stack, Enchantments.EFFICIENCY);
        score += Utils.getEnchantmentLevel(stack, Enchantments.MENDING);
        if (prefer.get() == Enchant.Glueck) score += Utils.getEnchantmentLevel(stack, Enchantments.FORTUNE);
        if (prefer.get() == Enchant.Behutsamkeit) score += Utils.getEnchantmentLevel(stack, Enchantments.SILK_TOUCH);
        if (stack.isIn(ItemTags.SWORDS) && bamboo) score += 9000.0;

        return score;
    }

    public static boolean isTool(Item item) {
        return isTool(item.getDefaultStack());
    }

    public static boolean isTool(ItemStack stack) {
        return stack.isIn(ItemTags.AXES)
            || stack.isIn(ItemTags.HOES)
            || stack.isIn(ItemTags.PICKAXES)
            || stack.isIn(ItemTags.SHOVELS)
            || stack.getItem() instanceof ShearsItem;
    }

    private static boolean isFortunable(Block block) {
        return block instanceof CropBlock
            || block == Blocks.DIAMOND_ORE || block == Blocks.DEEPSLATE_DIAMOND_ORE
            || block == Blocks.EMERALD_ORE || block == Blocks.DEEPSLATE_EMERALD_ORE
            || block == Blocks.COAL_ORE || block == Blocks.DEEPSLATE_COAL_ORE
            || block == Blocks.NETHER_QUARTZ_ORE
            || block == Blocks.LAPIS_ORE || block == Blocks.DEEPSLATE_LAPIS_ORE
            || block == Blocks.COPPER_ORE || block == Blocks.DEEPSLATE_COPPER_ORE
            || block == Blocks.IRON_ORE || block == Blocks.DEEPSLATE_IRON_ORE
            || block == Blocks.GOLD_ORE || block == Blocks.DEEPSLATE_GOLD_ORE
            || block == Blocks.NETHER_GOLD_ORE;
    }
}
