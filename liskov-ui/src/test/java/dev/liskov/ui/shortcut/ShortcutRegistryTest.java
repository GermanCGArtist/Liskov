package dev.liskov.ui.shortcut;

import dev.liskov.core.LiskovFs;
import dev.liskov.core.ShortcutStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ShortcutRegistryTest {
    @TempDir
    Path tempDir;

    @Test
    void shortcutFormatAndConflictDetectionWork() throws IOException {
        LiskovFs.init(tempDir, tempDir.resolve("config"));
        ShortcutRegistry reg = ShortcutRegistry.get();
        reg.init();

        reg.register(new ShortcutRegistry.ShortcutSpec(
                "test.one", "liskov", "Liskov", "Test", "Action One", "desc",
                80 /* P */, ShortcutStore.MOD_CONTROL, true, null));
        reg.register(new ShortcutRegistry.ShortcutSpec(
                "test.two", "liskov", "Liskov", "Test", "Action Two", "desc",
                70 /* F */, ShortcutStore.MOD_CONTROL, true, null));

        assertTrue(reg.matches("test.one", 80, ShortcutStore.MOD_CONTROL));
        assertFalse(reg.matches("test.one", 80, 0));
        assertEquals("Ctrl+P", ShortcutRegistry.formatBinding(80, ShortcutStore.MOD_CONTROL));
        assertEquals("Ctrl+Shift+N", ShortcutRegistry.formatBinding(78, ShortcutStore.MOD_CONTROL | ShortcutStore.MOD_SHIFT));
        assertEquals("Unbound", ShortcutRegistry.formatBinding(ShortcutStore.KEY_UNBOUND, 0));

        // Create deliberate conflict
        reg.setBinding("test.two", 80, ShortcutStore.MOD_CONTROL);
        assertTrue(reg.matches("test.two", 80, ShortcutStore.MOD_CONTROL));

        List<ShortcutRegistry.EntryView> entries = reg.collectEntries("liskov");
        Map<String, List<String>> conflicts = reg.findConflicts(entries);
        assertTrue(conflicts.containsKey("test.one"));
        assertTrue(conflicts.containsKey("test.two"));

        reg.resetBinding("test.two");
        assertTrue(reg.matches("test.two", 70, ShortcutStore.MOD_CONTROL));
    }
}
