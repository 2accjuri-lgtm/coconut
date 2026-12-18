package coconut.modules.render;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import coconut.event.events.render.Render2DEvent;
import coconut.event.events.world.TickEvent;
import coconut.render.Renderer2D;
import coconut.render.text.TextRenderer;
import coconut.setting.BoolSetting;
import coconut.setting.ColorSetting;
import coconut.setting.DoubleSetting;
import coconut.setting.EnchantmentListSetting;
import coconut.setting.EntityTypeListSetting;
import coconut.setting.EnumSetting;
import coconut.setting.IntSetting;
import coconut.setting.Setting;
import coconut.setting.SettingGroup;
import coconut.config.Config;
import coconut.module.Categories;
import coconut.module.Module;
import coconut.modules.player.NameProtect;
import coconut.module.Modules;
import coconut.util.Utils;
import coconut.util.entity.EntityUtils;
import coconut.util.misc.Names;
import coconut.util.player.PlayerUtils;
import coconut.util.render.NametagUtils;
import coconut.util.render.RenderUtils;
import coconut.util.render.color.Color;
import coconut.util.render.color.SettingColor;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntMaps;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap.Entry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.minecart.MinecartTNT;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import coconut.event.EventHandler;
import org.joml.Vector3d;

public class Nametags extends Module {
    /** Bots - Spieler ohne Spielmodus in der Tabliste - bekommen kein Schild. */
    private static final boolean IGNORE_BOTS = true;

    private final SettingGroup sgGeneral = this.settings.getDefaultGroup();
    private final SettingGroup sgPlayers = this.settings.createGroup("Spieler");
    private final SettingGroup sgColors = this.settings.createGroup("Farben", false);
    private final SettingGroup sgAdvanced = this.settings.createGroup("Erweitert", false);

    // --- Allgemein

    private final Setting<Set<EntityType<?>>> entities = this.sgGeneral.add(new EntityTypeListSetting.Builder()
        .name("entities")
        .description("Ueber welchen Entities ein Namensschild steht.")
        .defaultValue(EntityTypes.PLAYER, EntityTypes.ITEM)
        .build());

    private final Setting<Double> scale = this.sgGeneral.add(new DoubleSetting.Builder()
        .name("scale")
        .description("Groesse der Schilder.")
        .defaultValue(1.1)
        .min(0.1)
        .build());

