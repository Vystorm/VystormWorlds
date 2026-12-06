package at.esoren.vystormworlds;

import static org.mockito.Mockito.*;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import java.util.List;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LiteWorldLifecycleTest {
    @TempDir Path container;

    @Test void teleportsBetweenLiteAndMainWorldWhileProtectingForeignWorlds() throws Exception {
        JavaPlugin plugin = mock(JavaPlugin.class);
        Server server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getWorldContainer()).thenReturn(container.toFile());
        Player admin = mock(Player.class);
        when(admin.hasPermission("vystormworlds.admin")).thenReturn(true);
        World farm = mock(World.class);
        Path folder = container.resolve("farm");
        when(farm.getWorldFolder()).thenReturn(folder.toFile());
        Files.createDirectory(folder);
        Files.createFile(folder.resolve(".vystorm-worlds-lite"));
        World main = mock(World.class);
        World foreign = mock(World.class);
        when(main.getWorldFolder()).thenReturn(container.resolve("main").toFile());
        when(foreign.getWorldFolder()).thenReturn(container.resolve("foreign").toFile());
        when(server.getWorlds()).thenReturn(List.of(main, farm, foreign));
        when(server.getWorld("farm")).thenReturn(farm);
        when(server.getWorld("main")).thenReturn(main);
        when(server.getWorld("foreign")).thenReturn(foreign);
        Location spawn = new Location(farm, 1, 80, 2);
        Location home = new Location(main, 0, 64, 0);
        when(farm.getSpawnLocation()).thenReturn(spawn);
        when(main.getSpawnLocation()).thenReturn(home);
        when(admin.teleport(any(Location.class))).thenReturn(true);

        LiteMode lite = new LiteMode(plugin);
        for (String name : List.of("farm", "main", "foreign"))
            lite.onCommand(admin, null, "worldslite", new String[]{"tp", name});
        verify(admin).teleport(spawn);
        verify(admin).teleport(home);
        verify(foreign, never()).getSpawnLocation();
    }
}
