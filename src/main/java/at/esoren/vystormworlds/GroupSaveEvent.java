package at.esoren.vystormworlds;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * A player's state of an inventory group was saved because they left the group (1.26.0). Fired on the server thread
 * after the file was written. With game mode profiles ({@code groups.game-mode-profiles}) the profile is part of the
 * name: {@code survival_group@creative}; {@link #group()} is always the plain group.
 */
public final class GroupSaveEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String profile;

    GroupSaveEvent(Player player, String profile) {
        this.player = player;
        this.profile = profile;
    }

    public Player getPlayer() { return player; }

    /** The inventory group. */
    public String group() { return PlayerRules.baseGroup(profile); }

    /** The group with its game mode profile, if any ({@code group@creative}). */
    public String profile() { return profile; }

    @Override public HandlerList getHandlers() { return HANDLERS; }

    public static HandlerList getHandlerList() { return HANDLERS; }
}
