package dev.liskov.extras.neurath.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class TeleportFavoritesStoreTest {

    @Test
    void persistsFavoritesPerContextAndSpeedPrefs(@TempDir Path tempDir) throws Exception {
        TeleportFavoritesStore store = new TeleportFavoritesStore(tempDir);
        store.loadForContext("world_alpha");
        assertTrue(store.list().isEmpty());

        var loc = store.add("Central Hub", "minecraft:overworld", 120.5, 64.0, -340.25, 90f, 15f);
        assertEquals("Central Hub", loc.name);
        assertEquals("OVERWORLD", loc.shortDimensionName());
        assertEquals(1, store.list().size());

        assertTrue(store.rename(loc.id, "Main Station"));
        assertEquals("Main Station", store.findById(loc.id).name);

        store.setSpectatorSpeedMultiplier(4.0f);
        assertEquals(4.0f, store.spectatorSpeedMultiplier(), 1e-4f);

        // Reload from disk in a fresh store instance
        TeleportFavoritesStore reloaded = new TeleportFavoritesStore(tempDir);
        assertEquals(4.0f, reloaded.spectatorSpeedMultiplier(), 1e-4f);
        reloaded.loadForContext("world_alpha");
        assertEquals(1, reloaded.list().size());
        assertEquals("Main Station", reloaded.list().get(0).name);
        assertEquals(120.5, reloaded.list().get(0).x, 1e-6);

        // Different context should be isolated
        reloaded.loadForContext("world_beta");
        assertTrue(reloaded.list().isEmpty());

        // Remove from alpha
        reloaded.loadForContext("world_alpha");
        assertTrue(reloaded.remove(loc.id));
        assertTrue(reloaded.list().isEmpty());
    }
}
