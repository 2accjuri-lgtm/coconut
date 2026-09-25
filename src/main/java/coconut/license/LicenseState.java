package coconut.license;

/**
 * Wo die Lizenzpruefung gerade steht.
 *
 * <p>Nur {@link #VALID} und {@link #OFFLINE_VALID} schalten den Client frei - alles andere
 * laesst ihn geschlossen. Das prueft {@link #unlocked()} an einer einzigen Stelle, damit
 * nicht an mehreren Orten eine Liste von Zustaenden gepflegt werden muss.
 */
public enum LicenseState {
    /** Noch nichts geprueft. */
    UNINITIALIZED,

    /** Keine gespeicherte Lizenz - der Nutzer muss einen Schluessel eingeben. */
    NEEDS_ACTIVATION,

    /** Anfrage laeuft. */
    ACTIVATING,

    /** Frisch beim Server geprueft. */
    VALID,

    /** Aus der gespeicherten, signierten Antwort geprueft - ohne Netz. */
    OFFLINE_VALID,

    /** Laufzeit abgelaufen. */
    EXPIRED,

    /** Schluessel gibt es nicht, ist gesperrt, gehoert zu einem anderen Produkt oder zu einem anderen Rechner. */
    INVALID,

    /** Server nicht erreichbar oder unerwartete Antwort. */
    ERROR;

    public boolean unlocked() {
        return this == VALID || this == OFFLINE_VALID;
    }
}
