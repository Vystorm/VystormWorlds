package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.TreeSet;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** 1.26.0: one permission per world setting, all given to admins through vystormworlds.set.*. */
class SettingPermissionsTest {
    @Test
    void everySettingHasItsNodeUnderSetStar() throws Exception {
        YamlConfiguration yml;
        try (var in = new InputStreamReader(getClass().getResourceAsStream("/plugin.yml"), StandardCharsets.UTF_8)) { yml = YamlConfiguration.loadConfiguration(in); }
        // Bukkit YAML splits the node names on their dots: the children show up as nested keys
        Object perms = yml.get("permissions");
        assertNotNull(perms);
        var section = yml.getConfigurationSection("permissions");
        Set<String> found = new TreeSet<>();
        for (String key : section.getKeys(true)) if (key.contains("set.*.children.vystormworlds.set.")) found.add(key.substring(key.lastIndexOf("set.") + 4));
        assertEquals(new TreeSet<>(Properties.KEYS), found);
        assertTrue(section.getKeys(true).contains("vystormworlds.admin.children.vystormworlds.set.*"));
        assertEquals("vystormworlds.set.price", Properties.node("price"));
    }
}
