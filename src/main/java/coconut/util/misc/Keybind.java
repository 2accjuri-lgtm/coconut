package coconut.util.misc;

import coconut.util.Utils;
import coconut.util.misc.input.Input;
import java.util.Objects;
import net.minecraft.client.input.KeyInput;
import net.minecraft.client.input.MouseInput;
import net.minecraft.nbt.NbtCompound;

public class Keybind implements ISerializable<Keybind>, ICopyable<Keybind> {
    private boolean isKey;
    private int value;
    private int modifiers;

    private Keybind(boolean isKey, int value, int modifiers) {
        this.set(isKey, value, modifiers);
    }

    public static Keybind none() {
        return new Keybind(true, -1, 0);
    }

    public static Keybind fromKey(int key) {
        return new Keybind(true, key, 0);
    }

    public static Keybind fromKeys(int key, int modifiers) {
        return new Keybind(true, key, modifiers);
    }

    public static Keybind fromButton(int button) {
        return new Keybind(false, button, 0);
    }

    public int getValue() {
        return this.value;
    }

    public boolean isSet() {
        return this.value != -1;
    }

    public boolean isKey() {
        return this.isKey;
    }

    public boolean hasMods() {
        return this.isKey && this.modifiers != 0;
    }

    public void set(boolean isKey, int value, int modifiers) {
        this.isKey = isKey;
        this.value = value;
        this.modifiers = modifiers;
    }

    public Keybind set(Keybind value) {
        this.isKey = value.isKey;
        this.value = value.value;
        this.modifiers = value.modifiers;
        return this;
    }

    public void reset() {
        this.set(true, -1, 0);
    }

    public boolean canBindTo(boolean isKey, int value, int modifiers) {
        if (isKey) {
            return modifiers != 0 && this.isKeyMod(value) ? false : value != -1 && value != 256;
        } else {
            return value != 0 && value != 1;
        }
    }

    public boolean matches(boolean isKey, int value, int modifiers) {
        if (!this.isSet() || this.isKey != isKey) {
            return false;
        } else {
            return !this.hasMods() ? this.value == value : this.value == value && this.modifiers == modifiers;
        }
    }

    public boolean matches(KeyInput input) {
        return this.matches(true, input.key(), input.modifiers());
    }

    public boolean matches(MouseInput input) {
        return this.matches(false, input.button(), 0);
    }

    public boolean isPressed() {
        return this.isKey ? this.modifiersPressed() && Input.isKeyPressed(this.value) : Input.isButtonPressed(this.value);
    }

    private boolean modifiersPressed() {
        if (!this.hasMods()) {
            return true;
        } else if (!this.isModPressed(2, 341, 345)) {
            return false;
        } else if (!this.isModPressed(8, 343, 347)) {
            return false;
        } else {
            return !this.isModPressed(4, 342, 346) ? false : this.isModPressed(1, 340, 344);
        }
    }

    private boolean isModPressed(int value, int... keys) {
        if ((this.modifiers & value) == 0) {
            return true;
        }

        for (int key : keys) {
            if (Input.isKeyPressed(key)) {
                return true;
            }
        }

        return false;
    }

    private boolean isKeyMod(int key) {
        return key >= 340 && key <= 347;
    }

    public Keybind copy() {
        return new Keybind(this.isKey, this.value, this.modifiers);
    }

    @Override
    public String toString() {
        if (!this.isSet()) {
            return "None";
        }

        if (!this.isKey) {
            return Utils.getButtonName(this.value);
        }

        if (this.modifiers == 0) {
            return Utils.getKeyName(this.value);
        }

        StringBuilder label = new StringBuilder();
        if ((this.modifiers & 2) != 0) {
            label.append("Ctrl + ");
        }

        if ((this.modifiers & 8) != 0) {
            label.append("Cmd + ");
        }

        if ((this.modifiers & 4) != 0) {
            label.append("Alt + ");
        }

        if ((this.modifiers & 1) != 0) {
            label.append("Shift + ");
        }

        if ((this.modifiers & 16) != 0) {
            label.append("Caps Lock + ");
        }

        if ((this.modifiers & 32) != 0) {
            label.append("Num Lock + ");
        }

        label.append(Utils.getKeyName(this.value));
        return label.toString();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        } else if (o != null && this.getClass() == o.getClass()) {
            Keybind keybind = (Keybind)o;
            return this.isKey == keybind.isKey && this.value == keybind.value && this.modifiers == keybind.modifiers;
        } else {
            return false;
        }
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.isKey, this.value, this.modifiers);
    }

    @Override
    public NbtCompound toTag() {
        NbtCompound tag = new NbtCompound();
        tag.putBoolean("isKey", this.isKey);
        tag.putInt("value", this.value);
        tag.putInt("modifiers", this.modifiers);
        return tag;
    }

    public Keybind fromTag(NbtCompound tag) {
        this.isKey = tag.getBoolean("isKey", false);
        this.value = tag.getInt("value", 0);
        this.modifiers = tag.getInt("modifiers", 0);
        return this;
    }
}
