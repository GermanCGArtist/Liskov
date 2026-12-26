package dev.liskov.ui.host;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RpRendererBufferMathTest {
    @Test
    void validatesStagingByteBounds() {
        assertEquals(0L, RpRenderer.checkedStageBytes(0, 24, "vertex"));
        assertEquals(2400L, RpRenderer.checkedStageBytes(100, 24, "vertex"));
        assertThrows(IllegalStateException.class, () -> RpRenderer.checkedStageBytes(-1, 24, "vertex"));
        assertThrows(IllegalStateException.class, () -> RpRenderer.checkedStageBytes(100_000_000L, 24, "vertex"));
    }

    @Test
    void growsByPowersOfTwoWithinLimit() {
        assertEquals(256 * 1024, RpRenderer.growCapacity(0, 1024, 256 * 1024));
        assertEquals(512 * 1024, RpRenderer.growCapacity(256 * 1024, 300 * 1024, 256 * 1024));
        assertEquals((int) RpRenderer.MAX_STAGING_BYTES,
                RpRenderer.growCapacity(32 * 1024 * 1024, 60 * 1024 * 1024, 256 * 1024));
    }
}
