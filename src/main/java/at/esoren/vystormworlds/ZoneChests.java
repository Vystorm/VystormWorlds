package at.esoren.vystormworlds;

import Vystorm.vystorm_core.compat.dialog.DialogButton;
import Vystorm.vystorm_core.compat.dialog.DialogInput;
import Vystorm.vystorm_core.compat.dialog.DialogRequest;
import Vystorm.vystorm_core.panel.Result;
import at.esoren.vystormworlds.zones.Zone;
import at.esoren.vystormworlds.zones.ZoneSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Chest version of {@link ZonePages}: compass on the left, the other zones on the right, the look of the edges below. */
final class ZoneChests {
    private static final int[] LIST = {14, 15, 16, 17, 23, 24, 25, 26, 32, 33, 34, 35};
    private final FullMode plugin;
    private final Menus menus;
    private final WorldMenu menu;
    private final PageChests pages;

    ZoneChests(FullMode plugin, Menus menus, WorldMenu menu, PageChests pages) {
        this.plugin = plugin;
        this.menus = menus;
        this.menu = menu;
        this.pages = pages;
    }

    private ZoneView.Text text(Player player) { return (key, values) -> plugin.lang().plain(player, key, values); }

    void open(Player player, String world) { open(player, world, 0); }

    private void open(Player player, String world, int requested) {
        Result refused = menu.refuse(player, "zones");
        if (refused != null) { pages.say(player, refused); return; }
        ZoneView v = menu.zones(player, world);
        if (v == null) { menus.adminChest(player, 0); return; }
        ZoneView.Text t = text(player);
        Menus.Menu chest = pages.chest(player, "zone-title", "world", v.world());
        chest.put(4, pages.stack(v.waiting() ? Material.CLOCK : Material.FILLED_MAP, t.of("zone-subtitle"), wrap(v.notes(t)), false), null);
        chest.put(45, menus.item(player, Material.ARROW, "page-back", null), (p, c) -> menus.world(p, v.world()));
        if (v.refused().isEmpty() || !v.zones().isEmpty()) {
            side(chest, player, v, 11, Zone.Side.NORTH);
            side(chest, player, v, 19, Zone.Side.WEST);
            side(chest, player, v, 21, Zone.Side.EAST);
            side(chest, player, v, 29, Zone.Side.SOUTH);
            ZoneSet z = v.zones();
            chest.put(20, pages.stack(Material.LODESTONE, t.of("zone-center"), List.of(z.centerX() + " " + z.centerZ(), t.of("zone-center-desc"), t.of("page-click-type")), false), (p, c) -> {
                p.closeInventory();
                plugin.dialogs().prompt(plugin.owner(), p, t.of("zone-center"), t.of("zone-center-desc"), z.centerX() + " " + z.centerZ(),
                        typed -> change(p, v.world(), ZonePages.center(typed), null), () -> open(p, v.world()), q -> menu.may(q, "zones"));
            });
            List<Integer> numbers = new ArrayList<>(); // directions have their place on the compass
            for (int i = 0; i < z.zones().size(); i++) if (z.zones().get(i).side() == null) numbers.add(i + 1);
            int last = Math.max(0, (numbers.size() - 1) / LIST.length), page = Math.clamp(requested, 0, last);
            for (int i = 0; i < LIST.length && page * LIST.length + i < numbers.size(); i++) {
                int n = numbers.get(page * LIST.length + i);
                Zone zone = z.zones().get(n - 1);
                chest.put(LIST[i], pages.stack(zone.on() ? Material.FILLED_MAP : Material.GRAY_DYE, n + ". " + ZoneView.place(zone, t), List.of(v.generator(zone, t),
                        t.of(zone.on() ? "zone-on" : "zone-off"), t.of("zone-click-open")), false), (p, c) -> zone(p, v.world(), n, zone));
            }
            if (page > 0) chest.put(43, menus.item(player, Material.ARROW, "page-previous", null), (p, c) -> open(p, v.world(), page - 1));
            if (page < last) chest.put(44, menus.item(player, Material.ARROW, "page-next", null), (p, c) -> open(p, v.world(), page + 1));
            chest.put(41, pages.stack(Material.PAPER, t.of("zone-new-area"), List.of(t.of("zone-new-area-desc"), t.of("page-click-type")), false), (p, c) -> limits(p, v.world(), ZoneForm.fresh("area")));
            chest.put(42, pages.stack(Material.HEART_OF_THE_SEA, t.of("zone-new-around"), List.of(t.of("zone-new-around-desc"), t.of("page-click-type")), false), (p, c) -> limits(p, v.world(), ZoneForm.fresh("around")));
            chest.put(40, pages.stack(Material.SUSPICIOUS_STEW, t.of("zone-new-mix"), wrap(List.of(t.of("zone-new-mix-desc"), t.of("page-click-type"))), false), (p, c) -> limits(p, v.world(), ZoneForm.fresh("mix")));
            String style = z.style().name().toLowerCase(java.util.Locale.ROOT);
            cycle(chest, player, v, 47, Material.OAK_FENCE, "width", "zone-width", "zone-width-desc", Integer.toString(z.width()), Integer.toString(z.width()), List.of("64", "96", "128", "160", "224"));
            cycle(chest, player, v, 48, Material.COBBLESTONE, "style", "zone-style", "zone-style-desc", style, t.of("zone-style-" + style), List.of("rocks", "sea"));
            cycle(chest, player, v, 49, Material.STONE_BRICK_STAIRS, "pass", "zone-pass", "zone-pass-desc", Integer.toString(z.passEvery()),
                    z.passEvery() == 0 ? t.of("zone-pass-none") : t.of("zone-pass-every", "blocks", z.passEvery()), List.of("0", "256", "384", "1000"));
        }
        if (v.waiting()) chest.put(53, pages.stack(Material.LIME_DYE, t.of("zone-reload"), List.of(t.of("zone-reload-confirm", "world", v.world(), "players", v.players()), t.of("page-click-confirm")), true),
                (p, c) -> pages.confirm(p, t.of("zone-reload"), t.of("zone-reload-confirm", "world", v.world(), "players", v.players()),
                        () -> { pages.say(p, menu.reloadZones(p, v.world())); open(p, v.world()); }, () -> open(p, v.world())));
        player.openInventory(chest.inventory);
    }

