package coconut.modules.render.blockesp;

import coconut.render.ShapeMode;
import coconut.setting.IBlockData;
import coconut.setting.IGeneric;
import coconut.util.misc.IChangeable;
import coconut.util.render.color.SettingColor;
import net.minecraft.nbt.NbtCompound;

public class ESPBlockData implements IGeneric<ESPBlockData>, IChangeable, IBlockData<ESPBlockData> {
    public ShapeMode shapeMode;
    public SettingColor lineColor;
    public SettingColor sideColor;
    public boolean tracer;
    public SettingColor tracerColor;
    private boolean changed;

    public ESPBlockData(ShapeMode shapeMode, SettingColor lineColor, SettingColor sideColor, boolean tracer, SettingColor tracerColor) {
        this.shapeMode = shapeMode;
        this.lineColor = lineColor;
        this.sideColor = sideColor;
        this.tracer = tracer;
        this.tracerColor = tracerColor;
    }



    @Override
    public boolean isChanged() {
        return this.changed;
    }

    public void changed() {
        this.changed = true;
    }

    public void tickRainbow() {
        this.lineColor.update();
        this.sideColor.update();
        this.tracerColor.update();
    }

    public ESPBlockData set(ESPBlockData value) {
        this.shapeMode = value.shapeMode;
        this.lineColor.set(value.lineColor);
        this.sideColor.set(value.sideColor);
        this.tracer = value.tracer;
        this.tracerColor.set(value.tracerColor);
        this.changed = value.changed;
        return this;
    }

    public ESPBlockData copy() {
        return new ESPBlockData(
            this.shapeMode, new SettingColor(this.lineColor), new SettingColor(this.sideColor), this.tracer, new SettingColor(this.tracerColor)
        );
    }

    @Override
    public NbtCompound toTag() {
        NbtCompound tag = new NbtCompound();
        tag.putString("shapeMode", this.shapeMode.name());
        tag.put("lineColor", this.lineColor.toTag());
        tag.put("sideColor", this.sideColor.toTag());
        tag.putBoolean("tracer", this.tracer);
        tag.put("tracerColor", this.tracerColor.toTag());
        tag.putBoolean("changed", this.changed);
        return tag;
    }

    public ESPBlockData fromTag(NbtCompound tag) {
        this.shapeMode = ShapeMode.valueOf(tag.getString("shapeMode", ""));
        this.lineColor.fromTag(tag.getCompoundOrEmpty("lineColor"));
        this.sideColor.fromTag(tag.getCompoundOrEmpty("sideColor"));
        this.tracer = tag.getBoolean("tracer", false);
        this.tracerColor.fromTag(tag.getCompoundOrEmpty("tracerColor"));
        this.changed = tag.getBoolean("changed", false);
        return this;
    }
}
