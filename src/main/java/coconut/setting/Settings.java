package coconut.setting;

import coconut.module.Module;
import coconut.util.misc.ISerializable;
import coconut.util.render.color.RainbowColors;
import coconut.util.render.color.SettingColor;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import org.jetbrains.annotations.NotNull;

public class Settings implements ISerializable<Settings>, Iterable<SettingGroup> {
    private SettingGroup defaultGroup;
    private boolean invalidate;
    public final List<SettingGroup> groups = new ArrayList<>(1);

    public void onActivated() {
        for (SettingGroup group : this.groups) {
            for (Setting<?> setting : group) {
                setting.onActivated();
            }
        }
    }

    public Setting<?> get(String name) {
        for (SettingGroup sg : this) {
            for (Setting<?> setting : sg) {
                if (name.equalsIgnoreCase(setting.name)) {
                    return setting;
                }
            }
        }

        return null;
    }

    public <T> Setting<T> get(String name, Class<T> tClass) {
        for (SettingGroup sg : this) {
            for (Setting<?> setting : sg) {
                Class<?> sClass = setting.getDefaultValue().getClass();
                if (name.equalsIgnoreCase(setting.name) && tClass.equals(sClass)) {
                    return (Setting<T>)setting;
                }
            }
        }

        return null;
    }

    public void reset() {
        for (SettingGroup group : this.groups) {
            for (Setting<?> setting : group) {
                setting.reset();
            }
        }

        this.invalidate();
    }

    public void invalidate() {
        this.invalidate = true;
    }

    public SettingGroup getGroup(String name) {
        for (SettingGroup sg : this) {
            if (sg.name.equals(name)) {
                return sg;
            }
        }

        return null;
    }

    public int sizeGroups() {
        return this.groups.size();
    }

    public SettingGroup getDefaultGroup() {
        if (this.defaultGroup == null) {
            this.defaultGroup = this.createGroup("General");
        }

        return this.defaultGroup;
    }

    public SettingGroup createGroup(String name, boolean expanded) {
        SettingGroup group = new SettingGroup(name, expanded);
        this.groups.add(group);
        return group;
    }

    public SettingGroup createGroup(String name) {
        return this.createGroup(name, true);
    }

    public void registerColorSettings(Module module) {
        for (SettingGroup group : this) {
            for (Setting<?> setting : group) {
                setting.module = module;
                if (setting instanceof ColorSetting) {
                    RainbowColors.addSetting((Setting<SettingColor>)setting);
                } else if (setting instanceof ColorListSetting) {
                    RainbowColors.addSettingList((Setting<List<SettingColor>>)setting);
                }
            }
        }
    }

    public void unregisterColorSettings() {
        for (SettingGroup group : this) {
            for (Setting<?> setting : group) {
                if (setting instanceof ColorSetting) {
                    RainbowColors.removeSetting((Setting<SettingColor>)setting);
                } else if (setting instanceof ColorListSetting) {
                    RainbowColors.removeSettingList((Setting<List<SettingColor>>)setting);
                }
            }
        }
    }


    @NotNull
    @Override
    public Iterator<SettingGroup> iterator() {
        return this.groups.iterator();
    }

    @Override
    public NbtCompound toTag() {
        NbtCompound tag = new NbtCompound();
        NbtList groupsTag = new NbtList();

        for (SettingGroup group : this.groups) {
            if (group.wasChanged()) {
                groupsTag.add(group.toTag());
            }
        }

        if (!groupsTag.isEmpty()) {
            tag.put("groups", groupsTag);
        }

        return tag;
    }

    public Settings fromTag(NbtCompound tag) {
        this.reset();

        for (NbtElement t : tag.getListOrEmpty("groups")) {
            NbtCompound groupTag = (NbtCompound)t;
            SettingGroup sg = this.getGroup(groupTag.getString("name", ""));
            if (sg != null) {
                sg.fromTag(groupTag);
            }

            // Ist eine Einstellung in eine andere Gruppe umgezogen - etwa nach "Erweitert" -,
            // steht sie in der alten Config noch unter der alten. Ihr Wert soll trotzdem
            // ankommen, darum wird sie dann ueberall gesucht.
            for (NbtElement s : groupTag.getListOrEmpty("settings")) {
                NbtCompound settingTag = (NbtCompound)s;
                String name = settingTag.getString("name", "");
                if (sg != null && sg.get(name) != null) continue;

                Setting<?> moved = this.get(name);
                if (moved != null) moved.fromTag(settingTag);
            }
        }

        return this;
    }
}
