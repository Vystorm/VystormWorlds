package at.esoren.vystormworlds;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Tracks progress bar subscriptions and renders progress to players. Server thread only. */
final class PregenProgress {
    /** players who asked for the boss bar ({@code /worlds pregen bar on}) and those who turned it off */
    private final Set<UUID> barOn = new LinkedHashSet<>(), barOff = new HashSet<>();
    private BossBar bossBar;

    private final FullMode plugin;

    PregenProgress(FullMode plugin) { this.plugin = plugin; }

    boolean visible() { return bossBar != null; }

    void clear() {
        if (bossBar != null) bossBar.removeAll();
    }

    private boolean bossBarOn() { return plugin.owner().getConfig().getBoolean("pregen.bossbar", true); }

    void bar(CommandSender sender, String what) {
        if (!(sender instanceof Player p)) { send(sender, "player-only"); return; }
        boolean on = switch (what.toLowerCase(Locale.ROOT)) {
            case "on", "true", "show" -> true;
            case "off", "false", "hide" -> false;
            default -> !barOn.contains(p.getUniqueId());
        };
        if (on) { barOn.add(p.getUniqueId()); barOff.remove(p.getUniqueId()); }
        else { barOn.remove(p.getUniqueId()); barOff.add(p.getUniqueId()); if (bossBar != null) bossBar.removePlayer(p); }
        send(sender, on ? "pregen-bar-on" : "pregen-bar-off");
    }

    Player starter(PregenJob job) {
        try { return Bukkit.getPlayer(UUID.fromString(job.starter)); }
        catch (IllegalArgumentException console) { return null; }
    }

    /** progress: a boss bar for the starter and admins who asked for it (or the action bar when the boss bar is off) */
    void show(PregenJob job, PregenGovernor.Decision decision) {
        Player starter = starter(job);
        String text = plugin.lang().plain(Bukkit.getConsoleSender(), "pregen-bar-text", "world", job.world, "done", job.done, "total", job.total(),
                "percent", WorldPregen.fmt(job.percent()), "rate", WorldPregen.fmt(job.rate()), "eta", PregenJob.duration(job.etaSeconds()))
                + (decision.pause() ? " · " + plugin.lang().plain(Bukkit.getConsoleSender(), "pregen-why-" + decision.reason()) : "");
        if (!bossBarOn()) {
            if (bossBar != null) bossBar.removeAll();
            if (starter != null && starter.isOnline())
                plugin.core().compat().platform().sendActionBar(starter, plugin.lang().component(starter, "pregen-bar", "world", job.world, "done", job.done, "total", job.total(),
                        "percent", WorldPregen.fmt(job.percent()), "rate", WorldPregen.fmt(job.rate()), "eta", PregenJob.duration(job.etaSeconds())));
            return;
        }
        try {
            if (bossBar == null) bossBar = Bukkit.createBossBar(text, BarColor.GREEN, BarStyle.SEGMENTED_10);
            bossBar.setTitle(text);
            bossBar.setColor(decision.pause() ? BarColor.YELLOW : BarColor.GREEN);
            bossBar.setProgress(Math.max(0, Math.min(1, job.percent() / 100)));
            Set<Player> want = new HashSet<>();
            if (starter != null && starter.isOnline() && !barOff.contains(starter.getUniqueId())) want.add(starter);
            for (UUID id : barOn) {
                Player p = Bukkit.getPlayer(id);
                if (p != null && p.hasPermission(WorldsCommand.ADMIN_NODE)) want.add(p);
            }
            for (Player p : new ArrayList<>(bossBar.getPlayers())) if (!want.contains(p)) bossBar.removePlayer(p);
            for (Player p : want) if (!bossBar.getPlayers().contains(p)) bossBar.addPlayer(p);
        } catch (RuntimeException | LinkageError noBar) {
            if (starter != null) plugin.core().compat().platform().sendActionBar(starter, net.kyori.adventure.text.Component.text(text));
        }
    }

    private void send(CommandSender s, String key, Object... args) { plugin.lang().send(s, key, args); }
}
