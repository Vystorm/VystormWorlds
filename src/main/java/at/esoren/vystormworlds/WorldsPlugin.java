package at.esoren.vystormworlds;

import Vystorm.vystorm_core.CoreApi;
import org.bukkit.plugin.java.JavaPlugin;

/** The plugin.yml main class: checks the Vystorm Core version, then starts {@link FullMode}. */
public final class WorldsPlugin extends JavaPlugin {
    private Runnable disable;
    private FullMode full;

    /** before the server loads its worlds: a generator change that waits for this start is applied now (1.25.0) */
    @Override public void onLoad() {
        try { at.esoren.vystormworlds.land.LandSwitch.atStart(getDataFolder(), getLogger()); }
        catch (RuntimeException | LinkageError failure) { getLogger().severe("Generator changes could not be checked: " + failure); }
        try { at.esoren.vystormworlds.land.DeepLand.atStart(getDataFolder(), getLogger()); }
        catch (RuntimeException | LinkageError failure) { getLogger().severe("The deeper overworld could not be checked: " + failure); }
        try { PregenTrim.atStart(getDataFolder(), getLogger()); }
        catch (RuntimeException | LinkageError failure) { getLogger().severe("Confirmed trims could not be applied: " + failure); }
        // 1.26.0 (after the trim, which removes chunks): worlds whose zones or game version changed since their last load get their land written down now
        try { ExistingLand.atStart(this); }
        catch (RuntimeException | LinkageError failure) { getLogger().severe("Changed zones and game versions could not be checked: " + failure); }
    }

    @Override public void onEnable() {
        if (!CoreApi.atLeast("0.84.0")) {
            getLogger().severe("Vystorm Worlds requires Vystorm Core 0.84.0 or newer.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        FullMode full = new FullMode(this);
        disable = full::onDisable;
        full.onEnable();
        this.full = full;
    }

    /**
     * 1.26.0: {@code generator: VystormWorlds} (or {@code VystormWorlds:OTHER}) for a world the server makes itself: its
     * land with the generator zones of worlds.yml. The plugin loads at STARTUP for this, before the server's worlds.
     */
    @Override public org.bukkit.generator.ChunkGenerator getDefaultWorldGenerator(String worldName, String id) {
        FullMode mode = full;
        if (mode == null) {
            getLogger().severe("World " + worldName + " names Vystorm Worlds as its generator, but the plugin did not start; it gets vanilla land.");
            return null;
        }
        try { return mode.serverGenerator(worldName, id); }
        catch (RuntimeException | LinkageError failure) {
            getLogger().log(java.util.logging.Level.SEVERE, "World " + worldName + ": the generator of Vystorm Worlds failed; it gets vanilla land.", failure);
            return null;
        }
    }

    @Override public void onDisable() {
        if (disable != null) disable.run();
        disable = null;
    }
}
