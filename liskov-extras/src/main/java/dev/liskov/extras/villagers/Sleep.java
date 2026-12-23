package dev.liskov.extras.villagers;

import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;

/** One villager's sleep state. Never saved. */
public final class Sleep {
    enum Cause {
        BLOCK, POI, WATER, FIRE, DAMAGE, VEHICLE, LEAD, MOVED, TELEPORT, INTERACTION,
        HOSTILE, BELL, RAID, ITEM, UNLOAD, DISABLED, STOP, FARMERS, EXEMPT, RECHECK, UNSAFE
    }

    /** All rules must hold this long, and a woken villager stays awake at least as long. */
    static final int SAFE_TICKS = 100;

    long eligibleSince = -1;
    String reason = "not checked yet";
    /** What woke it last, or null if it has not slept since it was loaded. */
    Cause wokenBy;
    /** After an open cell, the next cell check: walking villagers need not repeat it all the time. */
    long nextCell;
    long nextWork;

    boolean asleep;
    BlockPos origin;
    Set<Cell.Foot> cell = Set.of();
    BlockPos job, home;
    long nextCheck;

    boolean ready(long tick, String problem) {
        if (problem != null) {
            eligibleSince = -1;
            reason = problem;
            return false;
        }
        if (eligibleSince < 0) eligibleSince = tick;
        reason = "waiting for 5 safe seconds";
        return tick - eligibleSince >= SAFE_TICKS;
    }

    static String protection(Settings s, boolean farmer, boolean bed, boolean food, boolean exempt) {
        if (!s.active()) return "sleeping disabled";
        if (farmer && !s.sleepingFarmers) return "farmers disabled";
        if (bed && s.keepBedOwnersAwake) return "owns a bed";
        if (food && s.keepFoodCarriersAwake) return "carrying food, crops or seeds";
        if (exempt) return "exempt area";
        return null;
    }

    static Cause hazard(boolean wet, boolean fire, boolean hurt, boolean riding, boolean leashed,
                        boolean moved, boolean grounded) {
        if (wet) return Cause.WATER;
        if (fire) return Cause.FIRE;
        if (hurt) return Cause.DAMAGE;
        if (riding) return Cause.VEHICLE;
        if (leashed) return Cause.LEAD;
        if (moved) return Cause.MOVED;
        return grounded ? null : Cause.UNSAFE;
    }

    /** Wake-ups of the last minute. */
    static final class History {
        private record Event(long tick, Cause cause) {}
        private final ArrayDeque<Event> events = new ArrayDeque<>();

        void record(long tick, Cause cause) {
            events.add(new Event(tick, cause));
            expire(tick);
        }

        void clear() { events.clear(); }

        private void expire(long tick) {
            while (!events.isEmpty() && events.getFirst().tick <= tick - 1200) events.remove();
        }

        Map<Cause, Integer> counts(long tick) {
            expire(tick);
            Map<Cause, Integer> result = new EnumMap<>(Cause.class);
            for (Event event : events) result.merge(event.cause, 1, Integer::sum);
            return result;
        }
    }
}
