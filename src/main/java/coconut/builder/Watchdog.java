package coconut.builder;

import coconut.builder.build.Builder;

/**
 * Haenger-Suche: der Spiel-Thread meldet sich jeden Client-Tick. Bleibt das laenger als
 * {@link #STALL_MS} aus, schreibt ein eigener Thread auf, wo der Spiel-Thread gerade steckt
 * ("[Builder-Watchdog]" in latest.log) - so laesst sich ein Einfrieren ohne Absturzbericht finden.
 */
public final class Watchdog {
    private Watchdog() {}

    private static final long STALL_MS = 3000;
    private static final long REPEAT_MS = 5000;
    private static final int MAX_DUMPS = 4;
    private static final int MAX_FRAMES = 80;

    private static volatile Thread game;
    private static volatile long lastBeat;
    private static volatile boolean builderRunning;
    private static volatile String builderInfo = "";

    /** Vom Spiel-Thread am Ende jedes Client-Ticks. */
    public static void beat() {
        if (game == null) start(Thread.currentThread());
        lastBeat = System.currentTimeMillis();
        Builder b = Builder.INSTANCE;
        builderRunning = b.isRunning();
        builderInfo = (b.isMining() ? "Abbau" : "Bauen") + ": " + b.info();
    }

    private static synchronized void start(Thread t) {
        if (game != null) return;
        game = t;
        lastBeat = System.currentTimeMillis();
        Thread w = new Thread(Watchdog::run, "Coconut Builder Watchdog");
        w.setDaemon(true);
        w.start();
    }

    private static void run() {
        long stallStart = -1;
        long lastDump = 0;
        int dumps = 0;
        while (true) {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                return;
            }
            long now = System.currentTimeMillis();
            long since = now - lastBeat;
            if (since < STALL_MS) {
                if (stallStart >= 0 && dumps > 0) {
                    BuilderCore.LOG.warn("[Builder-Watchdog] Spiel-Thread laeuft wieder (stand {} ms)", now - stallStart);
                }
                stallStart = -1;
                dumps = 0;
                continue;
            }
            // Nur wenn der Builder lief - Ladebildschirme und Weltwechsel stehen auch mal ein paar Sekunden.
            if (!builderRunning) continue;
            if (stallStart < 0) stallStart = lastBeat;
            if (dumps >= MAX_DUMPS || now - lastDump < REPEAT_MS) continue;
            dump(since);
            lastDump = now;
            dumps++;
        }
    }

    private static void dump(long since) {
        Thread t = game;
        if (t == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("[Builder-Watchdog] Spiel-Thread haengt seit ").append(since).append(" ms (")
            .append(builderInfo).append("), Thread-Zustand ").append(t.getState()).append(':');
        StackTraceElement[] st = t.getStackTrace();
        for (int i = 0; i < st.length && i < MAX_FRAMES; i++) sb.append("\n\tat ").append(st[i]);
        if (st.length > MAX_FRAMES) sb.append("\n\t... ").append(st.length - MAX_FRAMES).append(" weitere");
        BuilderCore.LOG.warn(sb.toString());
    }
}
