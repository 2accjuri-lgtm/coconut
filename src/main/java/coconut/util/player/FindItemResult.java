package coconut.util.player;

import coconut.Coconut;
import net.minecraft.util.Hand;

public record FindItemResult(int slot, int count) {
    public boolean found() {
        return this.slot != -1;
    }

    public Hand getHand() {
        if (this.slot == 40) {
            return Hand.OFF_HAND;
        } else {
            return this.slot == Coconut.mc.player.getInventory().getSelectedSlot() ? Hand.MAIN_HAND : null;
        }
    }

    public boolean isMainHand() {
        return this.getHand() == Hand.MAIN_HAND;
    }

    public boolean isOffhand() {
        return this.getHand() == Hand.OFF_HAND;
    }

    public boolean isHotbar() {
        return this.slot >= 0 && this.slot <= 8;
    }

    public boolean isMain() {
        return this.slot >= 9 && this.slot <= 35;
    }

    public boolean isArmor() {
        return this.slot >= 36 && this.slot <= 39;
    }
}
