package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;

import Vystorm.vystorm_core._uiMethods.settings.SetupDefinition;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * T-364 (1.23.0): the setup.yml gameplay section parses with Core's own parser against the shipped config.yml, lists
 * every gameplay switch of the audit, and a fresh install starts with all of them off; world management, selector,
 * portals, resets and menus stay on.
 */
class SetupGameplayTest {
    private static final List<String> GAMEPLAY = List.of("respawn.same-world", "teleport.return-to-last-position",
            "teleport.safe-spot.enabled", "groups.enabled", "world-rules.enabled", "entry-rules.enabled", "build-height.enabled",
            "border.enabled", "border-events.enabled");

    private static SetupDefinition.Target t(String path) { return new SetupDefinition.Target("config.yml", path); }

    @Test void givenShippedSetup_whenParsedByCore_thenEveryGameplaySwitchIsDeclaredAndStartsOff() throws Exception {
        var gameplay = SetupDefinition.fromResources(Path.of("src/main/resources")).gameplay();
        assertTrue(gameplay.declared());
        for (String path : GAMEPLAY) assertTrue(gameplay.switches().contains(t(path)), path);
        assertEquals(GAMEPLAY.size(), gameplay.switches().size(), "no switch outside the audit row");
        var inert = gameplay.inertValues();
        for (String path : GAMEPLAY) assertEquals(false, inert.get(t(path)), path);
        for (String stays : List.of("management.enabled", "selector.enabled", "portals.enabled", "reset.enabled", "admin-menu.enabled", "autoload"))
            assertFalse(inert.containsKey(t(stays)), stays + " is not gameplay (owner-approved audit)");
    }

    @Test void givenEveryGroup_whenRead_thenItHasAllSevenLanguagesAndTheChoicesResolve() throws Exception {
        var gameplay = SetupDefinition.fromResources(Path.of("src/main/resources")).gameplay();
        for (var group : gameplay.groups())
            for (String code : List.of("en", "de", "fr", "es", "it", "pt_br", "ru", "zh_cn", "nl", "pl", "id", "ja", "ko", "tr", "vi", "el")) {
                assertFalse(group.label().getOrDefault(code, "").isBlank(), group.id() + " label " + code);
                assertFalse(group.description().getOrDefault(code, "").isBlank(), group.id() + " description " + code);
            }
        assertEquals(Set.of("travel", "inventories", "rules", "borders"), gameplay.groupsOf("all"));
        assertEquals(Set.of("rules", "borders"), gameplay.groupsOf("admin-worlds"));
        var preset = gameplay.values(gameplay.groupsOf("admin-worlds"), target -> Boolean.TRUE);
        assertEquals(false, preset.get(t("respawn.same-world")));
        assertEquals(true, preset.get(t("world-rules.enabled")));
    }
}
