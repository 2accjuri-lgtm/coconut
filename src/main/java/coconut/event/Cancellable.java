package coconut.event;

/** Basis fuer Events, die ein Listener abbrechen kann. */
public class Cancellable {
    private boolean cancelled;

    public void cancel() {
        this.cancelled = true;
    }

    public boolean isCancelled() {
        return cancelled;
    }

    public void setCancelled(boolean cancelled) {
        this.cancelled = cancelled;
    }
}
