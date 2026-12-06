package at.esoren.vystormworlds;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

final class LiteMode implements CommandExecutor, Listener {
    static final String NOTICE = "Running in Lite mode. Install Vystorm Core for menus, settings and more: https://www.spigotmc.org/resources/vystorm-core.139848/";
    private static final String USAGE = "Use /worldslite create <name>, /worldslite load <name> or /worldslite tp <name>.";
    private static final String MARKER = ".vystorm-worlds-lite";
    private final JavaPlugin plugin;

    LiteMode(JavaPlugin plugin) { this.plugin = plugin; }

    void enable() {
        plugin.getCommand("worldslite").setExecutor(this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getLogger().info(NOTICE);
    }

    @EventHandler public void joined(PlayerJoinEvent event) {
        if (event.getPlayer().isOp()) event.getPlayer().sendMessage(NOTICE);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("vystormworlds.admin")) {
            sender.sendMessage("You need vystormworlds.admin.");
            return true;
        }
        if (args.length != 2) {
            sender.sendMessage(USAGE);
            return true;
        }
        String name = args[1];
        if (args[0].equalsIgnoreCase("tp")) {
            teleport(sender, name);
            return true;
        }
        if (!name.matches("[a-z0-9_-]{1,40}")) {
            sender.sendMessage("Use 1 to 40 lowercase letters, digits, underscores or hyphens for the world name.");
            return true;
        }
        try {
            WorldPaths paths = WorldPaths.detect(plugin.getServer());
            Path folder = paths.folder(name);
            World loaded = loaded(name);
            switch (args[0].toLowerCase(java.util.Locale.ROOT)) {
                case "create" -> {
                    if (loaded != null || Files.exists(folder, LinkOption.NOFOLLOW_LINKS)
                            || Files.exists(paths.container().resolve(name), LinkOption.NOFOLLOW_LINKS)) {
                        sender.sendMessage("That world name or folder already exists.");
                        break;
                    }
                    World world = createWorld(name, paths.modern());
                    if (world == null) sender.sendMessage("The server could not create the world.");
                    else {
                        Files.createFile(world.getWorldFolder().toPath().resolve(MARKER));
                        sender.sendMessage("Created " + name + ".");
                    }
                }
                case "load" -> {
                    if (!owned(folder)) sender.sendMessage("Only worlds created in Lite mode can be loaded here.");
                    else if (loaded != null) sender.sendMessage("Already loaded.");
                    else if (createWorld(name, paths.modern()) == null) sender.sendMessage("The server could not load the world.");
                    else sender.sendMessage("Loaded " + name + ".");
                }
                default -> sender.sendMessage(USAGE);
            }
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            sender.sendMessage("World operation failed. See the server log for details.");
            plugin.getLogger().log(java.util.logging.Level.WARNING, "Could not " + args[0] + " " + name, failure);
        }
        return true;
    }

    private World loaded(String name) {
        World world = plugin.getServer().getWorld(name);
        if (world != null) return world;
        // Keyed dimensions can have a Bukkit world name different from their creation name.
        return plugin.getServer().getWorlds().stream()
                .filter(w -> w.getKey().getNamespace().equals(NamespacedKey.MINECRAFT) && w.getKey().getKey().equals(name))
                .findFirst().orElse(null);
    }

    private void teleport(CommandSender sender, String name) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Only players can teleport.");
            return;
        }
        World world = loaded(name);
        if (world == null || !(world.equals(plugin.getServer().getWorlds().getFirst()) || owned(world.getWorldFolder().toPath()))) {
            sender.sendMessage("Choose the main server world or a loaded Lite world.");
            return;
        }
        if (!player.teleport(world.getSpawnLocation())) sender.sendMessage("Teleport cancelled.");
    }

    private static boolean owned(Path folder) {
        return !Files.isSymbolicLink(folder) && Files.isRegularFile(folder.resolve(MARKER), LinkOption.NOFOLLOW_LINKS)
                && !WorldPaths.coreWorld(folder);
    }

    private World createWorld(String name, boolean modern) throws ReflectiveOperationException {
        WorldCreator creator = modern
                ? (WorldCreator) WorldCreator.class.getMethod("ofKey", NamespacedKey.class).invoke(null, NamespacedKey.minecraft(name))
                : new WorldCreator(name);
        return plugin.getServer().createWorld(creator);
    }
}
