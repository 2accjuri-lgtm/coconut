package coconut.util.player;

import coconut.Coconut;
import coconut.iface.IClientPlayerInteractionManager;
import java.util.function.Predicate;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.SlotActionType;
import org.jetbrains.annotations.Range;

public class InvUtils {
    private static final InvUtils.Action ACTION = new InvUtils.Action();
    public static int previousSlot = -1;

    private InvUtils() {
    }

    public static boolean testInMainHand(Predicate<ItemStack> predicate) {
        return predicate.test(Coconut.mc.player.getMainHandStack());
    }

    public static boolean testInMainHand(Item... items) {
        return testInMainHand(itemStack -> {
            for (Item item : items) {
                if (itemStack.isOf(item)) {
                    return true;
                }
            }

            return false;
        });
    }

    public static boolean testInOffHand(Predicate<ItemStack> predicate) {
        return predicate.test(Coconut.mc.player.getOffHandStack());
    }

    public static boolean testInOffHand(Item... items) {
        return testInOffHand(itemStack -> {
            for (Item item : items) {
                if (itemStack.isOf(item)) {
                    return true;
                }
            }

            return false;
        });
    }

    public static boolean testInHands(Predicate<ItemStack> predicate) {
        return testInMainHand(predicate) || testInOffHand(predicate);
    }

    public static boolean testInHands(Item... items) {
        return testInMainHand(items) || testInOffHand(items);
    }

    public static boolean testInHotbar(Predicate<ItemStack> predicate) {
        if (testInHands(predicate)) {
            return true;
        }

        for (int i = 0; i <= 8; i++) {
            ItemStack stack = Coconut.mc.player.getInventory().getStack(i);
            if (predicate.test(stack)) {
                return true;
            }
        }

        return false;
    }

    public static boolean testInHotbar(Item... items) {
        return testInHotbar(itemStack -> {
            for (Item item : items) {
                if (itemStack.isOf(item)) {
                    return true;
                }
            }

            return false;
        });
    }

    public static FindItemResult findInHotbar(Item... items) {
        return findInHotbar(itemStack -> {
            for (Item item : items) {
                if (itemStack.getItem() == item) {
                    return true;
                }
            }

            return false;
        });
    }

    public static FindItemResult findInHotbar(Predicate<ItemStack> isGood) {
        if (testInOffHand(isGood)) {
            return new FindItemResult(40, Coconut.mc.player.getOffHandStack().getCount());
        } else {
            return testInMainHand(isGood)
                ? new FindItemResult(Coconut.mc.player.getInventory().getSelectedSlot(), Coconut.mc.player.getMainHandStack().getCount())
                : find(isGood, 0, 8);
        }
    }

    public static FindItemResult find(Item... items) {
        return find(itemStack -> {
            for (Item item : items) {
                if (itemStack.getItem() == item) {
                    return true;
                }
            }

            return false;
        });
    }

    public static FindItemResult find(Predicate<ItemStack> isGood) {
        return Coconut.mc.player == null ? new FindItemResult(0, 0) : find(isGood, 0, Coconut.mc.player.getInventory().size());
    }

    public static FindItemResult find(Predicate<ItemStack> isGood, int start, int end) {
        if (Coconut.mc.player == null) {
            return new FindItemResult(0, 0);
        }

        int slot = -1;
        int count = 0;

        for (int i = start; i <= end; i++) {
            ItemStack stack = Coconut.mc.player.getInventory().getStack(i);
            if (isGood.test(stack)) {
                if (slot == -1) {
                    slot = i;
                }

                count += stack.getCount();
            }
        }

        return new FindItemResult(slot, count);
    }

    public static boolean swap(int slot, boolean swapBack) {
        if (slot == 40) {
            return true;
        }

        if (slot >= 0 && slot <= 8) {
            if (swapBack && previousSlot == -1) {
                previousSlot = Coconut.mc.player.getInventory().getSelectedSlot();
            } else if (!swapBack) {
                previousSlot = -1;
            }

            Coconut.mc.player.getInventory().setSelectedSlot(slot);
            ((IClientPlayerInteractionManager)Coconut.mc.interactionManager).coconut$syncSelected();
            return true;
        } else {
            return false;
        }
    }

    /**
     * Fuer "switch-to-slot": sichtbar auf den Platz wechseln statt kurz hin und zurueck.
     * Liegt das Item noch nicht in der Hand, wird nur umgegriffen - gesetzt wird erst im
     * naechsten Durchgang, so wie ein Mensch erst wechselt und dann klickt.
     *
     * @return ob das Item schon in der Hand liegt und jetzt benutzt werden darf
     */
    public static boolean holdVisibly(int slot) {
        if (slot == SlotUtils.OFFHAND || Coconut.mc.player.getInventory().getSelectedSlot() == slot) return true;

        swap(slot, false);
        return false;
    }

    public static boolean swapBack() {
        if (previousSlot == -1) {
            return false;
        }

        boolean return_ = swap(previousSlot, false);
        previousSlot = -1;
        return return_;
    }

    public static InvUtils.Action move() {
        ACTION.type = SlotActionType.PICKUP;
        ACTION.two = true;
        return ACTION;
    }

    public static InvUtils.Action click() {
        ACTION.type = SlotActionType.PICKUP;
        return ACTION;
    }

    public static class Action {
        private SlotActionType type = null;
        private boolean two = false;
        private int from = -1;
        private int to = -1;
        private int data = 0;
        private boolean isRecursive = false;

        private Action() {
        }

        public InvUtils.Action fromId(int id) {
            this.from = id;
            return this;
        }

        public InvUtils.Action from(int index) {
            return this.fromId(SlotUtils.indexToId(index));
        }

        public void toId(int id) {
            this.to = id;
            this.run();
        }

        public void to(int index) {
            this.toId(SlotUtils.indexToId(index));
        }

        public void toHotbar(@Range(from = 0L, to = 8L) int i) {
            this.to(0 + i);
        }

        public void slotId(int id) {
            this.from = this.to = id;
            this.run();
        }

        public void slot(int index) {
            this.slotId(SlotUtils.indexToId(index));
        }

        private void run() {
            boolean hadEmptyCursor = Coconut.mc.player.currentScreenHandler.getCursorStack().isEmpty();
            if (this.type == SlotActionType.SWAP) {
                this.data = this.from;
                this.from = this.to;
            }

            if (this.type != null && this.from != -1 && this.to != -1) {
                this.click(this.from);
                if (this.two) {
                    this.click(this.to);
                }
            }

            SlotActionType preType = this.type;
            boolean preTwo = this.two;
            int preFrom = this.from;
            int preTo = this.to;
            this.type = null;
            this.two = false;
            this.from = -1;
            this.to = -1;
            this.data = 0;
            if (!this.isRecursive
                && hadEmptyCursor
                && preType == SlotActionType.PICKUP
                && preTwo
                && preFrom != -1
                && preTo != -1
                && !Coconut.mc.player.currentScreenHandler.getCursorStack().isEmpty()) {
                this.isRecursive = true;
                InvUtils.click().slotId(preFrom);
                this.isRecursive = false;
            }
        }

        private void click(int id) {
            Coconut.mc.interactionManager.clickSlot(Coconut.mc.player.currentScreenHandler.syncId, id, this.data, this.type, Coconut.mc.player);
        }
    }
}
