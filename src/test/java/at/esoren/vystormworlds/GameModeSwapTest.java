package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 1.26.1: with game mode profiles the swap happens in the game mode change event, not a tick later. Found by the
 * release proof suite (tier 2, BlockIntegrations sorter row, 26.3): "gamemode survival" and right after it an item
 * given to the player; the swap a tick later saved that item into the creative profile and the survival inventory came
 * back empty.
 */
class GameModeSwapTest {
    private final FullMode plugin = TestCore.worlds();
    private final Player player = mock(Player.class);
    private final World world = mock(World.class);
    private final YamlConfiguration config = new YamlConfiguration();
    private final GroupSwitcher switcher = mock(GroupSwitcher.class);
    private final Sched sched = mock(Sched.class);
    private final List<String> targets = new ArrayList<>();

    @BeforeEach
    void setup() {
        when(plugin.owner().getName()).thenReturn("VystormWorlds");
        if (!Boolean.getBoolean("paper1206")) when(plugin.owner().namespace()).thenReturn("vystormworlds");
        when(plugin.owner().getConfig()).thenReturn(config);
        config.set("groups.enabled", true);
        config.set("groups.game-mode-profiles", true);
        when(plugin.registry()).thenReturn(mock(WorldRegistry.class));
        when(plugin.defaultGroup()).thenReturn("main");
        when(plugin.core()).thenReturn(TestCore.api());
        when(plugin.switcher()).thenReturn(switcher);
        when(plugin.sched()).thenReturn(sched); // the tick-later task is captured, not run
        when(switcher.switchTo(any(), anyString(), any(), anyLong())).thenAnswer(call -> {
            targets.add(call.getArgument(1));
            return new GroupSwitcher.Result(GroupSwitcher.Outcome.SAME, call.getArgument(1), call.getArgument(1), false, null);
        });
        when(player.isOnline()).thenReturn(true);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenAnswer(i -> new Location(world, 0, 64, 0));
        when(player.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
        when(player.getGameMode()).thenReturn(GameMode.CREATIVE); // the event fires before the mode changes
    }

    private PlayerGameModeChangeEvent change(GameMode to) {
        PlayerGameModeChangeEvent event = mock(PlayerGameModeChangeEvent.class);
        when(event.getPlayer()).thenReturn(player);
        when(event.getNewGameMode()).thenReturn(to);
        return event;
    }

    @Test
    void theSwapToTheNewModesProfileHappensInTheEvent() {
        new PlayerRules(plugin).gameModeChanged(change(GameMode.SURVIVAL));
        assertEquals(List.of("main"), targets, "survival state of the group, swapped before anything can give items");
        verify(sched).entityLater(any(), anyLong(), any(Runnable.class)); // flight and the safety net still a tick later
    }

    @Test
    void creativeGetsItsOwnProfileAtOnce() {
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        new PlayerRules(plugin).gameModeChanged(change(GameMode.CREATIVE));
        assertEquals(List.of("main@creative"), targets);
    }

    @Test
    void withoutProfilesNothingIsSwappedForAModeChange() {
        config.set("groups.game-mode-profiles", false);
        new PlayerRules(plugin).gameModeChanged(change(GameMode.SURVIVAL));
        assertTrue(targets.isEmpty());
        verify(switcher, never()).switchTo(any(), anyString(), any(), anyLong());
    }
}
