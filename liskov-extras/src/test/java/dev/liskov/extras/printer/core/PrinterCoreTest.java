package dev.liskov.extras.printer.core;

import dev.liskov.core.ShortcutStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PrinterCoreTest {
    @TempDir
    Path tempDir;

    @Test
    void blockStateSpecParsesAndCanonicalizesProperties() {
        BlockStateSpec simple = BlockStateSpec.parse("minecraft:stone");
        assertNotNull(simple);
        assertEquals("minecraft:stone", simple.blockId());
        assertTrue(simple.properties().isEmpty());
        assertEquals("minecraft:stone", simple.format());

        BlockStateSpec stairs = BlockStateSpec.parse("minecraft:oak_stairs[waterlogged=false,half=top,facing=north,shape=inner_left]");
        assertNotNull(stairs);
        assertEquals("minecraft:oak_stairs", stairs.blockId());
        assertEquals(Map.of(
                "facing", "north",
                "half", "top",
                "shape", "inner_left",
                "waterlogged", "false"
        ), stairs.properties());
        assertEquals("minecraft:oak_stairs[facing=north,half=top,shape=inner_left,waterlogged=false]", stairs.format());

        assertNull(BlockStateSpec.parse(null));
        assertNull(BlockStateSpec.parse(""));
        assertNull(BlockStateSpec.parse("stone")); // missing namespace
        assertNull(BlockStateSpec.parse("minecraft:stone[bad]"));
        assertNull(BlockStateSpec.parse("minecraft:stone[a=1"));
        assertNull(BlockStateSpec.parse("minecraft:stone]"));
    }

    @Test
    void printerConfigClampsAndEvaluatesPermissions() throws IOException {
        Path file = tempDir.resolve("printer.json");
        PrinterConfig cfg = PrinterConfig.loadOrCreate(file);
        assertTrue(cfg.enabled);
        assertEquals(32, cfg.maxBlocksPerTick);
        assertEquals(8.0, cfg.maxReach);

        cfg.maxBlocksPerTick = 999;
        cfg.maxReach = 0.2;
        cfg.allowlistOnly = true;
        cfg.allowedUuids.add("u-allow");
        cfg.deniedUuids.add("u-deny");
        cfg.save(file);

        PrinterConfig reloaded = PrinterConfig.loadOrCreate(file);
        assertEquals(256, reloaded.maxBlocksPerTick);
        assertEquals(1.0, reloaded.maxReach);
        assertTrue(reloaded.isPlayerAllowed("u-allow", false));
        assertFalse(reloaded.isPlayerAllowed("u-other", false));
        assertFalse(reloaded.isPlayerAllowed("u-deny", false));
        assertTrue(reloaded.isPlayerAllowed("u-op", true));

        reloaded.allowlistOnly = false;
        assertTrue(reloaded.isPlayerAllowed("u-other", false));
        assertFalse(reloaded.isPlayerAllowed("u-deny", false));

        reloaded.enabled = false;
        assertFalse(reloaded.isPlayerAllowed("u-op", true));
        assertFalse(reloaded.isPlayerAllowed("u-allow", false));
    }

    @Test
    void shortcutStoreRoundTrip() throws IOException {
        Path file = tempDir.resolve("shortcuts.json");
        ShortcutStore store = ShortcutStore.loadOrCreate(file);
        assertNull(store.get("liskov.command_palette"));

        store.set("liskov.command_palette", 75 /* K */, ShortcutStore.MOD_CONTROL | ShortcutStore.MOD_SHIFT);
        store.set("liskov.explorer.search", ShortcutStore.KEY_UNBOUND, 0);
        store.save(file);

        ShortcutStore loaded = ShortcutStore.loadOrCreate(file);
        var b1 = loaded.get("liskov.command_palette");
        assertNotNull(b1);
        assertEquals(75, b1.glfwKey);
        assertEquals(ShortcutStore.MOD_CONTROL | ShortcutStore.MOD_SHIFT, b1.mods);

        var b2 = loaded.get("liskov.explorer.search");
        assertNotNull(b2);
        assertEquals(ShortcutStore.KEY_UNBOUND, b2.glfwKey);

        loaded.remove("liskov.explorer.search");
        assertNull(loaded.get("liskov.explorer.search"));
    }
}
