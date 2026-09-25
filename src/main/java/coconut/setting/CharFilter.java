package coconut.setting;

/** Filtert, welche Zeichen ein Textfeld annimmt. */
public interface CharFilter {
    boolean filter(String text, char c);

    default boolean filter(String text, int codepoint) {
        return filter(text, (char) codepoint);
    }
}
