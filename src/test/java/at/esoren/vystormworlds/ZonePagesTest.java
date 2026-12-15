package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import Vystorm.vystorm_core.panel.PanelContext;
import Vystorm.vystorm_core.panel.PanelTesting;
import at.esoren.vystormworlds.zones.ZoneSet;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 1.24.0: the generator zone pages as the screen sees them. */
class ZonePagesTest {
    private final ZonePages.Handlers handlers = mock(ZonePages.Handlers.class);
    private static final List<AdminPages.Choice> GENERATORS = List.of(new AdminPages.Choice("VystormStrata", "Plugin: VystormStrata"), new AdminPages.Choice("preset:a:b", "Preset: A"));

    private static ZoneSet zones(String... lines) {
        ZoneSet set = ZoneSet.NONE;
        for (String line : lines) set = WorldZones.change(set, List.of(line.split(" ")));
        return set;
    }

    private static ZoneView view(ZoneSet zones, String refused, boolean waiting, int percent) { return new ZoneView("farm", zones, GENERATORS, refused, "", 2, waiting, percent); }

    private static final ZoneSet SOME = zones("add area x -20k -10k VystormStrata:alps", "add north 30k VystormStrata", "add south 20k Iris:overworld", "add around 90k vanilla", "off 3");

    @Test void givenZones_whenRendered_thenEveryZoneAndEveryDirectionHasItsButtons() throws Exception {
        var doc = PanelTesting.render(ZonePages.render(WorldPageTest.context("en"), view(SOME, "", true, 40), null, "compass", handlers));
        assertEquals("compass", PanelTesting.find(doc, "zone-tabs").get("selected").getAsString());
        for (int n = 1; n <= 4; n++) for (String id : List.of("zone-on-", "zone-edit-", "zone-up-", "zone-remove-")) assertNotNull(PanelTesting.find(doc, "zone-table/zone-" + n + "/" + id + n), id + n);
        for (String side : List.of("north", "east", "south", "west")) assertNotNull(PanelTesting.find(doc, "zone-side-" + side), side);
        for (String id : List.of("zone-new-area", "zone-new-around", "zone-width", "zone-style", "zone-pass", "zone-center", "back")) assertNotNull(PanelTesting.find(doc, id), id);
        assertTrue(PanelTesting.find(doc, "zone-table/zone-1/zone-remove-1").has("confirm") && PanelTesting.find(doc, "zone-reload").has("confirm"));
        String text = doc.toString();
        assertTrue(text.contains("Chunks that already exist stay exactly as they are"));
        assertTrue(text.contains("North: from 30 000 blocks on") && text.contains("Iris:overworld") && text.contains("X -20 000 to -10 000, Z everywhere"), text);
        assertTrue(text.contains("40 %"));
    }

    @Test void givenAWorldThatCannotHaveZones_whenRendered_thenOnlyTheReasonIsShown() throws Exception {
        var doc = PanelTesting.render(ZonePages.render(WorldPageTest.context("en"), view(ZoneSet.NONE, "made by the server", false, -1), null, "list", handlers));
        assertTrue(doc.toString().contains("made by the server"));
        assertNull(PanelTesting.find(doc, "zone-tabs"));
        assertNull(PanelTesting.find(doc, "zone-reload"));
    }

    @Test void givenTheForm_whenRendered_thenItHasTheFieldsOfItsKind() throws Exception {
        PanelContext ctx = WorldPageTest.context("en");
        var area = PanelTesting.render(ZonePages.render(ctx, view(SOME, "", false, -1), ZoneForm.of(1, SOME.zones().get(0)), "list", handlers));
        for (String id : List.of("source", "id", "x1", "x2", "z1", "z2", "zone-form-remove")) assertNotNull(PanelTesting.find(area, id), id);
        assertEquals("alps", PanelTesting.find(area, "id").get("value").getAsString());
        var side = PanelTesting.render(ZonePages.render(ctx, view(SOME, "", false, -1), ZoneForm.fresh("east"), "list", handlers));
        assertNotNull(PanelTesting.find(side, "x1"));
        for (String id : List.of("x2", "z1", "zone-form-remove")) assertNull(PanelTesting.find(side, id), id);
    }

    @Test void givenEveryLanguage_whenRendered_thenNoKeyShowsAndEveryButtonLabelFits() throws Exception {
        var lang = WorldsPanelTest.lang();
        for (String code : WorldPageTest.LANGUAGES) {
            for (String key : List.of("zone-open-menu", "zone-back", "zone-tab-list", "zone-tab-compass", "zone-tab-edge", "zone-reload", "zone-on", "zone-off", "zone-edit", "zone-up", "zone-remove",
                    "zone-new-area", "zone-new-around", "zone-save", "zone-set")) {
                String label = lang.plain(code, key);
                assertTrue(!label.equals(key) && label.length() <= 14, code + " " + key + " = " + label);
            }
            PanelContext ctx = WorldPageTest.context(code);
            ZoneSet over = zones("add area x 0 50 a:b", "add area x 10 20 c:d", "add area x 40 900 c:d", "add around 100 900 c:d");
            for (ZoneForm form : new ZoneForm[] {null, ZoneForm.fresh("area"), ZoneForm.fresh("around"), ZoneForm.of(1, over.zones().get(0))})
                assertFalse(PanelTesting.render(ZonePages.render(ctx, view(over, "", true, 5), form, "list", handlers)).toString().matches("(?s).*\"(text|label|title|tooltip)\":\"zones?-[a-z-]+\".*"), code);
        }
    }
}
