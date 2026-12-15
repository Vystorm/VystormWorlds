package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** {@code vystormworlds:caves} works like {@code preset:vystormworlds:caves}; other plugins keep their own names. */
class ShortPresetNameTest {
    private static final Set<String> PRESETS = Set.of("vystormworlds:caves", "vystormstrata:alps");

    @Test
    void ownShortNameIsThePreset() {
        GeneratorSpec spec = Generators.presetOf(GeneratorSpec.parse("VystormWorlds:caves"), "VystormWorlds", PRESETS::contains);
        assertEquals(GeneratorSpec.preset("vystormworlds:caves"), spec);
        assertEquals("preset:vystormworlds:caves", spec.toString());
    }

    @Test
    void othersStayPlugins() {
        assertNull(Generators.presetOf(GeneratorSpec.parse("VystormStrata:alps"), "VystormWorlds", PRESETS::contains));
        assertNull(Generators.presetOf(GeneratorSpec.parse("VystormWorlds:nothing"), "VystormWorlds", PRESETS::contains));
        assertNull(Generators.presetOf(GeneratorSpec.parse("VystormWorlds"), "VystormWorlds", PRESETS::contains));
        assertNull(Generators.presetOf(GeneratorSpec.parse("preset:vystormworlds:caves"), "VystormWorlds", PRESETS::contains));
    }
}
