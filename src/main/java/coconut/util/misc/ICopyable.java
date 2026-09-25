package coconut.util.misc;

public interface ICopyable<T extends ICopyable<T>> {
    T set(T iCopyable);

    T copy();
}
