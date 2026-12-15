package at.esoren.vystormworlds;

import Vystorm.vystorm_core.schedule.TaskGroup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Consumer;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * The kinds of work of Core's {@link TaskGroup} (1.26.0, Folia): region work for chunks and blocks, entity work for
 * players, global work for the plugin's own state. Core 0.88.0 (capability {@code region-scheduling}) runs each kind on
 * the thread that owns it on Folia and on the main thread elsewhere. An older Core has only global work: then every kind
 * is global work on the main thread, as before. The newer calls are looked up once, so this class links against both.
 */
final class Sched {
    static final String CAPABILITY = "region-scheduling";
    /** {@code TaskGroup.ServerFeature.RUNTIME_WORLDS}: create, load or unload worlds while the server runs */
    static final String RUNTIME_WORLDS = "runtime-worlds";

    private static final MethodHandles.Lookup LOOKUP = MethodHandles.publicLookup();
    private static final MethodHandle REGION_CHUNK = virtual("region", BukkitTask.class, World.class, int.class, int.class, Runnable.class);
    private static final MethodHandle REGION_AT = virtual("region", BukkitTask.class, Location.class, Runnable.class);
    private static final MethodHandle REGION_LATER = virtual("regionLater", BukkitTask.class, Location.class, long.class, Runnable.class);
    private static final MethodHandle ENTITY = virtual("entity", BukkitTask.class, Entity.class, Runnable.class);
    private static final MethodHandle ENTITY_LATER = virtual("entityLater", BukkitTask.class, Entity.class, long.class, Runnable.class, Runnable.class);
    private static final MethodHandle EACH_PLAYER = virtual("eachPlayer", void.class, Consumer.class);
    private static final MethodHandle CONSOLE = virtual("console", java.util.concurrent.CompletableFuture.class, String.class);
    private static final MethodHandle REGION_THREADED = statik("regionThreaded", boolean.class);
    private static final MethodHandle OWNS_AT = statik("owns", boolean.class, Location.class);
    private static final MethodHandle OWNS_GLOBAL = statik("ownsGlobal", boolean.class);
    private static final MethodHandle SUPPORTS = statik("supports", boolean.class, String.class);
    private static final MethodHandle UNSUPPORTED = statik("unsupported", boolean.class, Plugin.class, String.class, String.class);

    private static MethodHandle virtual(String name, Class<?> result, Class<?>... args) {
        try { return LOOKUP.findVirtual(TaskGroup.class, name, MethodType.methodType(result, args)); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError older) { return null; }
    }

    private static MethodHandle statik(String name, Class<?> result, Class<?>... args) {
        try { return LOOKUP.findStatic(TaskGroup.class, name, MethodType.methodType(result, args)); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError older) { return null; }
    }

    private final TaskGroup tasks;
    private final boolean kinds;

    Sched(TaskGroup tasks) {
        this.tasks = tasks;
        boolean has;
        try { has = Vystorm.vystorm_core.CoreApi.has(CAPABILITY); } catch (RuntimeException | LinkageError old) { has = false; }
        this.kinds = has && REGION_CHUNK != null && ENTITY != null;
    }

    /** True when Core runs the kinds of work apart (0.88.0 and newer). */
    boolean kinds() { return kinds; }

    /** True on Folia (regions tick on their own threads). Always false with an older Core, which does not run there. */
    static boolean regionThreaded() {
        if (REGION_THREADED == null) return false;
        try { return (boolean) REGION_THREADED.invoke(); } catch (Throwable failure) { return false; }
    }

    /** Whether the server can do something ({@code runtime-worlds}, ...); an older Core runs on servers that can do all. */
    static boolean supports(String feature) {
        if (SUPPORTS == null) return true;
        try { return (boolean) SUPPORTS.invoke(feature); } catch (Throwable failure) { return true; }
    }

