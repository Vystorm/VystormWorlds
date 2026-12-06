package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.logging.Logger;
import org.bukkit.Server;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;

class CoreFreeStartupTest {
    @Test void pluginFromDescriptorEnablesAndDisablesWithNoCoreClassesVisible() throws Exception {
        String main = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                new java.io.File("src/main/resources/plugin.yml")).getString("main");
        URL classes = WorldsPlugin.class.getProtectionDomain().getCodeSource().getLocation();
        try (URLClassLoader isolated = new URLClassLoader(new URL[]{classes}, getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("Vystorm.vystorm_core.")) throw new ClassNotFoundException(name);
                if (!name.startsWith("at.esoren.vystormworlds.")) return super.loadClass(name, resolve);
                synchronized (getClassLoadingLock(name)) {
                    Class<?> type = findLoadedClass(name);
                    if (type == null) type = findClass(name);
                    if (resolve) resolveClass(type);
                    return type;
                }
            }
        }) {
            assertThrows(ClassNotFoundException.class, () -> isolated.loadClass("Vystorm.vystorm_core.CoreApi"));
            Class<? extends JavaPlugin> entry = isolated.loadClass(main).asSubclass(JavaPlugin.class);
            JavaPlugin plugin = mock(entry, CALLS_REAL_METHODS);
            Server server = mock(Server.class);
            PluginManager plugins = mock(PluginManager.class);
            PluginCommand command = mock(PluginCommand.class);
            doReturn(server).when(plugin).getServer();
            doReturn(command).when(plugin).getCommand("worldslite");
            doReturn(Logger.getLogger("CoreFreeStartupTest")).when(plugin).getLogger();
            when(server.getPluginManager()).thenReturn(plugins);

            plugin.onEnable();
            var listener = org.mockito.ArgumentCaptor.forClass(org.bukkit.event.Listener.class);
            verify(plugins).registerEvents(listener.capture(), same(plugin));
            assertEquals(isolated, listener.getValue().getClass().getClassLoader());
            assertEquals("LiteMode", listener.getValue().getClass().getSimpleName());
            listener.getValue().getClass().getDeclaredMethods();
            plugin.onDisable();
        }
    }
}
