package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.io.TempDir;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

class LiteModeTest {
    @Test void selectsFullOnlyForSupportedVersions() {
        for (String version : new String[]{"0.66.0", "0.79.0-Vystorm-Core-26.2", "1.0.0"})
            assertTrue(WorldsPlugin.supported(version), version);
        for (String version : new String[]{"0.65.99", "unknown", "0.7.9"})
            assertFalse(WorldsPlugin.supported(version), version);
    }

    @Test void startsWithoutCoreAndOnlyAllowsAdminsToCreateWorlds() {
        if (Boolean.getBoolean("withoutCore")) {
            assertThrows(ClassNotFoundException.class, () -> Class.forName("Vystorm.vystorm_core.CoreApi"));
        }
        WorldsPlugin plugin = mock(WorldsPlugin.class, CALLS_REAL_METHODS);
        Server server = mock(Server.class);
        PluginManager pm = mock(PluginManager.class);
        PluginCommand command = mock(PluginCommand.class);
        doReturn(server).when(plugin).getServer();
        when(server.getPluginManager()).thenReturn(pm);
        Logger logger = mock(Logger.class);
        doReturn(logger).when(plugin).getLogger();
        doReturn(command).when(plugin).getCommand("worldslite");
        plugin.onEnable();
        var listener = org.mockito.ArgumentCaptor.forClass(LiteMode.class);
        verify(pm).registerEvents(listener.capture(), same(plugin));
        verify(command).setExecutor(listener.getValue());
        verify(logger).info(LiteMode.NOTICE);
        var join = mock(org.bukkit.event.player.PlayerJoinEvent.class);
        var player = mock(org.bukkit.entity.Player.class);
        when(join.getPlayer()).thenReturn(player);
        listener.getValue().joined(join);
        verify(player, never()).sendMessage(anyString());
        when(player.isOp()).thenReturn(true);
        listener.getValue().joined(join);
        verify(player).sendMessage(LiteMode.NOTICE);
        CommandSender sender = mock(CommandSender.class);
        listener.getValue().onCommand(sender, command, "worldslite", new String[]{"create", "farm"});
        verify(sender).sendMessage("You need vystormworlds.admin.");
        plugin.onDisable();
    }

    @Test void createsAndReopensALiteWorldAndRefusesAnExistingFolder(@TempDir Path root) throws Exception {
        var plugin = mock(JavaPlugin.class);
        var server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getWorldContainer()).thenReturn(root.toFile());
        var sender = mock(CommandSender.class);
        when(sender.hasPermission("vystormworlds.admin")).thenReturn(true);
        var world = mock(World.class);
        var folder = root.resolve("farm");
        when(world.getWorldFolder()).thenReturn(folder.toFile());
        when(server.createWorld(any(WorldCreator.class))).thenAnswer(call -> {
            assertEquals("farm", call.getArgument(0, WorldCreator.class).name());
            Files.createDirectories(folder);
            return world;
        });
        try (var creators = mockConstruction(WorldCreator.class, (creator, context) -> {
            assertEquals("farm", context.arguments().getFirst());
            when(creator.name()).thenReturn("farm");
        })) {
            var lite = new LiteMode(plugin);
            lite.onCommand(sender, null, "worldslite", new String[]{"create", "farm"});
            verify(sender).sendMessage("Created farm.");
            new LiteMode(plugin).onCommand(sender, null, "worldslite", new String[]{"load", "farm"});
            verify(sender).sendMessage("Loaded farm.");
            lite.onCommand(sender, null, "worldslite", new String[]{"create", "farm"});
            Files.createDirectory(root.resolve("foreign"));
            lite.onCommand(sender, null, "worldslite", new String[]{"load", "foreign"});
            verify(server, times(2)).createWorld(any());
        }
    }
}
