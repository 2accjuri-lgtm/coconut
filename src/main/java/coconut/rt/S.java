package coconut.rt;

/**
 * Laufzeit-Entschluesselung fuer die vom Build-Schritt "stringEncrypt" verschluesselten
 * String-Konstanten. Symmetrisches XOR mit positionsabhaengigem Schluessel; muss exakt zum
 * Encoder in build.gradle passen. Enthaelt selbst keine String-Konstanten und wird von yGuard
 * mitobfuskiert (Klassen-/Methodenname werden umbenannt).
 *
 * <p>Im unobfuskierten Dev-Build wird diese Klasse nicht aufgerufen - dort bleiben alle
 * Strings Klartext. Sie stoert aber auch nicht und kann immer mitkompiliert werden.
 */
public final class S {
    private S() {}

    public static String d(String s, int k) {
        char[] c = s.toCharArray();
        for (int i = 0; i < c.length; i++) {
            c[i] = (char) (c[i] ^ ((k * 31 + i * 7) & 0xFFFF));
        }
        return new String(c);
    }
}
