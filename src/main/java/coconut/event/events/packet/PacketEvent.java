package coconut.event.events.packet;

import coconut.event.Cancellable;
import net.minecraft.network.ClientConnection;
import net.minecraft.network.packet.Packet;

/** Pakete auf dem Weg rein und raus - beide abbrechbar. */
public class PacketEvent {
    public static class Receive extends Cancellable {
        public final Packet<?> packet;
        public final ClientConnection connection;

        public Receive(Packet<?> packet, ClientConnection connection) {
            setCancelled(false);
            this.packet = packet;
            this.connection = connection;
        }
    }

    /** Abgebrochen heisst: das Paket verlaesst den Client nicht. */
    public static class Send extends Cancellable {
        public final Packet<?> packet;
        public final ClientConnection connection;

        public Send(Packet<?> packet, ClientConnection connection) {
            setCancelled(false);
            this.packet = packet;
            this.connection = connection;
        }
    }
}
