package dev.liskov.extras.villagers;

import java.io.IOException;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SettingsTest {
    @Test void worldSettings(@TempDir Path root) throws IOException {
        Path file = root.resolve("liskov/villagers.json");
        Settings s = Settings.load(file);
        assertFalse(s.enabled || s.sleeping || s.failedSearches || s.sharedScans || s.pushing);
        assertTrue(s.sleepingFarmers && s.keepBedOwnersAwake && s.keepFoodCarriersAwake);
        assertEquals(2, s.maxCellBlocks);
        s.sleeping = true;
        assertFalse(s.active());
        s.enabled = true;
        assertTrue(s.active());
        s.exemptAreas.add(new Settings.Area("hall","world",5,0,1,1,3,1));
        s.save(file);
        Settings read = Settings.load(file);
        assertEquals(s.toString(), read.toString());
        assertTrue(read.exemptAreas.getFirst().contains("world",2,3,1));
        assertFalse(read.exemptAreas.getFirst().contains("other",2,3,1));
        read.sleeping = false;
        assertFalse(read.active());
        for (String invalid : new String[]{"{","null","{\"maxCellBlocks\":0}","{\"exemptAreas\":[null]}"}) {
            Files.writeString(file, invalid);
            assertThrows(IOException.class, () -> Settings.load(file));
            assertEquals(invalid, Files.readString(file));
        }
    }
}
