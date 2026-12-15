package at.esoren.vystormworlds;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * A player got the state of an inventory group because they entered it (1.26.0). Fired on the server thread after the
 * state was applied. {@link #firstVisit()}: the player had nothing saved in this group and starts fresh.
 */
public final class GroupLoadEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String profile;
    private final boolean firstVisit;

    GroupLoadEvent(Player player, String profile, boolean firstVisit) {
        this.player = player;
        this.profile = profile;
        this.firstVisit = firstVisit;
    }

    public Player getPlayer() { return player; }

    /** The inventory group. */
    public String group() { return PlayerRules.baseGroup(profile); }

    /** The group with its game mode profile, if any ({@code group@creative}). */
    public String profile() { return profile; }

    public boolean firstVisit() { return firstVisit; }

    @Override public HandlerList getHandlers() { return HANDLERS; }

    public static HandlerList getHandlerList() { return HANDLERS; }
}
