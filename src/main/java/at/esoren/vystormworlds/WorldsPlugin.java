package at.esoren.vystormworlds;

import java.util.regex.Pattern;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

public final class WorldsPlugin extends JavaPlugin {
    private static final Pattern VERSION = Pattern.compile("(\\d+)\\.(\\d+)(?:\\.\\d+)?(?:[-+].+)?");
    private Runnable disable;

    @Override public void onEnable() {
        Plugin core = getServer().getPluginManager().getPlugin("vystorm_core");
        if (core != null && core.isEnabled() && supported(core.getDescription().getVersion())) {
            FullMode full = new FullMode(this);
            disable = full::onDisable;
            full.onEnable();
            getCommand("worldslite").setExecutor((sender, command, label, args) -> {
                sender.sendMessage("Vystorm Core is active. Use /worlds.");
                return true;
            });
        } else {
            new LiteMode(this).enable();
        }
    }

    static boolean supported(String version) {
        var match = VERSION.matcher(version == null ? "" : version);
        if (!match.matches()) return false;
        try {
            return Integer.parseInt(match.group(1)) > 0 || Integer.parseInt(match.group(2)) >= 66;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    @Override public void onDisable() {
        if (disable != null) disable.run();
        disable = null;
    }
}
