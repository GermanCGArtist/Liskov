package dev.liskov.extras.villagers;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Finds the blocks an adult villager could step to, from real collision boxes. The body is moved as a point through
 * boxes grown by half its width, so partial blocks such as lecterns, panes and slabs count exactly as far as they
 * block. Anything unclear (unloaded, fluid, ladder, a drop without a visible floor) makes the cell open.
 */
final class Cell {
    // Slightly narrower and lower than the real body (0.6 x 1.95): an exact fit counts as passable
    private static final double HALF = 0.299, HEIGHT = 1.949;
    /** What a mob can jump, from WalkNodeEvaluator.DEFAULT_MOB_JUMP_HEIGHT. */
    private static final double JUMP = 1.125;
    private static final double EPS = 1.0E-6;
    private static final int BELOW = 3, ABOVE = 4, MAX_STATES = 4096;

    record Foot(int x, int y, int z) {}
    record Box(double x1, double y1, double z1, double x2, double y2, double z2) {}

    /** A block's collision boxes within the unit cube, and whether being inside it is unclear (fluid, ladder). */
    record Block(List<Box> boxes, boolean unclear) {
        static final Block AIR = new Block(List.of(), false);
        static final Block FULL = new Block(List.of(new Box(0, 0, 0, 1, 1, 1)), false);
    }

    interface Terrain {
        /** The block, or null if it is not loaded. */
        Block at(int x, int y, int z);
    }

    private record Column(int x, int z) {}
    private record State(int ix, int iz, double y) {}

    private final Terrain world;
    private final double startY;
    private final int limit;
    private final Set<Column> columns = new HashSet<>();
    private final List<Box> solid = new ArrayList<>();
    private final List<Box> unclear = new ArrayList<>();
    private double[] xs, zs;

    private Cell(Terrain world, double startY, int limit) {
        this.world = world;
        this.startY = startY;
        this.limit = limit;
    }

    /** The positions reachable from a villager standing at x, y, z; empty if it can leave or anything is unclear. */
    static Set<Foot> collect(Terrain world, double x, double y, double z, int limit) {
        Cell cell = new Cell(world, y, limit);
        Column next = new Column(floor(x), floor(z));
        while (true) {
            if (!cell.load(next)) return Set.of();
            Set<Foot> feet = new HashSet<>();
            next = cell.flood(x, z, feet);
            if (next == null) return feet;
        }
    }

    private static int floor(double d) {
        return (int) Math.floor(d);
    }

    /** Adds the 3 x 3 columns a body centred in this column can touch. False if one is not loaded. */
    private boolean load(Column centre) {
        int y0 = floor(startY + EPS);
        for (int x = centre.x - 1; x <= centre.x + 1; x++) for (int z = centre.z - 1; z <= centre.z + 1; z++) {
            if (!columns.add(new Column(x, z))) continue;
            for (int y = y0 - BELOW; y <= y0 + ABOVE; y++) {
                Block block = world.at(x, y, z);
                if (block == null) return false;
                for (Box b : block.boxes)
                    solid.add(new Box(x + b.x1, y + b.y1, z + b.z1, x + b.x2, y + b.y2, z + b.z2));
                if (block.unclear) unclear.add(new Box(x, y, z, x + 1, y + 1, z + 1));
            }
        }
        TreeSet<Double> cx = new TreeSet<>(), cz = new TreeSet<>();
        for (Column c : columns) {
            cx.add((double) c.x); cx.add(c.x + 1.0);
            cz.add((double) c.z); cz.add(c.z + 1.0);
        }
        for (Box b : solid) {
            cx.add(b.x1 - HALF); cx.add(b.x2 + HALF);
            cz.add(b.z1 - HALF); cz.add(b.z2 + HALF);
        }
        xs = cx.stream().mapToDouble(d -> d).toArray();
        zs = cz.stream().mapToDouble(d -> d).toArray();
        return true;
    }

    /** Null when done (no feet: it can leave), or a column whose surroundings must be loaded first. */
    private Column flood(double x, double z, Set<Foot> feet) {
        Set<State> seen = new HashSet<>();
        ArrayDeque<State> queue = new ArrayDeque<>();
        queue.add(new State(index(xs, x), index(zs, z), startY));
        feet.add(new Foot(floor(x), floor(startY + EPS), floor(z)));
        while (!queue.isEmpty()) {
            State s = queue.remove();
            if (!seen.add(s)) continue;
            double px = mid(xs, s.ix), pz = mid(zs, s.iz);
            Column column = new Column(floor(px), floor(pz));
            if (!surrounded(column)) return column;
            if (seen.size() > MAX_STATES || s.y > startY + JUMP + EPS || hits(unclear, px, s.y, pz)) return open(feet);
            // Only a body that fits within the block stands there; the gap in front of a pane is not a position
            if (inside(xs, s.ix, column.x) && inside(zs, s.iz, column.z)) {
                feet.add(new Foot(column.x, floor(s.y + EPS), column.z));
                if (feet.size() > limit) return open(feet);
            }
            for (int d = 0; d < 4; d++) {
                int ix = s.ix + (d == 0 ? 1 : d == 1 ? -1 : 0), iz = s.iz + (d == 2 ? 1 : d == 3 ? -1 : 0);
                double nx = mid(xs, ix), nz = mid(zs, iz);
                double passed = rise(px, pz, nx, nz, s.y);
                if (Double.isNaN(passed)) continue;
                double floor = support(nx, nz, passed);
                if (Double.isNaN(floor)) return open(feet);
                queue.add(new State(ix, iz, floor));
            }
        }
        return null;
    }

    private static Column open(Set<Foot> feet) {
        feet.clear();
        return null;
    }

    private boolean surrounded(Column c) {
        for (int x = c.x - 1; x <= c.x + 1; x++) for (int z = c.z - 1; z <= c.z + 1; z++)
            if (!columns.contains(new Column(x, z))) return false;
        return true;
    }

    private static int index(double[] cuts, double at) {
        int i = 0;
        while (i < cuts.length - 2 && cuts[i + 1] <= at) i++;
        return i;
    }

    private static double mid(double[] cuts, int i) {
        return (cuts[i] + cuts[i + 1]) / 2;
    }

    private static boolean inside(double[] cuts, int i, int block) {
        return cuts[i + 1] > block + 0.3 && cuts[i] < block + 0.7;
    }

    /** The lowest height at which the body fits both here and there, or NaN if that is more than a jump up. */
    private double rise(double px, double pz, double nx, double nz, double y) {
        if (fits(nx, y, nz) && fits(px, y, pz)) return y;
        double best = Double.NaN;
        for (Box b : solid) {
            if (b.y2 <= y + EPS || b.y2 > y + JUMP + EPS || !under(b, nx, nz) || b.y2 >= best) continue;
            if (fits(nx, b.y2, nz) && fits(px, b.y2, pz)) best = b.y2;
        }
        return best;
    }

    private boolean fits(double x, double y, double z) {
        return !hits(solid, x, y, z);
    }

    private double support(double x, double z, double y) {
        double best = Double.NaN;
        for (Box b : solid)
            if (b.y2 <= y + EPS && !(b.y2 <= best) && under(b, x, z)) best = b.y2;
        return best;
    }

    private static boolean under(Box b, double x, double z) {
        return x > b.x1 - HALF && x < b.x2 + HALF && z > b.z1 - HALF && z < b.z2 + HALF;
    }

    private static boolean hits(List<Box> boxes, double x, double y, double z) {
        for (Box b : boxes)
            if (b.y2 > y + EPS && b.y1 < y + HEIGHT && under(b, x, z)) return true;
        return false;
    }
}
