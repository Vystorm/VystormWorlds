package at.esoren.vystormworlds.land;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Hides one expected server note while a height change is finished (1.27.0). After the overworld got a new height, the
 * server reads each old chunk's height maps, finds them sized for the old height, logs "Ignoring heightmap data for
 * chunk ..., size does not match" four times and rebuilds them (which is right). The fill job loads every old chunk, so
 * a big world would write millions of such lines. Only lines starting with exactly that text are dropped; they are
 * counted and the count is logged when the job ends. Installed through reflection on the server's log4j (no compile
 * dependency); if that is not there, nothing happens.
 */
public final class LogQuiet {
    static final String NOTE = "Ignoring heightmap data for chunk";
    private static final AtomicLong HIDDEN = new AtomicLong();
    private static volatile boolean installed;

    private LogQuiet() {}

    public static long hidden() { return HIDDEN.get(); }

    /** whether a log line is the note this hides */
    static boolean matches(Object message) {
        if (message == null) return false;
        if (message instanceof CharSequence s) return s.toString().startsWith(NOTE);
        if (message instanceof org.apache.logging.log4j.message.Message m) {
            String format = m.getFormat();
            return format != null && format.startsWith(NOTE) || String.valueOf(m.getFormattedMessage()).startsWith(NOTE);
        }
        return false;
    }

    static synchronized void install(Logger log) {
        if (installed) return;
        try {
            Object context = org.apache.logging.log4j.LogManager.getContext(false);
            ClassLoader loader = context.getClass().getClassLoader();
            Class<?> filter = Class.forName("org.apache.logging.log4j.core.Filter", true, loader);
            Class<?> result = Class.forName("org.apache.logging.log4j.core.Filter$Result", true, loader);
            Class<?> state = Class.forName("org.apache.logging.log4j.core.LifeCycle$State", true, loader);
            Class<?> event = Class.forName("org.apache.logging.log4j.core.LogEvent", true, loader);
            Object deny = enumValue(result, "DENY"), neutral = enumValue(result, "NEUTRAL"), started = enumValue(state, "STARTED");
            Method eventMessage = event.getMethod("getMessage");
            Object quiet = Proxy.newProxyInstance(loader, new Class<?>[] {filter}, (self, method, args) -> switch (method.getName()) {
                case "filter" -> {
                    boolean hit = false;
                    if (args != null) for (Object a : args) {
                        Object m = event.isInstance(a) ? eventMessage.invoke(a) : a;
                        if (matches(m)) { hit = true; break; }
                    }
                    if (hit) HIDDEN.incrementAndGet();
                    yield hit ? deny : neutral;
                }
                case "getOnMatch" -> deny;
                case "getOnMismatch" -> neutral;
                case "getState" -> started;
                case "isStarted" -> true;
                case "isStopped" -> false;
                case "hashCode" -> System.identityHashCode(self);
                case "equals" -> self == args[0];
                case "toString" -> "VystormWorlds height map note filter";
                default -> null;
            });
            Object config = context.getClass().getMethod("getConfiguration").invoke(context);
            config.getClass().getMethod("addFilter", filter).invoke(config, quiet);
            context.getClass().getMethod("updateLoggers").invoke(context);
            installed = true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            log.fine("Vystorm Worlds: the server notes about old height maps stay visible (" + unavailable + ")");
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object enumValue(Class<?> type, String name) { return Enum.valueOf((Class) type, name); }
}
