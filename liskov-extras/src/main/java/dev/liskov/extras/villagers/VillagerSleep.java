package dev.liskov.extras.villagers;

import dev.liskov.extras.LiskovExtrasMod;
import dev.liskov.extras.villagers.mixin.HostilesAccessor;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.Sensor;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;

/**
 * Villagers that cannot leave their cell skip {@code Brain.tick}. A sleeper checks only itself; everything around it
 * (blocks, workstations, monsters, items, bells, raids) looks it up in an index by 16-block section and wakes it.
 * Used on the server thread only. The hooks do nothing but read {@link #on} or {@link #asleep} while this is off.
 */
public final class VillagerSleep {
    /** Added to {@link Villager} by a mixin. */
    public interface Sleeper {
        Sleep liskov$sleep();
        void liskov$step(ServerLevel level);
    }

    private static final class Index {
        final Long2ObjectOpenHashMap<List<Villager>> sections = new Long2ObjectOpenHashMap<>();
    }

    private static final int CHECK_EVERY = 10, RECHECK_EVERY = 200, WORK_EVERY = 300;

    private static boolean on;
    /** The villager {@link #tryBrainHook} is stepping; null once the hook has answered. */
    private static Villager probe;
    private static int asleep;
    private static MinecraftServer server;
    private static Settings settings = new Settings();
    private static final Map<ServerLevel, Index> LEVELS = new IdentityHashMap<>();
    static final Sleep.History HISTORY = new Sleep.History();

    private VillagerSleep() {}

