package coconut.event;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Minimaler, reflektionsbasierter Event-Bus.
 *
 * <p>Ein Listener ist ein beliebiges Objekt (oder eine Klasse fuer statische Handler),
 * dessen mit {@link EventHandler} annotierte Methoden beim {@link #subscribe} registriert
 * und beim {@link #unsubscribe} wieder entfernt werden.
 *
 * <p>Kein Codegen, keine Fremdbibliothek - die Methodenliste pro Listener-Klasse wird
 * einmal ermittelt und danach gecacht.
 */
public class EventBus {
    /** Gecachte Handler-Methoden je Listener-Klasse. */
    private final Map<Class<?>, List<Method>> methodCache = new ConcurrentHashMap<>();

    /** Aktive Listener je Event-Typ, absteigend nach Prioritaet sortiert. */
    private final Map<Class<?>, List<Listener>> listeners = new HashMap<>();

    private static final Comparator<Listener> BY_PRIORITY =
        Comparator.comparingInt((Listener l) -> l.priority).reversed();

    public void subscribe(Object target) {
        register(target, target.getClass());
    }

    /** Registriert die statischen Handler einer Klasse. */
    public void subscribe(Class<?> target) {
        register(null, target);
    }

    public void unsubscribe(Object target) {
        remove(target, target.getClass());
    }

    public void unsubscribe(Class<?> target) {
        remove(null, target);
    }

    /** Feuert das Event und gibt es (fuer Ergebnis-Abfragen) zurueck. */
    public <T> T post(T event) {
        List<Listener> list;

        synchronized (listeners) {
            list = listeners.get(event.getClass());
            if (list == null || list.isEmpty()) return event;
            list = new ArrayList<>(list);
        }

        for (Listener listener : list) {
            listener.call(event);
        }

        return event;
    }

    private void register(Object instance, Class<?> type) {
        for (Method method : handlerMethods(type)) {
            boolean isStatic = Modifier.isStatic(method.getModifiers());
            if (instance == null && !isStatic) continue;
            if (instance != null && isStatic) continue;

            Class<?> eventType = method.getParameterTypes()[0];
            int priority = method.getAnnotation(EventHandler.class).priority();

            synchronized (listeners) {
                List<Listener> list = listeners.computeIfAbsent(eventType, k -> new ArrayList<>(4));
                list.add(new Listener(instance, method, priority));
                list.sort(BY_PRIORITY);
            }
        }
    }

    private void remove(Object instance, Class<?> type) {
        synchronized (listeners) {
            for (Method method : handlerMethods(type)) {
                List<Listener> list = listeners.get(method.getParameterTypes()[0]);
                if (list != null) list.removeIf(l -> l.instance == instance && l.method.equals(method));
            }
        }
    }

    private List<Method> handlerMethods(Class<?> type) {
        return methodCache.computeIfAbsent(type, klass -> {
            List<Method> found = new ArrayList<>();

            for (Class<?> c = klass; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Method method : c.getDeclaredMethods()) {
                    if (!method.isAnnotationPresent(EventHandler.class)) continue;

                    if (method.getParameterCount() != 1) {
                        throw new IllegalArgumentException(
                            "@EventHandler " + c.getName() + "#" + method.getName() + " braucht genau einen Parameter.");
                    }

                    method.setAccessible(true);
                    found.add(method);
                }
            }

            return found;
        });
    }

    private static final class Listener {
        final Object instance;
        final Method method;
        final int priority;

        Listener(Object instance, Method method, int priority) {
            this.instance = instance;
            this.method = method;
            this.priority = priority;
        }

        void call(Object event) {
            try {
                method.invoke(instance, event);
            } catch (Throwable e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                throw new RuntimeException(
                    "Fehler in Event-Handler " + method.getDeclaringClass().getSimpleName() + "#" + method.getName(), cause);
            }
        }
    }
}
