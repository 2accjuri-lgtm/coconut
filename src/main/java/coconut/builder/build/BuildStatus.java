package coconut.builder.build;

/** Ist-Zustand einer Zielposition relativ zum Soll. */
public enum BuildStatus {
    /** Ist == Soll. */
    CORRECT,
    /** Position ist leer/ersetzbar - kann gebaut werden. */
    MISSING,
    /** Anderer Block steht dort - muss erst weg. */
    WRONG_BLOCK,
    /** Richtiger Block, aber eine Einstellung fehlt noch (Verzoegerung, Modus, Ton, Hebel, Tuer ...). */
    ADJUST
}