    public static void init() {
        ServerLifecycleEvents.SERVER_STARTED.register(VillagerSleep::start);
        ServerLifecycleEvents.SERVER_STOPPING.register(srv -> stop());
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            if (asleep > 0 && entity instanceof Villager v) wake(v, Sleep.Cause.UNLOAD);
        });
        ServerTickEvents.END_SERVER_TICK.register(srv -> {
            if (asleep > 0) scanHostiles();
        });
    }

    // --- settings ---

    private static Path file() {
        return server.getWorldPath(LevelResource.ROOT).resolve("liskov").resolve("villagers.json");
    }

    private static void start(MinecraftServer srv) {
        server = srv;
        HISTORY.clear();
        Settings loaded = new Settings();
        try {
            loaded = Settings.load(file());
        } catch (IOException e) {
            LiskovExtrasMod.LOG.error("[Liskov Extras] {} is not readable, villager features stay off", file(), e);
        }
        Hooks.loadTargets();
        apply(loaded);
    }

    private static void stop() {
        on = false;
        wakeAll(Sleep.Cause.STOP);
        LEVELS.clear();
        server = null;
    }

    static Settings settings() { return settings; }

    static int asleep() { return asleep; }

    /** Saves and applies changed settings. */
    static void change(Settings changed) throws IOException {
        Path file = file();
        try {
            Settings.load(file);
        } catch (IOException e) { // keep a hand-edited file that has a mistake in it
            Files.copy(file, file.resolveSibling("villagers.json.broken"), StandardCopyOption.REPLACE_EXISTING);
        }
        changed.save(file);
        apply(changed);
    }

    private static void apply(Settings changed) {
        settings = changed;
        if (changed.active() && Hooks.unavailable() == null) tryBrainHook();
        on = changed.active() && Hooks.unavailable() == null;
        for (Map.Entry<ServerLevel, Index> e : List.copyOf(LEVELS.entrySet())) for (Villager v : all(e.getValue())) {
            if (!on) {
                wake(v, Sleep.Cause.DISABLED);
            } else if (Eligibility.farmer(v) && !changed.sleepingFarmers) {
                wake(v, Sleep.Cause.FARMERS);
            } else if (Eligibility.exempt(changed, e.getKey(), v.blockPosition())) {
                wake(v, Sleep.Cause.EXEMPT);
            } else if (Eligibility.problem(changed, v, e.getKey()) != null) {
                wake(v, Sleep.Cause.RECHECK);
            }
        }
    }

    /** Steps a villager that is not in the world: only an applied hook clears {@link #probe}. */
    private static void tryBrainHook() {
        ServerLevel level = server.overworld();
        probe = new Villager(EntityTypes.VILLAGER, level);
        on = true;
        ((Sleeper) probe).liskov$step(level);
        Hooks.brainTried(probe == null);
        probe = null;
    }

    // --- one villager ---

    static Sleep of(Villager v) {
        return ((Sleeper) v).liskov$sleep();
    }

    /** Called in place of the brain tick; true runs the vanilla one. */
    public static boolean tickBrain(ServerLevel level, Villager v) {
        if (!on) return true;
        if (v == probe) {
            probe = null;
            return false;
        }
        Sleep s = of(v);
        long now = level.getGameTime();
        if (!s.asleep) {
            if ((now + v.getId()) % CHECK_EVERY == 0) consider(level, v, s, now);
            return !s.asleep;
        }
        Sleep.Cause cause = v.isTrading() ? Sleep.Cause.INTERACTION : Eligibility.hazard(v, s.origin);
        if (cause == Sleep.Cause.MOVED && v.blockPosition().distManhattan(s.origin) > 2) cause = Sleep.Cause.TELEPORT;
        if (cause == null && now >= s.nextCheck) {
            s.nextCheck = now + RECHECK_EVERY;
            String problem = Eligibility.problem(settings, v, level);
            if (problem == null) {
                s.cell = Eligibility.cell(level, v, settings.cellLimit());
                if (s.cell.isEmpty()) problem = "can leave its cell";
            }
            if (problem != null) cause = Sleep.Cause.RECHECK;
        }
        if (cause != null) {
            wake(v, cause);
            return true;
        }
        if (now >= s.nextWork) {
            s.nextWork = now + WORK_EVERY;
            Eligibility.work(level, v);
        }
        return false;
    }

    private static void consider(ServerLevel level, Villager v, Sleep s, long now) {
        boolean first = s.eligibleSince < 0;
        String problem = Eligibility.problem(settings, v, level);
        if (problem == null && first && now < s.nextCell) problem = "can leave its cell";
        boolean ready = s.ready(now, problem);
        if (problem != null || !(first || ready)) return;
        var cell = Eligibility.cell(level, v, settings.cellLimit());
        if (cell.isEmpty()) {
            s.ready(now, "can leave its cell");
            s.nextCell = now + Sleep.SAFE_TICKS;
        } else if (ready) {
            fallAsleep(level, v, s, now, cell);
        }
    }

    private static void fallAsleep(ServerLevel level, Villager v, Sleep s, long now, java.util.Set<Cell.Foot> cell) {
        var brain = v.getBrain();
        brain.stopAll(level, v);
        brain.eraseMemory(MemoryModuleType.WALK_TARGET);
        brain.eraseMemory(MemoryModuleType.LOOK_TARGET);
        brain.eraseMemory(MemoryModuleType.PATH);
        v.getNavigation().stop();
        s.asleep = true;
        s.reason = "asleep";
        s.origin = v.blockPosition();
        s.cell = cell;
        s.job = Eligibility.claim(v, MemoryModuleType.JOB_SITE);
        s.home = Eligibility.claim(v, MemoryModuleType.HOME);
        s.nextCheck = now + 1 + v.getRandom().nextInt(RECHECK_EVERY);
        if (s.nextWork < now) s.nextWork = now + 1 + v.getRandom().nextInt(WORK_EVERY);
        LEVELS.computeIfAbsent(level, l -> new Index()).sections
                .computeIfAbsent(SectionPos.asLong(s.origin), k -> new ArrayList<>()).add(v);
        asleep++;
    }

    static void wake(Villager v, Sleep.Cause cause) {
        Sleep s = of(v);
        if (!s.asleep) return;
        s.asleep = false;
        s.eligibleSince = -1; // so it stays awake for at least SAFE_TICKS
        s.nextCell = 0;
        s.reason = "just woken";
        s.wokenBy = cause;
        asleep--;
        long key = SectionPos.asLong(s.origin);
        for (Index index : LEVELS.values()) {
            List<Villager> list = index.sections.get(key);
            if (list != null && list.remove(v)) {
                if (list.isEmpty()) index.sections.remove(key);
                break;
            }
        }
        if (server != null) HISTORY.record(server.overworld().getGameTime(), cause);
    }

    // --- index ---

    private static List<Villager> all(Index index) {
        List<Villager> all = new ArrayList<>();
        for (List<Villager> list : index.sections.values()) all.addAll(list);
        return all;
    }

    private static void wakeAll(Sleep.Cause cause) {
        for (Index index : LEVELS.values()) for (Villager v : all(index)) wake(v, cause);
    }

    private static void wakeIf(Index index, Sleep.Cause cause, Predicate<Villager> test) {
        for (Villager v : all(index)) if (test.test(v)) wake(v, cause);
    }

    /** Wakes sleepers within a cube around pos; reads only the sections it touches. */
    private static void wakeNear(Level level, BlockPos pos, int radius, Sleep.Cause cause, Predicate<Villager> test) {
        Index index = LEVELS.get(level);
        if (index == null || index.sections.isEmpty()) return;
        List<Villager> found = null;
        for (int x = pos.getX() - radius >> 4; x <= pos.getX() + radius >> 4; x++)
            for (int y = pos.getY() - radius >> 4; y <= pos.getY() + radius >> 4; y++)
                for (int z = pos.getZ() - radius >> 4; z <= pos.getZ() + radius >> 4; z++) {
                    List<Villager> list = index.sections.get(SectionPos.asLong(x, y, z));
                    if (list == null) continue;
                    for (Villager v : list) {
                        if (of(v).origin.distChessboard(pos) > radius || !test.test(v)) continue;
                        if (found == null) found = new ArrayList<>();
                        found.add(v);
                    }
                }
        if (found != null) for (Villager v : found) wake(v, cause);
    }

    // --- events ---

    public static void onBlockChange(Level level, BlockPos pos) {
        if (asleep == 0 || level.isClientSide() || !server.isSameThread()) return;
        wakeNear(level, pos, Math.max(2, settings.cellLimit()), Sleep.Cause.BLOCK, v -> true);
    }

    private static Index index(PoiManager poi) {
        for (Map.Entry<ServerLevel, Index> e : LEVELS.entrySet())
            if (e.getKey().getPoiManager() == poi) return e.getValue();
        return null;
    }

    public static void onPoiAdded(PoiManager poi, BlockPos pos, Holder<PoiType> type) {
        if (asleep == 0) return;
        if (type.is(PoiTypes.HOME) || VillagerProfession.ALL_ACQUIRABLE_JOBS.test(type)) wakeAround(poi, pos);
    }

    public static void onPoiRemoved(PoiManager poi, BlockPos pos) {
        if (asleep == 0) return;
        Index index = index(poi);
        if (index != null) wakeIf(index, Sleep.Cause.POI, v -> pos.equals(of(v).job) || pos.equals(of(v).home));
    }

    public static void onPoiReleased(PoiManager poi, BlockPos pos) {
        if (asleep == 0) return;
        onPoiRemoved(poi, pos);
        // A free bed is news for everyone; a free workstation is not, because sleepers have one
        if (poi.getType(pos).filter(type -> type.is(PoiTypes.HOME)).isPresent()) wakeAround(poi, pos);
    }

    private static void wakeAround(PoiManager poi, BlockPos pos) {
        Index index = index(poi);
        if (index != null) wakeIf(index, Sleep.Cause.POI, v -> of(v).origin.closerThan(pos, 48));
    }

    public static void onInteract(Villager v) {
        if (asleep > 0 && !v.level().isClientSide()) wake(v, Sleep.Cause.INTERACTION);
    }

    /** Mobs collect items outside their brain, so this can happen to a sleeper. */
    public static void onPickUp(Villager v) {
        if (asleep > 0) wake(v, Sleep.Cause.ITEM);
    }

    public static void onItemTick(ItemEntity item) {
        if (asleep == 0 || (item.tickCount + item.getId()) % CHECK_EVERY != 0) return;
        if (!(item.level() instanceof ServerLevel level) || item.isRemoved()) return;
        BlockPos p = item.blockPosition();
        wakeNear(level, p, settings.cellLimit(), Sleep.Cause.ITEM, v -> {
            var cell = of(v).cell;
            return (cell.contains(new Cell.Foot(p.getX(), p.getY(), p.getZ()))
                    || cell.contains(new Cell.Foot(p.getX(), p.getY() - 1, p.getZ())))
                    && v.canPickUpLoot() && v.wantsToPickUp(level, item.getItem());
        });
    }

    public static void onBell(Level level, BlockPos pos) {
        if (asleep == 0 || level.isClientSide()) return;
        Index index = LEVELS.get(level);
        if (index != null) wakeIf(index, Sleep.Cause.BELL, v -> pos.closerToCenterThan(v.position(), 32));
    }

    public static void onRaid(ServerLevel level, Raid raid) {
        if (asleep == 0 || raid == null) return;
        Index index = LEVELS.get(level);
        if (index != null) wakeIf(index, Sleep.Cause.RAID, v -> level.isRaided(v.blockPosition()));
    }

    /** Once a second per occupied section, spread over the ticks. Same distances and sight rules as vanilla. */
    private static void scanHostiles() {
        var ranges = HostilesAccessor.liskov$ranges();
        float far = 0;
        for (float range : ranges.values()) far = Math.max(far, range);
        List<Villager> found = new ArrayList<>();
        for (Map.Entry<ServerLevel, Index> e : LEVELS.entrySet()) {
            ServerLevel level = e.getKey();
            for (Long2ObjectMap.Entry<List<Villager>> section : e.getValue().sections.long2ObjectEntrySet()) {
                long key = section.getLongKey();
                int x = SectionPos.x(key), y = SectionPos.y(key), z = SectionPos.z(key);
                if (Math.floorMod(level.getGameTime() + x * 7L + y * 3L + z * 11L, 20) != 0) continue;
                AABB box = new AABB(x << 4, y << 4, z << 4, (x << 4) + 16, (y << 4) + 16, (z << 4) + 16).inflate(far);
                for (Monster mob : level.getEntitiesOfClass(Monster.class, box, m -> ranges.containsKey(m.getType()))) {
                    float range = ranges.get(mob.getType());
                    for (Villager v : section.getValue())
                        if (mob.distanceToSqr(v) <= range * range && Sensor.isEntityTargetable(level, v, mob)) found.add(v);
                }
            }
        }
        for (Villager v : found) wake(v, Sleep.Cause.HOSTILE);
    }
}
