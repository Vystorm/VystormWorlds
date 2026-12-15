package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** 1.26.0: which worlds idle-unload leaves alone. */
class IdleWorldsTest {
    @Test
    void anOrdinaryEmptyWorldMayUnload() {
        assertFalse(IdleWorlds.keep(new WorldSettings("farm"), false, false, false, false, false));
    }

    @Test
    void theseStayLoaded() {
        WorldSettings w = new WorldSettings("farm");
        assertTrue(IdleWorlds.keep(null, false, false, false, false, false), "unmanaged worlds");
        assertTrue(IdleWorlds.keep(w, true, false, false, false, false), "main world");
        assertTrue(IdleWorlds.keep(w, false, true, false, false, false), "server world");
        assertTrue(IdleWorlds.keep(w, false, false, true, false, false), "running pregeneration");
        assertTrue(IdleWorlds.keep(w, false, false, false, true, false), "respawn world of another world");
        assertTrue(IdleWorlds.keep(w, false, false, false, false, true), "template in edit mode");
        WorldSettings kept = new WorldSettings("lobby");
        kept.keepSpawnLoaded = true;
        assertTrue(IdleWorlds.keep(kept, false, false, false, false, false), "keep-spawn-loaded");
        WorldSettings instance = new WorldSettings("arena_1");
        instance.temporary = true;
        assertTrue(IdleWorlds.keep(instance, false, false, false, false, false), "instances look after themselves");
    }

    @Test
    void onByDefault() {
        assertTrue(Features.SWITCHES.contains(Features.IDLE_UNLOAD));
        YamlConfiguration empty = new YamlConfiguration();
        assertTrue(Features.on(empty, Features.IDLE_UNLOAD));
    }

    @Test
    void worldsWithChunksHeldLoadedStay() {
        org.bukkit.World plain = org.mockito.Mockito.mock(org.bukkit.World.class);
        org.mockito.Mockito.when(plain.getForceLoadedChunks()).thenReturn(java.util.List.of());
        org.mockito.Mockito.when(plain.getPluginChunkTickets()).thenReturn(java.util.Map.of());
        assertFalse(IdleWorlds.heldLoaded(plain, null));
        org.bukkit.World forced = org.mockito.Mockito.mock(org.bukkit.World.class);
        org.mockito.Mockito.when(forced.getForceLoadedChunks()).thenReturn(java.util.List.of(org.mockito.Mockito.mock(org.bukkit.Chunk.class)));
        assertTrue(IdleWorlds.heldLoaded(forced, null), "forceload, e.g. a Virtual Worlds farm host");
        org.bukkit.World ticket = org.mockito.Mockito.mock(org.bukkit.World.class);
        org.mockito.Mockito.when(ticket.getForceLoadedChunks()).thenReturn(java.util.List.of());
        org.mockito.Mockito.when(ticket.getPluginChunkTickets()).thenReturn(java.util.Map.of(org.mockito.Mockito.mock(org.bukkit.plugin.Plugin.class), java.util.List.of()));
        assertTrue(IdleWorlds.heldLoaded(ticket, null), "plugin chunk ticket");
    }
}
