package dev.liskov.extras.villagers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CellTest {
    private static final Cell.Block SLAB = box(0, 0, 0, 1, 0.5, 1), CARPET = box(0, 0, 0, 1, 0.0625, 1),
            STONECUTTER = box(0, 0, 0, 1, 0.5625, 1), TRAPDOOR_OPEN = box(0, 0, 0, 0.1875, 1, 1),
            TRAPDOOR_TOP = box(0, 0.8125, 0, 1, 1, 1), PANE_X = box(0, 0, 0.4375, 1, 1, 0.5625),
            PANE_Z = box(0.4375, 0, 0, 0.5625, 1, 1), POST = box(0.375, 0, 0.375, 0.625, 1.5, 0.625),
            LECTERN = new Cell.Block(List.of(new Cell.Box(0, 0, 0, 1, 0.125, 1),
                    new Cell.Box(0.25, 0.125, 0.25, 0.75, 0.875, 0.75)), false),
            WATER = new Cell.Block(List.of(), true);

    private static Cell.Block box(double x1, double y1, double z1, double x2, double y2, double z2) {
        return new Cell.Block(List.of(new Cell.Box(x1, y1, z1, x2, y2, z2)), false);
    }

    /** Solid rock with a 1 x 1 x 2 hole at 0,0,0 for the villager. */
    private final Map<List<Integer>, Cell.Block> world = new HashMap<>();
    private boolean unloaded;

    CellTest() {
        air(0, 0, 0);
        air(0, 1, 0);
    }

    private CellTest set(int x, int y, int z, Cell.Block block) {
        world.put(List.of(x, y, z), block);
        return this;
    }

    private CellTest air(int x, int y, int z) {
        return set(x, y, z, Cell.Block.AIR);
    }

    private int size(int limit) {
        return sizeAt(0, limit);
    }

    private int sizeAt(double y, int limit) {
        return Cell.collect((x, by, z) -> unloaded && x == 1 ? null
                : world.getOrDefault(List.of(x, by, z), Cell.Block.FULL), 0.5, y, 0.5, limit).size();
    }

    @Test void closed() {
        assertEquals(1, size(1));
        unloaded = true;
        assertEquals(0, size(2));
    }

    @Test void openSideDoorOrGate() { // doors and gates are passed in as air
        air(1, 0, 0).air(1, 1, 0);
        assertEquals(2, size(2));
        assertEquals(0, size(1));
        air(2, 0, 0).air(2, 1, 0);
        assertEquals(0, size(2));
        assertEquals(3, size(3));
    }

    @Test void windowAboveAFullWorkstation() {
        air(1, 1, 0).air(1, 2, 0).air(2, 1, 0).air(2, 2, 0).air(2, 0, 0);
        assertEquals(1, size(2)); // the ceiling stops the jump
        air(0, 2, 0);
        assertEquals(0, size(2)); // without it, it jumps out
    }

    @Test void partialWorkstations() {
        for (Cell.Block station : List.of(LECTERN, STONECUTTER)) {
            set(1, 0, 0, station).air(1, 1, 0).air(2, 0, 0).air(2, 1, 0).air(3, 0, 0).air(3, 1, 0);
            assertEquals(1, size(2));
        }
        air(0, 2, 0).air(1, 2, 0).air(2, 2, 0);
        assertEquals(0, size(2)); // steps onto the stonecutter
    }

    @Test void slabAndCarpet() {
        for (Cell.Block low : List.of(CARPET, SLAB)) {
            set(1, 0, 0, low).air(1, 1, 0).set(1, 2, 0, Cell.Block.FULL);
            assertEquals(1, size(2)); // a 1.95 high body does not fit under the ceiling
            air(1, 2, 0).air(0, 2, 0);
            assertEquals(2, size(2));
            assertEquals(0, size(1));
        }
        set(0, 0, 0, CARPET);
        assertEquals(2, sizeAt(0.0625, 2));
    }

    @Test void trapdoors() {
        air(1, 0, 0).air(1, 1, 0).air(2, 0, 0).air(2, 1, 0).air(3, 0, 0).air(3, 1, 0);
        assertEquals(0, size(2));
        set(1, 0, 0, TRAPDOOR_OPEN).set(1, 1, 0, TRAPDOOR_OPEN);
        assertEquals(1, size(2));
        set(1, 0, 0, Cell.Block.AIR).set(1, 1, 0, TRAPDOOR_TOP);
        assertEquals(1, size(2)); // 1.8 blocks are too low
    }

    @Test void panes() {
        for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) air(x, 0, z).air(x, 1, z);
        for (int y = 0; y < 2; y++) {
            set(1, y, 0, PANE_Z).set(-1, y, 0, PANE_Z).set(0, y, 1, PANE_X).set(0, y, -1, PANE_X);
        }
        assertEquals(1, size(1)); // panes that meet at an empty corner leave no 0.6 wide gap
        air(1, 0, 0).air(1, 1, 0);
        assertEquals(0, size(2));
    }

    @Test void fencePosts() { // 0.75 between neighbouring posts: wide enough
        for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) for (int y = 0; y < 3; y++) air(x, y, z);
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) if (x != 0 || z != 0) set(x, 0, z, POST);
        assertEquals(0, size(2));
    }

    @Test void stepUpAndDrop() {
        air(1, 1, 0).air(1, 2, 0).air(0, 2, 0);
        assertEquals(2, size(2)); // up one block
        assertEquals(0, size(1));
        air(1, 0, 0).air(1, -1, 0).air(1, 2, 0);
        assertEquals(2, size(2)); // down one block
        air(1, -2, 0).air(1, -3, 0).air(1, -4, 0);
        assertEquals(0, size(2)); // no floor in sight
    }

    @Test void fluid() {
        set(1, 0, 0, WATER).air(1, 1, 0);
        assertEquals(0, size(2));
    }
}
