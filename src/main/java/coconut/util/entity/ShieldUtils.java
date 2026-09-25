package coconut.util.entity;

import coconut.Coconut;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.BlocksAttacksComponent;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.math.Vec3d;

/**
 * Schild-Fragen, die mehrere Module gleich beantworten muessen.
 *
 * <p>Die Rechnung zum Blockwinkel steht genauso in {@code LivingEntity#getDamageBlockedAmount}:
 * waagrechter Winkel zwischen der Kopfrichtung des Ziels und der Richtung zum Angreifer,
 * verglichen mit dem Winkel aus dem Item selbst (beim Schild 90 Grad).
 */
public class ShieldUtils {
    private ShieldUtils() {}

    /** Haelt das Ziel gerade ein Schild hoch? Beruecksichtigt auch die Aufzieh-Verzoegerung. */
    public static boolean isUsingShield(LivingEntity entity) {
        return entity.isBlocking() && entity.getBlockingItem().getItem() == Items.SHIELD;
    }

    /**
     * Das Item, mit dem er gerade blockt oder zu blocken ansetzt - auch waehrend der
     * Aufzieh-Verzoegerung, in der {@code isBlocking()} noch nein sagt. {@code null}, wenn keins.
     */
    public static ItemStack raisedShield(LivingEntity entity) {
        if (!entity.isUsingItem()) return null;

        ItemStack active = entity.getActiveItem();
        return active.contains(DataComponentTypes.BLOCKS_ATTACKS) ? active : null;
    }

    /** Hebt er ein Schild in unsere Richtung - ob schon blockend oder noch im Aufziehen? */
    public static boolean raisingAtMe(LivingEntity entity) {
        return raisedShield(entity) != null && blocksMe(entity);
    }

    /** Wuerde dieses Schild einen Schlag von uns aus abfangen? */
    public static boolean blocksMe(LivingEntity entity) {
        if (Coconut.mc.player == null) return false;

        ItemStack shield = raisedShield(entity);
        if (shield == null) return false;

        BlocksAttacksComponent blocks = shield.get(DataComponentTypes.BLOCKS_ATTACKS);
        if (blocks == null) return false;

        Vec3d look = entity.getRotationVector(0.0F, entity.getHeadYaw());
        Vec3d toMe = Coconut.mc.player.getEntityPos().subtract(entity.getEntityPos());
        double dot = new Vec3d(toMe.x, 0.0, toMe.z).normalize().dotProduct(look);
        double angle = Math.acos(Math.max(-1.0, Math.min(1.0, dot)));

        for (BlocksAttacksComponent.DamageReduction reduction : blocks.damageReductions()) {
            if (angle <= Math.toRadians(reduction.horizontalBlockingAngle())) return true;
        }

        return false;
    }

    /** Schild oben und in unsere Richtung - der Schlag wuerde also abprallen. */
    public static boolean wouldBlockMe(LivingEntity entity) {
        return isUsingShield(entity) && blocksMe(entity);
    }
}