    /** Core's one console line for something this server cannot do; false. */
    static boolean unsupported(Plugin plugin, String feature, String what) {
        if (UNSUPPORTED != null) {
            try { return (boolean) UNSUPPORTED.invoke(plugin, feature, what); } catch (Throwable ignored) { /* below */ }
        }
        plugin.getLogger().info(what + " is not available on this server (" + feature + ").");
        return false;
    }

    /** Whether the current thread may touch this place (always true off Folia on the main thread). */
    static boolean owns(Location at) {
        if (OWNS_AT == null) return org.bukkit.Bukkit.isPrimaryThread();
        try { return (boolean) OWNS_AT.invoke(at); } catch (Throwable failure) { return org.bukkit.Bukkit.isPrimaryThread(); }
    }

    /** Whether the current thread is the global one (the main thread off Folia). */
    static boolean ownsGlobal() {
        if (OWNS_GLOBAL == null) return org.bukkit.Bukkit.isPrimaryThread();
        try { return (boolean) OWNS_GLOBAL.invoke(); } catch (Throwable failure) { return org.bukkit.Bukkit.isPrimaryThread(); }
    }

    /** Global work: the plugin's own state, the world list, console output. */
    BukkitTask global(Runnable r) { return tasks.now(r); }

    BukkitTask globalLater(long delay, Runnable r) { return tasks.later(delay, r); }

    /** Work on the blocks of one chunk, on the thread that owns it. */
    BukkitTask region(World world, int chunkX, int chunkZ, Runnable r) {
        if (!kinds) return tasks.now(r);
        try { return (BukkitTask) REGION_CHUNK.invoke(tasks, world, chunkX, chunkZ, r); }
        catch (Throwable failure) { throw rethrow(failure); }
    }

    /** Work at a place, on the thread that owns it. */
    BukkitTask region(Location at, Runnable r) {
        if (!kinds || REGION_AT == null) return tasks.now(r);
        try { return (BukkitTask) REGION_AT.invoke(tasks, at, r); }
        catch (Throwable failure) { throw rethrow(failure); }
    }

    BukkitTask regionLater(Location at, long delay, Runnable r) {
        if (!kinds || REGION_LATER == null) return tasks.later(delay, r);
        try { return (BukkitTask) REGION_LATER.invoke(tasks, at, delay, r); }
        catch (Throwable failure) { throw rethrow(failure); }
    }

    /** Work on a player or another entity, on the thread that owns it now; nothing once it is gone. */
    BukkitTask entity(Entity entity, Runnable r) {
        if (!kinds) return tasks.now(() -> { if (entity.isValid()) r.run(); });
        try { return (BukkitTask) ENTITY.invoke(tasks, entity, r); }
        catch (Throwable failure) { throw rethrow(failure); }
    }

    BukkitTask entityLater(Entity entity, long delay, Runnable r) {
        if (!kinds || ENTITY_LATER == null) return tasks.later(delay, () -> { if (entity.isValid()) r.run(); });
        try { return (BukkitTask) ENTITY_LATER.invoke(tasks, entity, delay, r, (Runnable) () -> { }); }
        catch (Throwable failure) { throw rethrow(failure); }
    }

    /** Runs {@code action} for every online player on that player's thread. */
    @SuppressWarnings("unchecked")
    void eachPlayer(Consumer<? super Player> action) {
        if (kinds && EACH_PLAYER != null) {
            try { EACH_PLAYER.invoke(tasks, action); return; }
            catch (Throwable failure) { throw rethrow(failure); }
        }
        for (Player p : org.bukkit.Bukkit.getOnlinePlayers()) action.accept(p);
    }

    /** A console command where the server allows it (the global thread on Folia). */
    void console(String line) {
        if (kinds && CONSOLE != null) {
            try { CONSOLE.invoke(tasks, line); return; }
            catch (Throwable failure) { throw rethrow(failure); }
        }
        org.bukkit.Bukkit.dispatchCommand(org.bukkit.Bukkit.getConsoleSender(), line);
    }

    private static RuntimeException rethrow(Throwable failure) {
        if (failure instanceof RuntimeException r) return r;
        if (failure instanceof Error e) throw e;
        return new IllegalStateException(failure);
    }
}
