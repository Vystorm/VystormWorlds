package at.esoren.vystormworlds;

import Vystorm.vystorm_core.panel.Panel;
import Vystorm.vystorm_core.panel.PanelAction;
import Vystorm.vystorm_core.panel.PanelContext;
import Vystorm.vystorm_core.panel.Result;
import Vystorm.vystorm_core.panel.Ui;
import at.esoren.vystormworlds.zones.Zone;
import at.esoren.vystormworlds.zones.ZoneSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Material;

/**
 * The generator zones of one world on Vystorm Screens (1.24.0): the list, a compass for the four directions, the look of
 * the edges, and one form for a zone. Pure renderer: it shows a {@link ZoneView}, every click goes to {@link Handlers}.
 */
final class ZonePages {
    static final String TAB_KEY = "zone-tab", FORM_KEY = "zone-form";
    static final List<String> TABS = List.of("list", "compass", "edge");

    interface Handlers {
        /** The words of {@code /worlds zones WORLD ...}; {@code seen} = the zone the player saw at that number, or null. */
        Result change(PanelAction a, List<String> words, Zone seen);
        Result tab(PanelAction a, String tab);
        /** Opens a form, or closes it with null. */
        Result edit(PanelAction a, ZoneForm form);
        Result save(PanelAction a, Map<String, Object> values);
        Result reload(PanelAction a);
        Result back(PanelAction a);
    }

    private ZonePages() {}

    static Panel render(PanelContext ctx, ZoneView v, ZoneForm form, String tab, Handlers h) {
        Panel panel = Panel.page(ctx.text("zone-title", "world", v.world())).subtitle(ctx.text("zone-subtitle")).icon(Ui.item(Material.FILLED_MAP)).size(Panel.Size.LARGE);
        List<String> notes = v.notes(ctx::text);
        for (int i = 0; i < notes.size(); i++) panel.child(Ui.text(notes.get(i)).id("zone-note-" + i));
        Ui.Button back = Ui.button("back").label(ctx.text(form == null ? "zone-back" : "zone-tab-list")).icon(Ui.item(Material.ARROW)).ghost();
        if (!v.refused().isEmpty() && v.zones().isEmpty()) return panel.footer(back.onClick(h::back));
        if (form != null) return panel.child(form(ctx, v, form, h)).footer(back.onClick(a -> h.edit(a, null)));
        panel.child(Ui.tabs("zone-tabs")
                .tab("list", ctx.text("zone-tab-list"), list(ctx, v, h))
                .tab("compass", ctx.text("zone-tab-compass"), compass(ctx, v, h))
                .tab("edge", ctx.text("zone-tab-edge"), edge(ctx, v, h))
                .select(TABS.contains(tab) ? tab : "list").onTab(h::tab));
        panel.footer(back.onClick(h::back));
        if (v.waiting()) panel.footer(Ui.button("zone-reload").label(ctx.text("zone-reload")).icon(Ui.item(Material.LIME_DYE)).primary()
                .confirm(ctx.text("zone-reload"), ctx.text("zone-reload-confirm", "world", v.world(), "players", v.players())).onClick(h::reload));
        return panel;
    }

