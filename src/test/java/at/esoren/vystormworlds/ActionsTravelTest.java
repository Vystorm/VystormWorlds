package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class ActionsTravelTest {
    @Test void changedQuoteAsksAgainAndStableQuoteStartsOneLandingSearch() {
        var plugin = TestCore.worlds();
        when(plugin.money()).thenReturn(mock(Money.class));
        when(plugin.dialogs()).thenReturn(mock(Vystorm.vystorm_core.compat.dialog.DialogInterface.class));
        when(plugin.lang()).thenReturn(mock(Vystorm.vystorm_core.lang.Lang.class));
        when(plugin.rules()).thenReturn(mock(PlayerRules.class));
        when(plugin.registry()).thenReturn(mock(WorldRegistry.class));
        when(plugin.teleports()).thenReturn(mock(Teleports.class));
        var player = mock(Player.class);
        var world = mock(World.class);
        var target = new WorldSettings("farm");
        target.price = 5;
        when(plugin.registry().get("farm")).thenReturn(target);
        when(plugin.rules().access(player, target, world)).thenReturn(Access.Result.PAY);
        List<Runnable> confirmations = new ArrayList<>();
        var dialogs = plugin.dialogs();
        var owner = plugin.owner();
        doAnswer(call -> { confirmations.add(call.getArgument(4)); return null; })
                .when(dialogs).confirm(eq(owner), eq(player), any(), any(), any(), any(), any());
        try (var worlds = mockStatic(WorldManager.class)) {
            worlds.when(() -> WorldManager.loaded("farm")).thenReturn(world);
            worlds.when(() -> WorldManager.ensureLoaded(any(), eq("farm"))).thenReturn(world);
            new Actions(plugin).travel(player, target, true);
            assertEquals(1, confirmations.size());
            target.price = 10;
            confirmations.getFirst().run();
            assertEquals(2, confirmations.size());
            verifyNoInteractions(plugin.teleports());
            confirmations.getLast().run();
            assertEquals(2, confirmations.size());
            verify(plugin.teleports()).land(eq(player), any(), any());
        }
    }
}
