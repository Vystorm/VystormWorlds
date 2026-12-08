package at.esoren.vystormworlds;

import Vystorm.vystorm_core.CoreApi;
import org.bukkit.plugin.java.JavaPlugin;

/** The plugin.yml main class: checks the Vystorm Core version, then starts {@link FullMode}. */
public final class WorldsPlugin extends JavaPlugin {
    private Runnable disable;

    @Override public void onEnable() {
        if (!CoreApi.atLeast("0.66.0")) {
            getLogger().severe("Vystorm Worlds requires Vystorm Core 0.66.0 or newer.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        FullMode full = new FullMode(this);
        disable = full::onDisable;
        full.onEnable();
    }

    @Override public void onDisable() {
        if (disable != null) disable.run();
        disable = null;
    }
}