    private static Ui.Box list(PanelContext ctx, ZoneView v, Handlers h) {
        List<Integer> numbers = new ArrayList<>();
        for (int i = 1; i <= v.zones().zones().size(); i++) numbers.add(i);
        Ui.Table table = Ui.table("zone-table").column("place", ctx.text("zone-col-place")).columnWidthPercent(32).column("generator", ctx.text("zone-col-generator")).columnWidthPercent(20)
                .column("state", "").columnWidthPercent(12).column("edit", "").columnWidthPercent(12).column("up", "").columnWidthPercent(12).column("remove", "").columnWidthPercent(12)
                .rows(numbers, n -> {
                    Zone zone = v.zones().zones().get(n - 1);
                    String place = n + ". " + ZoneView.place(zone, ctx::text), word = Integer.toString(n);
                    return Ui.row("zone-" + n).tooltip(place, v.generator(zone, ctx::text)).cell(place).cell(v.generator(zone, ctx::text))
                            .cell(Ui.button("zone-on-" + n).label(ctx.text(zone.on() ? "zone-on" : "zone-off")).icon(Ui.item(zone.on() ? Material.LIME_DYE : Material.GRAY_DYE))
                                    .tooltip(ctx.text("zone-on-desc")).onClick(a -> h.change(a, List.of(zone.on() ? "off" : "on", word), zone)))
                            .cell(Ui.button("zone-edit-" + n).label(ctx.text("zone-edit")).icon(Ui.item(Material.WRITABLE_BOOK)).onClick(a -> h.edit(a, ZoneForm.of(n, zone))))
                            .cell(Ui.button("zone-up-" + n).label(ctx.text("zone-up")).icon(Ui.item(Material.SPECTRAL_ARROW)).ghost().disabled(n == 1)
                                    .tooltip(ctx.text("zone-up-desc")).onClick(a -> h.change(a, List.of("up", word), zone)))
                            .cell(Ui.button("zone-remove-" + n).label(ctx.text("zone-remove")).icon(Ui.item(Material.BARRIER)).danger()
                                    .confirm(ctx.text("zone-remove"), ctx.text("zone-remove-confirm", "zone", place)).onClick(a -> h.change(a, List.of("remove", word), zone)));
                }).empty(ctx.text("zone-empty"));
        return Ui.col().gap(6).children(table, Ui.row().gap(4).wrap().children(
                Ui.button("zone-new-area").label(ctx.text("zone-new-area")).icon(Ui.item(Material.MAP)).tooltip(ctx.text("zone-new-area-desc")).onClick(a -> h.edit(a, ZoneForm.fresh("area"))),
                Ui.button("zone-new-around").label(ctx.text("zone-new-around")).icon(Ui.item(Material.HEART_OF_THE_SEA)).tooltip(ctx.text("zone-new-around-desc")).onClick(a -> h.edit(a, ZoneForm.fresh("around"))),
                Ui.button("zone-new-mix").label(ctx.text("zone-new-mix")).icon(Ui.item(Material.SUSPICIOUS_STEW)).tooltip(ctx.text("zone-new-mix-desc")).onClick(a -> h.edit(a, ZoneForm.fresh("mix")))));
    }

    /** The form for the zone of a direction: the one that is there, or a new one. */
    static ZoneForm side(ZoneSet zones, Zone.Side side) {
        for (int i = 0; i < zones.zones().size(); i++) if (zones.zones().get(i).side() == side) return ZoneForm.of(i + 1, zones.zones().get(i));
        return ZoneForm.fresh(side.word());
    }

    /** What a direction has: its generator, and that it is off. */
    static List<String> sideLines(ZoneView v, Zone.Side side, ZoneView.Text text) {
        Zone zone = v.zones().side(side);
        if (zone == null) return List.of(text.of("zone-unset"));
        List<String> lines = new ArrayList<>(List.of(v.generator(zone, text)));
        if (!zone.on()) lines.add(text.of("zone-off"));
        return lines;
    }

    private static Ui.Box compass(PanelContext ctx, ZoneView v, Handlers h) {
        Ui.Grid grid = Ui.grid(3).gap(4);
        Zone.Side[] cells = {null, Zone.Side.NORTH, null, Zone.Side.WEST, null, Zone.Side.EAST, null, Zone.Side.SOUTH, null};
        for (int i = 0; i < cells.length; i++) {
            Zone.Side side = cells[i];
            if (side != null) {
                Zone zone = v.zones().side(side);
                Ui.Button button = Ui.button("zone-side-" + side.word()).label(ctx.text(zone == null ? "zone-set" : "zone-edit"))
                        .icon(Ui.item(zone == null ? Material.GRASS_BLOCK : zone.on() ? Material.COMPASS : Material.GRAY_DYE)).onClick(a -> h.edit(a, side(v.zones(), side)));
                Ui.Box cell = Ui.col().gap(2).child(Ui.heading(zone == null ? ctx.text("zone-" + side.word()) : ZoneView.place(zone, ctx::text)).level(3));
                for (String line : sideLines(v, side, ctx::text)) cell.child(Ui.text(line));
                grid.child(cell.child(zone != null && zone.on() ? button.primary() : button));
            } else if (i == 4) grid.child(Ui.text(ctx.text("zone-middle", "x", v.zones().centerX(), "z", v.zones().centerZ())).id("zone-middle"));
            else grid.child(Ui.spacer(1));
        }
        return Ui.col().gap(6).children(Ui.text(ctx.text("zone-compass-desc")).id("zone-compass-desc"), grid, Ui.text(ctx.text("zone-corner-desc")).id("zone-corner-desc"));
    }

