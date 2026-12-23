package dev.liskov.extras.villagers;

import java.util.*;

final class Sleep {
    enum Cause {
        BLOCK, POI, WATER, FIRE, DAMAGE, VEHICLE, LEAD, MOVED, TELEPORT, INTERACTION,
        HOSTILE, BELL, RAID, ITEM, UNLOAD, DISABLED, STOP, FARMERS, EXEMPT, RECHECK, UNSAFE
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

    static int range(String type) {
        return switch (type) {
            case "zombie","husk","drowned","zombie_villager","vex" -> 8;
            case "vindicator","zoglin" -> 10;
            case "evoker","illusioner","ravager" -> 12;
            case "pillager" -> 15;
            default -> 0;
        };
    }

    static final class History {
        private record Event(long tick, Cause cause) {}
        private final ArrayDeque<Event> events = new ArrayDeque<>();
        void record(long tick, Cause cause) {
            events.add(new Event(tick, cause));
            expire(tick);
        }
        private void expire(long tick) {
            while (!events.isEmpty() && events.getFirst().tick <= tick - 1200) events.remove();
        }
        Map<Cause,Integer> counts(long tick) {
            expire(tick);
            Map<Cause,Integer> result = new EnumMap<>(Cause.class);
            for (Event event : events) result.merge(event.cause, 1, Integer::sum);
            return result;
        }
    }

    long eligibleSince = -1;
    String reason = "waiting for AI";
    boolean ready(long tick, String problem) {
        if (problem != null) {
            eligibleSince = -1;
            reason = problem;
            return false;
        }
        if (eligibleSince < 0) eligibleSince = tick;
        reason = "waiting for 5 safe seconds";
        return tick - eligibleSince >= 100;
    }
}
