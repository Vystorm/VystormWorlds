package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A config.yml with a YAML error stays byte-identical; a reload keeps the last good settings and names the position. */
class BrokenYamlTest {
    private static final String BROKEN = "# my worlds\nselector:\n  enabled: false\nthis line has no colon\nteleport:\n  enabled: true\n";
    @TempDir Path dir;
    /** Core's YAML part (0.91.0): the config check goes through it. */
    private final Vystorm.vystorm_core.config.YamlFilesInterface yaml = spy(new Vystorm.vystorm_core.config.YamlFilesInterface() {});

    private FullMode plugin(AtomicReference<FileConfiguration> config) throws Exception {
        FullMode plugin = new FullMode(mock(org.bukkit.plugin.java.JavaPlugin.class));
        File configFile = dir.resolve("config.yml").toFile();
        doReturn(dir.toFile()).when(plugin.owner()).getDataFolder();
        doReturn(Logger.getLogger("BrokenYamlTest")).when(plugin.owner()).getLogger();
        doAnswer(call -> config.get()).when(plugin.owner()).getConfig();
        doAnswer(call -> { config.set(bukkitLoad(configFile)); return null; }).when(plugin.owner()).reloadConfig();
        doAnswer(call -> { config.get().save(configFile); return null; }).when(plugin.owner()).saveConfig();
        WorldRegistry registry = mock(WorldRegistry.class);
        when(registry.load()).thenReturn(true);
        var field = FullMode.class.getDeclaredField("registry");
        field.setAccessible(true);
        field.set(plugin, registry);
        Vystorm.vystorm_core.API core = mock(Vystorm.vystorm_core.API.class, RETURNS_DEEP_STUBS);
        when(core.data().yaml()).thenReturn(yaml);
        var hub = FullMode.class.getDeclaredField("core");
        hub.setAccessible(true);
        hub.set(plugin, core);
        return plugin;
    }

    /** Bukkit's YamlConfiguration.loadConfiguration without a server: a parse error only gives an empty config. */
    static YamlConfiguration bukkitLoad(File file) {
        YamlConfiguration yaml = new YamlConfiguration();
        try { yaml.load(file); } catch (Exception logged) { /* Bukkit logs it and returns what it has */ }
        return yaml;
    }

    @Test void givenABrokenConfig_whenTheStartReadsIt_thenTheFileIsByteIdentical() throws Exception {
        Path config = Files.writeString(dir.resolve("config.yml"), BROKEN);
        FullMode plugin = plugin(new AtomicReference<>(new YamlConfiguration()));
        assertFalse(plugin.readConfig());
        verify(plugin.owner(), never()).saveConfig();
        assertArrayEquals(BROKEN.getBytes(), Files.readAllBytes(config));
        verify(yaml).problem(config.toFile());
    }

    @Test void givenABrokenConfig_whenReloaded_thenTheLastGoodSettingsStayAndTheProblemNamesLineAndColumn() throws Exception {
        Path config = Files.writeString(dir.resolve("config.yml"), BROKEN);
        YamlConfiguration good = new YamlConfiguration();
        good.set(Features.FAVORITES, false);
        FullMode plugin = plugin(new AtomicReference<>(good));
        plugin.reload();
        assertArrayEquals(BROKEN.getBytes(), Files.readAllBytes(config));
        verify(plugin.owner(), never()).reloadConfig();
        assertFalse(plugin.owner().getConfig().getBoolean(Features.FAVORITES, true), "last good settings");
        assertEquals("line 5, column 1: could not find expected ':'", plugin.configProblem());
    }
}