    private static Ui.Section edge(PanelContext ctx, ZoneView v, Handlers h) {
        ZoneSet z = v.zones();
        Ui.Select pass = Ui.select("zone-pass", ctx.text("zone-pass")).option("0", ctx.text("zone-pass-none"));
        for (int blocks : new java.util.TreeSet<>(List.of(256, 384, 1000, Math.max(ZoneSet.MIN_PASS, z.passEvery())))) pass.option(Integer.toString(blocks), ctx.text("zone-pass-every", "blocks", blocks));
        return Ui.section(ctx.text("zone-tab-edge")).list()
                .child(Ui.number("zone-width", ctx.text("zone-width")).range(ZoneSet.MIN_WIDTH, ZoneSet.MAX_WIDTH, 1).value(z.width()).decimals(0).tooltip(ctx.text("zone-width-desc"))
                        .onChange((a, n) -> h.change(a, List.of("width", Long.toString(Math.round(n))), null)))
                .child(Ui.select("zone-style", ctx.text("zone-style")).option("rocks", ctx.text("zone-style-rocks")).option("sea", ctx.text("zone-style-sea"))
                        .value(z.style().name().toLowerCase(Locale.ROOT)).tooltip(ctx.text("zone-style-desc")).onChange((a, s) -> h.change(a, List.of("style", s), null)))
                .child(pass.value(Integer.toString(z.passEvery())).tooltip(ctx.text("zone-pass-desc")).onChange((a, s) -> h.change(a, List.of("pass", s), null)))
                .child(Ui.input("zone-center", ctx.text("zone-center")).value(z.centerX() + " " + z.centerZ()).maxLength(24).submitOnEnter().tooltip(ctx.text("zone-center-desc"))
                        .onChange((a, s) -> h.change(a, center(s), null)));
    }

    static List<String> center(String typed) {
        List<String> words = new ArrayList<>(List.of("center"));
        for (String word : typed.strip().split("[\\s,;]+")) if (!word.isEmpty()) words.add(word);
        return words;
    }

    static String formTitle(ZoneForm form, ZoneView.Text text) {
        return form.area() ? text.of("zone-area") : form.around() ? text.of("zone-around") : text.of("zone-" + form.kind());
    }

    private static Ui.Box form(PanelContext ctx, ZoneView v, ZoneForm f, Handlers h) {
        Ui.Select source = Ui.select("source", ctx.text("zone-col-generator")).option("vanilla", ctx.text("zone-vanilla"));
        boolean known = f.source().equals("vanilla");
        for (AdminPages.Choice c : v.generators()) { source.option(c.value(), c.label()); known |= c.value().equals(f.source()); }
        if (!known) source.option(f.source(), f.source());
        if (v.generators().size() > 8) source.searchable();
        Ui.Form form = Ui.form("zone-form", ctx.text("zone-save"));
        // two fields next to each other, so "Save" is visible without scrolling
        Ui.Grid fields = Ui.grid(2).gap(6);
        if (f.area()) fields.child(Ui.input("x1", ctx.text("zone-x-from")).value(f.x1()).maxLength(12)).child(Ui.input("x2", ctx.text("zone-x-to")).value(f.x2()).maxLength(12))
                .child(Ui.input("z1", ctx.text("zone-z-from")).value(f.z1()).maxLength(12)).child(Ui.input("z2", ctx.text("zone-z-to")).value(f.z2()).maxLength(12));
        else fields.child(Ui.input("x1", ctx.text(f.mix() ? "zone-mix-size" : "zone-distance")).value(f.x1()).maxLength(12));
        if (f.around() || f.mix()) fields.child(Ui.input("x2", ctx.text(f.mix() ? "zone-mix-percent" : "zone-distance-to")).value(f.x2()).maxLength(12));
        form.child(fields.child(source.value(f.source())).child(Ui.input("id", ctx.text("zone-id")).value(f.id()).maxLength(128))).onSubmit(h::save);
        Ui.Box box = Ui.col().gap(6).child(Ui.heading(formTitle(f, ctx::text)).level(2));
        if (f.area()) box.child(Ui.text(ctx.text("zone-limits-desc")).id("zone-limits-desc"));
        if (f.mix()) box.child(Ui.text(ctx.text("zone-mix-desc")).id("zone-mix-desc"));
        box.child(form).child(Ui.text(ctx.text("zone-id-desc")).id("zone-id-hint"));
        if (f.number() > 0) box.child(Ui.button("zone-form-remove").label(ctx.text("zone-remove")).icon(Ui.item(Material.BARRIER)).danger()
                .confirm(ctx.text("zone-remove"), ctx.text("zone-remove-confirm", "zone", formTitle(f, ctx::text))).onClick(a -> h.change(a, List.of("remove", Integer.toString(f.number())), f.seen())));
        return box;
    }
}
