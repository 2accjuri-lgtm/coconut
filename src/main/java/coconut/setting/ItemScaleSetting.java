package coconut.setting;

import net.minecraft.item.Item;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Ordnet einzelnen Items einen eigenen Zahlenwert zu - gedacht fuer eine Groesse
 * pro Item. Items, die nicht in der Liste stehen, haben keinen Wert.
 *
 * <p>Die Reihenfolge bleibt erhalten, damit der Editor die Items so zeigt, wie sie
 * hinzugefuegt wurden. Bearbeitet wird der Wert im {@code ItemScaleScreen}.
 *
 * <p>Textformat fuer {@link #parse}: {@code minecraft:diamond 2.5,minecraft:stone 0.5}
 */
public class ItemScaleSetting extends Setting<Map<Item, Double>> {
    public final double min;
    public final double max;
    public final double step;
    public final double initial;

    private ItemScaleSetting(
        String name,
        String description,
        Map<Item, Double> defaultValue,
        Consumer<Map<Item, Double>> onChanged,
        Consumer<Setting<Map<Item, Double>>> onModuleActivated,
        IVisible visible,
        double min,
        double max,
        double step,
        double initial
    ) {
        super(name, description, defaultValue, onChanged, onModuleActivated, visible);
        this.min = min;
        this.max = max;
        this.step = step;
        this.initial = initial;
    }

    // ------------------------------------------------------------------ Zugriff

    /** Wert fuer ein Item, oder {@code fallback}, wenn es nicht eingetragen ist. */
    public double valueFor(Item item, double fallback) {
        Double value = get().get(item);
        return value != null ? value : fallback;
    }

    public boolean contains(Item item) {
        return get().containsKey(item);
    }

    /** Traegt ein Item mit dem Startwert ein. Schon vorhandene bleiben unveraendert. */
    public void add(Item item) {
        if (item == null || contains(item)) return;
        Map<Item, Double> next = new LinkedHashMap<>(get());
        next.put(item, initial);
        set(next);
    }

    public void remove(Item item) {
        if (!contains(item)) return;
        Map<Item, Double> next = new LinkedHashMap<>(get());
        next.remove(item);
        set(next);
    }

    public void put(Item item, double value) {
        Map<Item, Double> next = new LinkedHashMap<>(get());
        next.put(item, snap(value));
        set(next);
    }

    /** Rastet auf die Schrittweite und die Grenzen ein. */
    public double snap(double value) {
        double v = value;
        if (step > 0) v = min + Math.round((v - min) / step) * step;
        v = Math.max(min, Math.min(max, v));
        return Math.round(v * 1000.0) / 1000.0;
    }

    // ------------------------------------------------------------------ Setting

    @Override
    protected void resetImpl() {
        this.value = new LinkedHashMap<>(this.defaultValue);
    }

    @Override
    protected Map<Item, Double> parseImpl(String str) {
        Map<Item, Double> result = new LinkedHashMap<>();
        if (str == null || str.isBlank()) return result;

        for (String entry : str.split(",")) {
            String[] parts = entry.trim().split("\\s+");
            if (parts.length == 0 || parts[0].isEmpty()) continue;

            Item item = parseId(Registries.ITEM, parts[0]);
            if (item == null) continue;

            double scale = initial;
            if (parts.length > 1) {
                try {
                    scale = Double.parseDouble(parts[1]);
                } catch (NumberFormatException ignored) {
                    // Ohne gueltige Zahl gilt der Startwert
                }
            }
            result.put(item, snap(scale));
        }
        return result;
    }

    @Override
    protected boolean isValueValid(Map<Item, Double> value) {
        if (value == null) return false;
        for (double v : value.values()) {
            if (v < min || v > max) return false;
        }
        return true;
    }

    @Override
    public Iterable<Identifier> getIdentifierSuggestions() {
        return Registries.ITEM.getIds();
    }

    @Override
    protected NbtCompound save(NbtCompound tag) {
        NbtCompound values = new NbtCompound();
        for (Map.Entry<Item, Double> entry : get().entrySet()) {
            values.putDouble(Registries.ITEM.getId(entry.getKey()).toString(), entry.getValue());
        }
        tag.put("value", values);
        return tag;
    }

    @Override
    protected Map<Item, Double> load(NbtCompound tag) {
        Map<Item, Double> result = new LinkedHashMap<>();
        NbtCompound values = tag.getCompoundOrEmpty("value");

        for (String key : values.getKeys()) {
            Identifier id = Identifier.tryParse(key);
            if (id == null || !Registries.ITEM.containsId(id)) continue;
            result.put(Registries.ITEM.get(id), snap(values.getDouble(key, initial)));
        }

        set(result);
        return get();
    }

    @Override
    public String toString() {
        return get().size() + " Items";
    }

    public static class Builder extends Setting.SettingBuilder<ItemScaleSetting.Builder, Map<Item, Double>, ItemScaleSetting> {
        private double min = 0.1;
        private double max = 5.0;
        private double step = 0.05;
        private double initial = 1.0;

        public Builder() {
            super(new LinkedHashMap<>());
        }

        /** Erlaubter Wertebereich pro Item. */
        public ItemScaleSetting.Builder range(double min, double max) {
            this.min = Math.min(min, max);
            this.max = Math.max(min, max);
            return this;
        }

        public ItemScaleSetting.Builder step(double step) {
            this.step = step;
            return this;
        }

        /** Wert, mit dem ein neu hinzugefuegtes Item startet. */
        public ItemScaleSetting.Builder initial(double initial) {
            this.initial = initial;
            return this;
        }

        @Override
        public ItemScaleSetting build() {
            return new ItemScaleSetting(
                this.name,
                this.description,
                this.defaultValue,
                this.onChanged,
                this.onModuleActivated,
                this.visible,
                this.min,
                this.max,
                this.step,
                Math.max(this.min, Math.min(this.max, this.initial))
            );
        }
    }
}