    /** Item texts do not break lines themselves. */
    static List<String> wrap(List<String> lines) {
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            StringBuilder now = new StringBuilder();
            for (String word : line.split(" ")) {
                if (now.length() > 0 && now.length() + word.length() > 46) { out.add(now.toString()); now.setLength(0); }
                if (now.length() > 0) now.append(' ');
                now.append(word);
            }
            out.add(now.toString());
        }
        return out;
    }

    private void side(Menus.Menu chest, Player player, ZoneView v, int slot, Zone.Side side) {
        ZoneView.Text t = text(player);
        Zone zone = v.zones().side(side);
        List<String> lore = new ArrayList<>(ZonePages.sideLines(v, side, t));
        lore.add(t.of("zone-click-open"));
        chest.put(slot, pages.stack(zone == null ? Material.GRASS_BLOCK : zone.on() ? Material.COMPASS : Material.GRAY_DYE, zone == null ? t.of("zone-" + side.word()) : ZoneView.place(zone, t), lore, zone != null && zone.on()), (p, c) -> {
            ZoneForm form = ZonePages.side(v.zones(), side);
            if (form.number() == 0) limits(p, v.world(), form);
            else zone(p, v.world(), form.number(), zone);
        });
    }

    private void cycle(Menus.Menu chest, Player player, ZoneView v, int slot, Material material, String op, String label, String description, String now, String shown, List<String> options) {
        ZoneView.Text t = text(player);
        chest.put(slot, pages.stack(material, t.of(label), List.of(t.of("page-now", "value", shown), t.of(description), t.of("page-click-cycle")), false), (p, c) ->
                change(p, v.world(), List.of(op, options.get(Math.floorMod(options.indexOf(now) + (c.isRightClick() ? -1 : 1), options.size()))), null));
    }

    /** One zone: where, what, on or off, order, remove. The zone must still be the one the player saw. */
    private void zone(Player player, String world, int number, Zone seen) {
        ZoneView v = menu.zones(player, world);
        if (v == null) { menus.adminChest(player, 0); return; }
        if (v.zones().zones().size() < number || !v.zones().zones().get(number - 1).equals(seen)) { open(player, world); return; }
        ZoneView.Text t = text(player);
        Menus.Menu chest = pages.chest(player, "zone-title", "world", world);
        ZoneForm form = ZoneForm.of(number, seen);
        String place = ZoneView.place(seen, t), n = Integer.toString(number);
        chest.put(4, pages.stack(Material.FILLED_MAP, number + ". " + place, List.of(v.generator(seen, t)), false), null);
        chest.put(19, pages.stack(Material.WRITABLE_BOOK, t.of("zone-limits"), List.of(place, t.of("page-click-type")), false), (p, c) -> limits(p, world, form));
        chest.put(20, pages.stack(Material.GRASS_BLOCK, t.of("zone-col-generator"), List.of(v.generator(seen, t), t.of("zone-click-open")), false), (p, c) -> generator(p, world, form, 0));
        chest.put(22, pages.stack(seen.on() ? Material.LIME_DYE : Material.GRAY_DYE, t.of(seen.on() ? "zone-on" : "zone-off"), List.of(t.of("zone-on-desc"), t.of("page-click-switch")), false),
                (p, c) -> change(p, world, List.of(seen.on() ? "off" : "on", n), seen));
        if (number > 1) chest.put(23, pages.stack(Material.SPECTRAL_ARROW, t.of("zone-up"), List.of(t.of("zone-up-desc")), false), (p, c) -> change(p, world, List.of("up", n), seen));
        chest.put(25, pages.stack(Material.BARRIER, t.of("zone-remove"), List.of(t.of("zone-remove-confirm", "zone", place), t.of("page-click-confirm")), false),
                (p, c) -> pages.confirm(p, t.of("zone-remove"), t.of("zone-remove-confirm", "zone", place), () -> change(p, world, List.of("remove", n), seen), () -> open(p, world)));
        chest.put(45, menus.item(player, Material.ARROW, "page-back", null), (p, c) -> open(p, world));
        player.openInventory(chest.inventory);
    }

    private void save(Player player, String world, ZoneForm form) {
        String problem = form.problem();
        if (problem == null) { change(player, world, form.words(), form.seen()); return; }
        pages.say(player, Result.error(plugin.lang().plain(player, problem)));
        open(player, world);
    }

    private void change(Player player, String world, List<String> words, Zone seen) {
        pages.say(player, menu.changeZones(player, world, words, seen));
        if (player.isOnline()) open(player, world);
    }

    /** Asks for the place; a new zone goes on to its generator. */
    private void limits(Player player, String world, ZoneForm form) {
        player.closeInventory();
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("x1", form.area() ? "zone-x-from" : form.mix() ? "zone-mix-size" : "zone-distance");
        if (form.area() || form.around() || form.mix()) fields.put("x2", form.area() ? "zone-x-to" : form.mix() ? "zone-mix-percent" : "zone-distance-to");
        if (form.area()) { fields.put("z1", "zone-z-from"); fields.put("z2", "zone-z-to"); }
        Map<String, String> now = Map.of("x1", form.x1(), "x2", form.x2(), "z1", form.z1(), "z2", form.z2());
        List<DialogInput> inputs = new ArrayList<>();
        fields.forEach((id, key) -> inputs.add(DialogInput.text(id, plugin.lang().component(player, key)).initial(now.get(id)).maxLength(12).build()));
        DialogButton submit = new DialogButton(plugin.lang().component(player, form.number() == 0 ? "zone-next" : "zone-save"), (p, response) -> {
            Map<String, String> typed = new HashMap<>();
            for (String id : fields.keySet()) { String value = response.getText(id); typed.put(id, value == null ? "" : value); }
            ZoneForm filled = form.with(typed);
            if (filled.number() == 0 && filled.problem() == null) generator(p, world, filled, 0);
            else save(p, world, filled);
        });
        plugin.dialogs().open(plugin.owner(), player, new DialogRequest(plugin.lang().component(player, "zone-limits-title", "zone", ZonePages.formTitle(form, text(player))),
                List.of(), inputs, List.of(submit), p -> menu.may(p, "zones"), () -> open(player, world)));
    }

    private void generator(Player player, String world, ZoneForm form, int page) {
        ZoneView v = menu.zones(player, world);
        if (v == null) { menus.adminChest(player, 0); return; }
        ZoneView.Text t = text(player);
        Menus.Menu chest = pages.chest(player, "zone-choose-generator");
        List<AdminPages.Choice> choices = new ArrayList<>(List.of(new AdminPages.Choice("vanilla", t.of("zone-vanilla"))));
        choices.addAll(v.generators());
        int slot = 0, shown = PageChests.listPage(page, choices.size());
        for (AdminPages.Choice choice : PageChests.pageEntries(choices, shown)) {
            boolean same = choice.value().equals(form.source());
            ZoneForm chosen = form.with(Map.of("source", choice.value(), "id", same ? form.id() : ""));
            List<String> lore = chosen.takesId() ? List.of(choice.value(), t.of("zone-id-desc"), t.of("page-click-type")) : List.of(choice.value());
            chest.put(slot++, pages.stack(choice.value().equals("vanilla") ? Material.GRASS_BLOCK : Material.FILLED_MAP, choice.label(), lore, same), (p, c) -> {
                if (!chosen.takesId()) { save(p, world, chosen); return; }
                p.closeInventory();
                plugin.dialogs().prompt(plugin.owner(), p, t.of("zone-id"), t.of("zone-id-question"), chosen.id().isEmpty() ? "-" : chosen.id(),
                        typed -> save(p, world, chosen.with(Map.of("id", typed == null || typed.strip().equals("-") ? "" : typed.strip()))), () -> open(p, world), q -> menu.may(q, "zones"));
            });
        }
        if (shown > 0) chest.put(48, menus.item(player, Material.ARROW, "page-previous", null), (p, c) -> generator(p, world, form, shown - 1));
        if (shown < PageChests.listPage(Integer.MAX_VALUE, choices.size())) chest.put(50, menus.item(player, Material.ARROW, "page-next", null), (p, c) -> generator(p, world, form, shown + 1));
        chest.put(45, menus.item(player, Material.ARROW, "page-back", null), (p, c) -> open(p, world));
        player.openInventory(chest.inventory);
    }
}
