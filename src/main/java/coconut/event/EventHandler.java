package coconut.event;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Markiert eine Methode als Event-Listener. Die Methode muss genau einen Parameter
 * haben - der Typ dieses Parameters bestimmt, auf welches Event sie hoert.
 *
 * <pre>{@code
 * @EventHandler
 * private void onTick(TickEvent.Post event) { ... }
 * }</pre>
 *
 * Hoehere {@link #priority()} laeuft zuerst.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface EventHandler {
    int priority() default 0;
}
