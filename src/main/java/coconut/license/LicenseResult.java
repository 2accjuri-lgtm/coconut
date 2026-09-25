package coconut.license;

/**
 * Ergebnis einer Pruefung: ein Zustand und ein Satz, den man dem Nutzer zeigen kann.
 *
 * <p>Die Nachricht ist bewusst schon fertig formuliert und enthaelt nie technische Reste -
 * keine Antwortdaten, keine Schluessel, keine Stapelspuren. Was zur Fehlersuche taugt,
 * steht im Log, nicht hier.
 */
public record LicenseResult(LicenseState state, String message) {
    public static LicenseResult of(LicenseState state, String message) {
        return new LicenseResult(state, message);
    }

    public static LicenseResult needsActivation() {
        return of(LicenseState.NEEDS_ACTIVATION, "Bitte Lizenzschluessel eingeben.");
    }

    public static LicenseResult valid() {
        return of(LicenseState.VALID, "Lizenz aktiviert.");
    }

    public static LicenseResult offlineValid() {
        return of(LicenseState.OFFLINE_VALID, "Lizenz gueltig (offline geprueft).");
    }

    public static LicenseResult expired() {
        return of(LicenseState.EXPIRED, "Die Lizenz ist abgelaufen.");
    }

    public static LicenseResult invalid(String message) {
        return of(LicenseState.INVALID, message);
    }

    public static LicenseResult error(String message) {
        return of(LicenseState.ERROR, message);
    }

    public boolean unlocked() {
        return state.unlocked();
    }
}
