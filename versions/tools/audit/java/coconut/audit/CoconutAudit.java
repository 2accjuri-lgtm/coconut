package coconut.audit;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import org.spongepowered.asm.mixin.MixinEnvironment;

/**
 * Nur fuer den Probelauf `gradlew -p versions/<v> runAudit` (nie im Mod-Jar): sobald der Client
 * steht, zwingt Mixin alle Coconut-Mixins anzuwenden (audit) - ein falsches Ziel oder eine
 * unpassende Handler-Signatur faellt so ohne Spielen auf. Danach beendet sich der Client.
 */
public class CoconutAudit implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            try {
                MixinEnvironment.getCurrentEnvironment().audit();
                System.out.println("COCONUT-AUDIT: OK - alle Mixins angewendet");
            } catch (Throwable t) {
                System.out.println("COCONUT-AUDIT: FEHLER - " + t);
                t.printStackTrace(System.out);
            }
            client.stop();
        });
    }
}