    private final Setting<Boolean> ignoreSelf = this.sgGeneral.add(new BoolSetting.Builder()
        .name("ignore-self")
        .description("Das eigene Schild in dritter Person und Freecam weglassen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> itemCount = this.sgGeneral.add(new BoolSetting.Builder()
        .name("show-count")
        .description("Bei Items auf dem Boden die Stueckzahl zeigen.")
        .defaultValue(true)
        .build());

    // --- Spieler

    private final Setting<Boolean> displayHealth = this.sgPlayers.add(new BoolSetting.Builder()
        .name("health")
        .description("Leben zeigen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> displayPing = this.sgPlayers.add(new BoolSetting.Builder()
        .name("ping")
        .description("Ping zeigen.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> displayItems = this.sgPlayers.add(new BoolSetting.Builder()
        .name("items")
        .description("Ruestung und Items in der Hand ueber dem Schild zeigen.")
        .defaultValue(true)
        .build());

    private final Setting<Nametags.Durability> itemDurability = this.sgPlayers.add(new EnumSetting.Builder<Nametags.Durability>()
        .name("durability")
        .description("Haltbarkeit der Items: als Zahl, in Prozent oder gar nicht.")
        .defaultValue(Nametags.Durability.None)
        .visible(this.displayItems::get)
        .build());

    private final Setting<Boolean> displayEnchants = this.sgPlayers.add(new BoolSetting.Builder()
        .name("display-enchants")
        .description("Verzauberungen an den Items zeigen.")
        .defaultValue(false)
        .visible(this.displayItems::get)
        .build());

    private final Setting<Set<ResourceKey<Enchantment>>> shownEnchantments = this.sgPlayers.add(new EnchantmentListSetting.Builder()
        .name("shown-enchantments")
        .description("Welche Verzauberungen gezeigt werden.")
        .visible(() -> this.displayItems.get() && this.displayEnchants.get())
        .defaultValue(Enchantments.PROTECTION, Enchantments.BLAST_PROTECTION, Enchantments.FIRE_PROTECTION, Enchantments.PROJECTILE_PROTECTION)
        .build());

    private final Setting<Boolean> displayDistance = this.sgPlayers.add(new BoolSetting.Builder()
        .name("distance")
        .description("Entfernung zu einem selbst zeigen.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> displayGameMode = this.sgPlayers.add(new BoolSetting.Builder()
        .name("gamemode")
        .description("Spielmodus zeigen.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> displayPrefix = this.sgPlayers.add(new BoolSetting.Builder()
        .name("use-display-name")
        .description("Den Anzeigenamen des Servers statt des Accountnamens nehmen.")
        .defaultValue(false)
        .build());

    // --- Farben

    private final Setting<SettingColor> background = this.sgColors.add(new ColorSetting.Builder()
        .name("background-color")
        .description("Hintergrund des Schilds.")
        .defaultValue(new SettingColor(0, 0, 0, 75))
        .build());

    private final Setting<SettingColor> nameColor = this.sgColors.add(new ColorSetting.Builder()
        .name("name-color")
        .description("Farbe des Namens.")
        .defaultValue(new SettingColor())
        .build());

    private final Setting<SettingColor> pingColor = this.sgColors.add(new ColorSetting.Builder()
        .name("ping-color")
        .description("Farbe des Pings.")
        .defaultValue(new SettingColor(20, 170, 170))
        .visible(this.displayPing::get)
        .build());

    private final Setting<SettingColor> gamemodeColor = this.sgColors.add(new ColorSetting.Builder()
        .name("gamemode-color")
        .description("Farbe des Spielmodus.")
        .defaultValue(new SettingColor(232, 185, 35))
        .visible(this.displayGameMode::get)
        .build());

    private final Setting<Nametags.DistanceColorMode> distanceColorMode = this.sgColors.add(new EnumSetting.Builder<Nametags.DistanceColorMode>()
        .name("distance-color-mode")
        .description("Entfernung als Verlauf nach Naehe oder in einer festen Farbe.")
        .defaultValue(Nametags.DistanceColorMode.Gradient)
        .visible(this.displayDistance::get)
        .build());

    private final Setting<SettingColor> distanceColor = this.sgColors.add(new ColorSetting.Builder()
        .name("distance-color")
        .description("Feste Farbe der Entfernung.")
        .defaultValue(new SettingColor(150, 150, 150))
        .visible(() -> this.displayDistance.get() && this.distanceColorMode.get() == Nametags.DistanceColorMode.Flat)
        .build());

    // --- Erweitert

    private final Setting<Double> itemSpacing = this.sgAdvanced.add(new DoubleSetting.Builder()
        .name("item-spacing")
        .description("Abstand zwischen den Items.")
        .defaultValue(2.0)
        .range(0.0, 10.0)
        .visible(this.displayItems::get)
        .build());

    private final Setting<Boolean> ignoreEmpty = this.sgAdvanced.add(new BoolSetting.Builder()
        .name("ignore-empty-slots")
        .description("Leere Plaetze nicht als Luecke zeigen.")
        .defaultValue(true)
        .visible(this.displayItems::get)
        .build());

    private final Setting<Nametags.Position> enchantPos = this.sgAdvanced.add(new EnumSetting.Builder<Nametags.Position>()
        .name("enchantment-position")
        .description("Wo die Verzauberungen stehen.")
        .defaultValue(Nametags.Position.Above)
        .visible(() -> this.displayItems.get() && this.displayEnchants.get())
        .build());

    private final Setting<Integer> enchantLength = this.sgAdvanced.add(new IntSetting.Builder()
        .name("enchant-name-length")
        .description("Auf wie viele Buchstaben die Namen gekuerzt werden.")
        .defaultValue(3)
        .range(1, 5)
        .sliderRange(1, 5)
        .visible(() -> this.displayItems.get() && this.displayEnchants.get())
        .build());

    private final Setting<Double> enchantTextScale = this.sgAdvanced.add(new DoubleSetting.Builder()
        .name("enchant-text-scale")
        .description("Groesse der Verzauberungs-Schrift.")
        .defaultValue(1.0)
        .range(0.1, 2.0)
        .sliderRange(0.1, 2.0)
        .visible(() -> this.displayItems.get() && this.displayEnchants.get())
        .build());

    private final Setting<Boolean> culling = this.sgAdvanced.add(new BoolSetting.Builder()
        .name("culling")
        .description("Nur eine bestimmte Zahl Schilder in einer bestimmten Entfernung zeigen.")
        .defaultValue(false)
        .build());

    private final Setting<Double> maxCullRange = this.sgAdvanced.add(new DoubleSetting.Builder()
        .name("culling-range")
        .description("Nur Schilder bis zu dieser Entfernung.")
        .defaultValue(20.0)
        .min(0.0)
        .sliderMax(200.0)
        .visible(this.culling::get)
        .build());

    private final Setting<Integer> maxCullCount = this.sgAdvanced.add(new IntSetting.Builder()
        .name("culling-count")
        .description("Hoechstens so viele Schilder.")
        .defaultValue(50)
        .min(1)
        .sliderRange(1, 100)
        .visible(this.culling::get)
        .build());

    private final Color WHITE = new Color(255, 255, 255);
    private final Color RED = new Color(255, 25, 25);
    private final Color AMBER = new Color(255, 105, 25);
    private final Color GREEN = new Color(25, 252, 25);
    private final Color GOLD = new Color(232, 185, 35);
    private final Vector3d pos = new Vector3d();
    private final double[] itemWidths = new double[6];
    private final List<Entity> entityList = new ArrayList<>();

    public Nametags() {
        super(Categories.Render, "nametags", "Namensschilder ueber Spielern, Items und anderen Entities.");
    }

    private static String ticksToTime(int ticks) {
        if (ticks > 72000) {
            int h = ticks / 20 / 3600;
            return h + " h";
        } else if (ticks > 1200) {
            int m = ticks / 20 / 60;
            return m + " m";
        } else {
            int s = ticks / 20;
            int ms = ticks % 20 / 2;
            return s + "." + ms + " s";
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        this.entityList.clear();
        boolean freecamNotActive = !Modules.isActive(Freecam.class);
        boolean notThirdPerson = this.mc.options.getCameraType().isFirstPerson();
        Vec3 cameraPos = this.mc.gameRenderer.mainCamera().position();

        for (Entity entity : this.mc.level.entitiesForRendering()) {
            EntityType<?> type = entity.getType();
            if (this.entities.get().contains(type)
                && (
                    type != EntityTypes.PLAYER
                        || (!this.ignoreSelf.get() && (!freecamNotActive || !notThirdPerson) || entity != this.mc.player)
                            && (EntityUtils.getGameMode((Player)entity) != null || !IGNORE_BOTS)
                )
                && (!this.culling.get() || PlayerUtils.isWithinCamera(entity, this.maxCullRange.get()))) {
                this.entityList.add(entity);
            }
        }

        this.entityList.sort(Comparator.comparing(e -> e.distanceToSqr(cameraPos)));
    }

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        int count = this.getRenderCount();
        boolean shadow = Config.get().customFont.get();

        for (int i = count - 1; i > -1; i--) {
            Entity entity = this.entityList.get(i);
            Utils.set(this.pos, entity, event.tickDelta);
            this.pos.add(0.0, this.getHeight(entity), 0.0);
            EntityType<?> type = entity.getType();
            if (NametagUtils.to2D(this.pos, this.scale.get())) {
                if (type == EntityTypes.PLAYER) {
                    this.renderNametagPlayer(event, (Player)entity, shadow);
                } else if (type == EntityTypes.ITEM) {
                    this.renderNametagItem(event.drawContext, ((ItemEntity)entity).getItem(), shadow);
                } else if (type == EntityTypes.ITEM_FRAME || type == EntityTypes.GLOW_ITEM_FRAME) {
                    this.renderNametagItem(event.drawContext, ((ItemFrame)entity).getItem(), shadow);
                } else if (type == EntityTypes.TNT) {
                    this.renderTntNametag(event.drawContext, ticksToTime(((PrimedTnt)entity).getFuse()), shadow);
                } else if (type == EntityTypes.TNT_MINECART && ((MinecartTNT)entity).isPrimed()) {
                    this.renderTntNametag(event.drawContext, ticksToTime(((MinecartTNT)entity).getFuse()), shadow);
                } else if (entity instanceof LivingEntity) {
                    this.renderGenericLivingNametag(event.drawContext, (LivingEntity)entity, shadow);
                } else {
                    this.renderGenericNametag(event.drawContext, entity, shadow);
                }
            }
        }
    }

    private int getRenderCount() {
        int count = this.culling.get() ? this.maxCullCount.get() : this.entityList.size();
        return Mth.clamp(count, 0, this.entityList.size());
    }

    @Override
    public String getInfoString() {
        return Integer.toString(this.getRenderCount());
    }

    private double getHeight(Entity entity) {
        double height = entity.getEyeHeight(entity.getPose());
        if (entity.getType() != EntityTypes.ITEM && entity.getType() != EntityTypes.ITEM_FRAME && entity.getType() != EntityTypes.GLOW_ITEM_FRAME) {
            height += 0.5;
        } else {
            height += 0.2;
        }

        return height;
    }

    private void renderNametagPlayer(Render2DEvent event, Player player, boolean shadow) {
        TextRenderer text = TextRenderer.get();
        NametagUtils.begin(this.pos, event.drawContext);
        GameType gm = EntityUtils.getGameMode(player);
        String gmText = "BOT";
        if (gm != null) {
            gmText = switch (gm) {
                case SPECTATOR -> "Sp";
                case SURVIVAL -> "S";
                case CREATIVE -> "C";
                case ADVENTURE -> "A";
            };
        }

        gmText = "[" + gmText + "] ";
        Color nameColor = PlayerUtils.getPlayerColor(player, this.nameColor.get());
        String name;
        if (this.displayPrefix.get()) {
            name = player.getDisplayName().getString();
        } else {
            name = player.getName().getString();
        }
        name = Modules.get(NameProtect.class).replacePlain(name);

        float absorption = player.getAbsorptionAmount();
        int health = Math.round(player.getHealth() + absorption);
        double healthPercentage = health / (player.getMaxHealth() + absorption);
        String healthText = " " + health;
        Color healthColor;
        if (healthPercentage <= 0.333) {
            healthColor = this.RED;
        } else if (healthPercentage <= 0.666) {
            healthColor = this.AMBER;
        } else {
            healthColor = this.GREEN;
        }

        int ping = EntityUtils.getPing(player);
        String pingText = " [" + ping + "ms]";
        double dist = Math.round(PlayerUtils.distanceToCamera(player) * 10.0) / 10.0;
        String distText = " " + dist + "m";
        double gmWidth = text.getWidth(gmText, shadow);
        double nameWidth = text.getWidth(name, shadow);
        double healthWidth = text.getWidth(healthText, shadow);
        double pingWidth = text.getWidth(pingText, shadow);
        double distWidth = text.getWidth(distText, shadow);
        double width = nameWidth;
        boolean renderPlayerDistance = player != this.mc.getCameraEntity() || Modules.isActive(Freecam.class);
        if (this.displayHealth.get()) {
            width += healthWidth;
        }

        if (this.displayGameMode.get()) {
            width += gmWidth;
        }

        if (this.displayPing.get()) {
            width += pingWidth;
        }

        if (this.displayDistance.get() && renderPlayerDistance) {
            width += distWidth;
        }

        double widthHalf = width / 2.0;
        double heightDown = text.getHeight(shadow);
        this.drawBg(-widthHalf, -heightDown, width, heightDown);
        text.beginBig(event.drawContext);
        double hX = -widthHalf;
        double hY = -heightDown;
        if (this.displayGameMode.get()) {
            hX = text.render(gmText, hX, hY, this.gamemodeColor.get(), shadow);
        }

        hX = text.render(name, hX, hY, nameColor, shadow);
        if (this.displayHealth.get()) {
            hX = text.render(healthText, hX, hY, healthColor, shadow);
        }

        if (this.displayPing.get()) {
            hX = text.render(pingText, hX, hY, this.pingColor.get(), shadow);
        }

        if (this.displayDistance.get() && renderPlayerDistance) {
            switch ((Nametags.DistanceColorMode)this.distanceColorMode.get()) {
                case Gradient:
                    text.render(distText, hX, hY, EntityUtils.getColorFromDistance(player), shadow);
                    break;
                case Flat:
                    text.render(distText, hX, hY, this.distanceColor.get(), shadow);
            }
        }

        text.end();
        if (this.displayItems.get()) {
            Arrays.fill(this.itemWidths, 0.0);
            boolean hasItems = false;
            int maxEnchantCount = 0;

            for (int i = 0; i < 6; i++) {
                ItemStack itemStack = this.getItem(player, i);
                if (this.itemWidths[i] == 0.0 && (!this.ignoreEmpty.get() || !itemStack.isEmpty())) {
                    this.itemWidths[i] = 32.0 + this.itemSpacing.get();
                }

                if (!itemStack.isEmpty()) {
                    hasItems = true;
                }

                if (this.displayEnchants.get()) {
                    ItemEnchantments enchantments = EnchantmentHelper.getEnchantmentsForCrafting(itemStack);
                    int size = 0;

                    for (Holder<Enchantment> enchantment : enchantments.keySet()) {
                        if (!enchantment.unwrapKey().isPresent() || this.shownEnchantments.get().contains(enchantment.unwrapKey().get())) {
                            String enchantName = Utils.getEnchantSimpleName(enchantment, this.enchantLength.get()) + " " + enchantments.getLevel(enchantment);
                            this.itemWidths[i] = Math.max(this.itemWidths[i], text.getWidth(enchantName, shadow) / 2.0);
                            size++;
                        }
                    }

                    maxEnchantCount = Math.max(maxEnchantCount, size);
                }
            }

            double itemsHeight = hasItems ? 32 : 0;
            double itemWidthTotal = 0.0;

            for (double w : this.itemWidths) {
                itemWidthTotal += w;
            }

            double itemWidthHalf = itemWidthTotal / 2.0;
            double y = -heightDown - 7.0 - itemsHeight;
            double x = -itemWidthHalf;

            for (int i = 0; i < 6; i++) {
                ItemStack stack = this.getItem(player, i);
                RenderUtils.drawItem(event.drawContext, stack, (int)x, (int)y, 2.0F, true, null, false);
                if (stack.isDamageableItem() && this.itemDurability.get() != Nametags.Durability.None) {
                    text.begin(event.drawContext, 0.75, false, true);

                    String damageText = switch ((Nametags.Durability)this.itemDurability.get()) {
                        case Total -> Integer.toString(stack.getMaxDamage() - stack.getDamageValue());
                        case Percentage -> String.format("%.0f%%", (stack.getMaxDamage() - stack.getDamageValue()) * 100.0F / stack.getMaxDamage());
                        default -> "err";
                    };
                    Color damageColor = new Color(stack.getBarColor());
                    text.render(damageText, (int)x, (int)y, damageColor.a(255), true);
                    text.end();
                }

                if (maxEnchantCount > 0 && this.displayEnchants.get()) {
                    text.begin(event.drawContext, 0.5 * this.enchantTextScale.get(), false, true);
                    ItemEnchantments enchantments = EnchantmentHelper.getEnchantmentsForCrafting(stack);
                    Object2IntMap<Holder<Enchantment>> enchantmentsToShow = new Object2IntOpenHashMap<>();

                    for (Holder<Enchantment> enchantment : enchantments.keySet()) {
                        if (enchantment.is(this.shownEnchantments.get()::contains)) {
                            enchantmentsToShow.put(enchantment, enchantments.getLevel(enchantment));
                        }
                    }

                    double aW = this.itemWidths[i];
                    double enchantY = 0.0;

                    double addY = switch ((Nametags.Position)this.enchantPos.get()) {
                        case Above -> -((enchantmentsToShow.size() + 1) * text.getHeight(shadow));
                        case OnTop -> (itemsHeight - enchantmentsToShow.size() * text.getHeight(shadow)) / 2.0;
                    };

                    for (Entry<Holder<Enchantment>> entry : Object2IntMaps.fastIterable(enchantmentsToShow)) {
                        String enchantName = Utils.getEnchantSimpleName(entry.getKey(), this.enchantLength.get()) + " " + entry.getIntValue();
                        Color enchantColor = this.WHITE;
                        if (entry.getKey().is(EnchantmentTags.CURSE)) {
                            enchantColor = this.RED;
                        }
                        double enchantX = switch ((Nametags.Position)this.enchantPos.get()) {
                            case Above -> x + aW / 2.0 - text.getWidth(enchantName, shadow) / 2.0;
                            case OnTop -> x + (aW - text.getWidth(enchantName, shadow)) / 2.0;
                        };
                        text.render(enchantName, enchantX, y + addY + enchantY, enchantColor, shadow);
                        enchantY += text.getHeight(shadow);
                    }

                    text.end();
                }

                x += this.itemWidths[i];
            }
        } else if (this.displayEnchants.get()) {
            this.displayEnchants.set(false);
        }

        NametagUtils.end(event.drawContext);
    }

    private void renderNametagItem(GuiGraphicsExtractor graphics, ItemStack stack, boolean shadow) {
        if (!stack.isEmpty()) {
            TextRenderer text = TextRenderer.get();
            NametagUtils.begin(this.pos, graphics);
            String name = Names.get(stack);
            String count = " x" + stack.getCount();
            double nameWidth = text.getWidth(name, shadow);
            double countWidth = text.getWidth(count, shadow);
            double heightDown = text.getHeight(shadow);
            double width = nameWidth;
            if (this.itemCount.get()) {
                width += countWidth;
            }

            double widthHalf = width / 2.0;
            this.drawBg(-widthHalf, -heightDown, width, heightDown);
            text.beginBig(graphics);
            double hX = -widthHalf;
            double hY = -heightDown;
            hX = text.render(name, hX, hY, this.nameColor.get(), shadow);
            if (this.itemCount.get()) {
                text.render(count, hX, hY, this.GOLD, shadow);
            }

            text.end();
            NametagUtils.end(graphics);
        }
    }

    private void renderGenericLivingNametag(GuiGraphicsExtractor graphics, LivingEntity entity, boolean shadow) {
        TextRenderer text = TextRenderer.get();
        NametagUtils.begin(this.pos, graphics);
        String nameText = entity.getType().getDescription().getString();
        nameText = nameText + " ";
        float absorption = entity.getAbsorptionAmount();
        int health = Math.round(entity.getHealth() + absorption);
        double healthPercentage = health / (entity.getMaxHealth() + absorption);
        String healthText = String.valueOf(health);
        Color healthColor;
        if (healthPercentage <= 0.333) {
            healthColor = this.RED;
        } else if (healthPercentage <= 0.666) {
            healthColor = this.AMBER;
        } else {
            healthColor = this.GREEN;
        }

        double nameWidth = text.getWidth(nameText, shadow);
        double healthWidth = text.getWidth(healthText, shadow);
        double heightDown = text.getHeight(shadow);
        double width = nameWidth + healthWidth;
        double widthHalf = width / 2.0;
        this.drawBg(-widthHalf, -heightDown, width, heightDown);
        text.beginBig(graphics);
        double hX = -widthHalf;
        double hY = -heightDown;
        hX = text.render(nameText, hX, hY, this.nameColor.get(), shadow);
        text.render(healthText, hX, hY, healthColor, shadow);
        text.end();
        NametagUtils.end(graphics);
    }

    private void renderGenericNametag(GuiGraphicsExtractor graphics, Entity entity, boolean shadow) {
        TextRenderer text = TextRenderer.get();
        NametagUtils.begin(this.pos, graphics);
        String nameText = entity.getType().getDescription().getString();
        double nameWidth = text.getWidth(nameText, shadow);
        double heightDown = text.getHeight(shadow);
        double widthHalf = nameWidth / 2.0;
        this.drawBg(-widthHalf, -heightDown, nameWidth, heightDown);
        text.beginBig(graphics);
        double hX = -widthHalf;
        double hY = -heightDown;
        text.render(nameText, hX, hY, this.nameColor.get(), shadow);
        text.end();
        NametagUtils.end(graphics);
    }

    private void renderTntNametag(GuiGraphicsExtractor graphics, String fuseText, boolean shadow) {
        TextRenderer text = TextRenderer.get();
        NametagUtils.begin(this.pos, graphics);
        double width = text.getWidth(fuseText, shadow);
        double heightDown = text.getHeight(shadow);
        double widthHalf = width / 2.0;
        this.drawBg(-widthHalf, -heightDown, width, heightDown);
        text.beginBig(graphics);
        double hX = -widthHalf;
        double hY = -heightDown;
        text.render(fuseText, hX, hY, this.nameColor.get(), shadow);
        text.end();
        NametagUtils.end(graphics);
    }

    private ItemStack getItem(Player entity, int index) {
        return switch (index) {
            case 0 -> entity.getMainHandItem();
            case 1 -> entity.getItemBySlot(EquipmentSlot.HEAD);
            case 2 -> entity.getItemBySlot(EquipmentSlot.CHEST);
            case 3 -> entity.getItemBySlot(EquipmentSlot.LEGS);
            case 4 -> entity.getItemBySlot(EquipmentSlot.FEET);
            case 5 -> entity.getOffhandItem();
            default -> ItemStack.EMPTY;
        };
    }

    private void drawBg(double x, double y, double width, double height) {
        Renderer2D.COLOR.begin();
        Renderer2D.COLOR.quad(x - 1.0, y - 1.0, width + 2.0, height + 2.0, this.background.get());
        Renderer2D.COLOR.render();
    }

    public boolean excludeBots() {
        return IGNORE_BOTS;
    }

    public boolean playerNametags() {
        return this.isActive() && this.entities.get().contains(EntityTypes.PLAYER);
    }

    public enum DistanceColorMode {
        Gradient,
        Flat;
    }

    public enum Durability {
        None,
        Total,
        Percentage;
    }

    public enum Position {
        Above,
        OnTop;
    }
}
