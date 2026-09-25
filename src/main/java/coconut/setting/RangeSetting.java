package coconut.setting;

import coconut.util.misc.Range;
import net.minecraft.nbt.NbtCompound;

import java.util.function.Consumer;

/**
 * Setting mit zwei Werten - einer unteren und einer oberen Grenze.
 *
 * <p>Fuer alles, was zwischen zwei Werten schwanken soll, typischerweise
 * randomisierte Verzoegerungen: {@code delay.get().randomMillis()} liefert bei
 * jedem Aufruf einen neuen Wert aus dem eingestellten Bereich.
 *
 * <pre>{@code
 * private final Setting<Range> delay = sgGeneral.add(new RangeSetting.Builder()
 *     .name("delay")
 *     .description("Wartezeit in ms.")
 *     .defaultValue(50, 150)
 *     .range(0, 500)
 *     .step(25)
 *     .build());
 * }</pre>
 */
public class RangeSetting extends Setting<Range> {
    public final double min;
    public final double max;
    public final double step;

    private RangeSetting(
        String name,
        String description,
        Range defaultValue,
        Consumer<Range> onChanged,
        Consumer<Setting<Range>> onModuleActivated,
        IVisible visible,
        double min,
        double max,
        double step
    ) {
        super(name, description, defaultValue, onChanged, onModuleActivated, visible);
        this.min = min;
        this.max = max;
        this.step = step;
    }

    /** Rastet einen Wert auf die Schrittweite und die Grenzen ein. */
    public double snap(double value) {
        double v = value;
        if (step > 0) v = min + Math.round((v - min) / step) * step;
        v = Math.max(min, Math.min(max, v));
        return Math.round(v * 1000.0) / 1000.0;
    }

    public boolean setMin(double v) {
        return set(get().withMin(snap(v)));
    }

    public boolean setMax(double v) {
        return set(get().withMax(snap(v)));
    }

    @Override
    protected Range parseImpl(String str) {
        String[] parts = str.split("[-,;]");
        if (parts.length != 2) return null;
        try {
            return new Range(Double.parseDouble(parts[0].trim()), Double.parseDouble(parts[1].trim()));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    @Override
    protected boolean isValueValid(Range value) {
        return value != null && value.min >= min && value.max <= max;
    }

    @Override
    protected NbtCompound save(NbtCompound tag) {
        tag.putDouble("min", get().min);
        tag.putDouble("max", get().max);
        return tag;
    }

    @Override
    protected Range load(NbtCompound tag) {
        set(new Range(tag.getDouble("min", defaultValue.min), tag.getDouble("max", defaultValue.max)));
        return get();
    }

    public static class Builder extends Setting.SettingBuilder<RangeSetting.Builder, Range, RangeSetting> {
        private double min = 0.0;
        private double max = 100.0;
        private double step = 1.0;

        public Builder() {
            super(new Range(0.0, 1.0));
        }

        public RangeSetting.Builder defaultValue(double min, double max) {
            this.defaultValue = new Range(min, max);
            return this;
        }

        /** Die Grenzen, innerhalb derer sich der Bereich bewegen darf. */
        public RangeSetting.Builder range(double min, double max) {
            this.min = Math.min(min, max);
            this.max = Math.max(min, max);
            return this;
        }

        public RangeSetting.Builder step(double step) {
            this.step = step;
            return this;
        }

        @Override
        public RangeSetting build() {
            return new RangeSetting(
                this.name,
                this.description,
                this.defaultValue,
                this.onChanged,
                this.onModuleActivated,
                this.visible,
                this.min,
                this.max,
                this.step
            );
        }
    }
}
