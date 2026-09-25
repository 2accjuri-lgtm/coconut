package coconut.setting;

import coconut.util.misc.ICopyable;
import coconut.util.misc.ISerializable;

/** Wert eines {@link GenericSetting} - kopierbar und speicherbar, sonst beliebig. */
public interface IGeneric<T extends IGeneric<T>> extends ICopyable<T>, ISerializable<T> {
}
