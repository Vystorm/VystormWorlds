package at.esoren.vystormworlds;

import at.esoren.vystormworlds.zones.ZoneGenerator;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Builds the pregeneration dialog and dispatches its buttons. Server thread only. */
final class PregenMenu {
    private final FullMode plugin;
    private final WorldPregen runtime;

    PregenMenu(FullMode plugin, WorldPregen runtime) {
        this.plugin = plugin;
        this.runtime = runtime;
    }

    /** Radii the menu offers, in blocks. */
    static final int[] MENU_RADII = {1000, 2000, 5000};

    /** The pregeneration dialog of a world: start with a radius (chunk count shown; big ones ask again), or the running job. */
    void menu(Player player, String name) {
        player.closeInventory();
        World world = PregenCommand.world(name);
        if (world == null) { send(player, "pregen-not-loaded", "world", name); return; }
        List<Vystorm.vystorm_core.compat.dialog.DialogButton> buttons = new ArrayList<>();
        PregenJob job = runtime.job(world.getName());
        String body;
        String capText = runtime.cap().perSecond() > 0 ? WorldPregen.fmt(runtime.cap().perSecond()) : "-";
        if (job == null) {
            Location spawn = world.getSpawnLocation();
            for (int radius : MENU_RADII) {
                long chunks = PregenPlan.ofBlocks(spawn.getX(), spawn.getZ(), radius, PregenPlan.Shape.SQUARE).chunks();
                buttons.add(button(player, "pregen-button-start", new String[] {"pregen", world.getName(), Integer.toString(radius)}, "radius", radius, "chunks", chunks));
            }
            if (world.getGenerator() instanceof ZoneGenerator)
                buttons.add(button(player, "pregen-button-edges", new String[] {"pregen", world.getName(), "3000", "zones", "64", "confirm"}));
            body = plugin.lang().plain(player, "pregen-menu-body", "world", world.getName());
        } else {
            body = plugin.lang().plain(player, "pregen-menu-running", "world", job.world, "done", job.done, "total", job.total(),
                    "percent", WorldPregen.fmt(job.percent()), "eta", PregenJob.duration(job.etaSeconds()));
            buttons.add(button(player, job.paused ? "pregen-button-continue" : "pregen-button-pause", new String[] {"pregen", job.world, job.paused ? "continue" : "pause"}));
            buttons.add(button(player, "pregen-button-cancel", new String[] {"pregen", job.world, "cancel"}));
        }
        String state = runtime.jobs().isEmpty() ? plugin.lang().plain(player, "pregen-state-idle") : runtime.stateText(player);
        body += "\n" + plugin.lang().plain(player, runtime.cap().perSecond() > 0 ? "pregen-menu-governor" : "pregen-menu-governor-free",
                "state", state, "cap", capText, "jobs", runtime.jobs().size());
        buttons.add(button(player, "pregen-button-bar", new String[] {"pregen", "bar"}));
        buttons.add(button(player, "pregen-button-status", new String[] {"pregen", world.getName(), "status"}));
        buttons.add(button(player, "pregen-button-history", new String[] {"pregen", "history"}));
        plugin.dialogs().open(plugin.owner(), player, new Vystorm.vystorm_core.compat.dialog.DialogRequest(plugin.lang().component(player, "pregen-menu-title", "world", world.getName()),
                List.of(Vystorm.vystorm_core.compat.dialog.DialogBody.plainMessage(net.kyori.adventure.text.Component.text(body))), List.of(), buttons,
                p -> p.hasPermission(WorldsCommand.ADMIN_NODE), () -> {}));
    }

    private Vystorm.vystorm_core.compat.dialog.DialogButton button(Player player, String key, String[] args, Object... values) {
        return new Vystorm.vystorm_core.compat.dialog.DialogButton(plugin.lang().component(player, key, values), plugin.lang().component(player, key + "-desc", values),
                (p, response) -> plugin.tasks().later(1L, () -> { if (p.isOnline() && p.hasPermission(WorldsCommand.ADMIN_NODE)) runtime.command(p, "worlds", args); }));
    }

    private void send(CommandSender s, String key, Object... args) { plugin.lang().send(s, key, args); }
}
