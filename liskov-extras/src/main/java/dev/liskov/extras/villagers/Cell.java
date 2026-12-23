package dev.liskov.extras.villagers;

import java.util.*;

// Only certify cells with a known floor and unambiguous barriers. A possible
// drop is an exit even when we cannot see the bottom without loading terrain.
final class Cell {
    enum Shape { CLEAR, SOLID, PARTIAL, UNKNOWN }
    interface Terrain { Shape at(int x, int y, int z); }
    record Foot(int x, int y, int z) {}

    static Set<Foot> collect(Terrain world, Foot start, int limit) {
        Set<Foot> seen = new HashSet<>();
        ArrayDeque<Foot> queue = new ArrayDeque<>();
        queue.add(start);
        while (!queue.isEmpty()) {
            Foot p = queue.remove();
            if (!seen.add(p)) continue;
            if (seen.size() > limit || world.at(p.x,p.y-1,p.z) != Shape.SOLID ||
                    world.at(p.x,p.y,p.z) != Shape.CLEAR ||
                    world.at(p.x,p.y+1,p.z) != Shape.CLEAR) return Set.of();
            for (int d = 0; d < 4; d++) {
                int x = p.x + (d == 0 ? 1 : d == 1 ? -1 : 0);
                int z = p.z + (d == 2 ? 1 : d == 3 ? -1 : 0);
                Shape head = world.at(x,p.y+1,z);
                if (head == Shape.SOLID) continue;
                if (head != Shape.CLEAR) return Set.of();
                Shape feet = world.at(x,p.y,z);
                if (feet == Shape.CLEAR) {
                    int y = world.at(x,p.y-1,z) == Shape.CLEAR ? p.y-1 : p.y;
                    queue.add(new Foot(x,y,z));
                } else if (feet == Shape.SOLID) {
                    Shape above = world.at(x,p.y+2,z);
                    Shape ceiling = world.at(p.x,p.y+2,p.z);
                    if (above == Shape.SOLID || ceiling == Shape.SOLID) continue;
                    if (above != Shape.CLEAR || ceiling != Shape.CLEAR) return Set.of();
                    queue.add(new Foot(x,p.y+1,z));
                } else return Set.of();
            }
        }
        return seen;
    }
}
