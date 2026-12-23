package dev.liskov.extras.villagers;

import dev.liskov.extras.villagers.mixin.WorkAtPoiInvoker;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.ai.behavior.WorkAtComposter;
import net.minecraft.world.entity.ai.behavior.WorkAtPoi;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.PowderSnowBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.shapes.VoxelShape;

/** The sleep rules applied to a real villager. */
final class Eligibility {
    /** Vanilla's own work behaviours; only their stateless start method is used. */
    private static final WorkAtPoi WORK = new WorkAtPoi(), FARM_WORK = new WorkAtComposter();
    private static final Map<VoxelShape, List<Cell.Box>> BOXES = new IdentityHashMap<>();

    private Eligibility() {}

    static boolean farmer(Villager v) {
        return v.getVillagerData().profession().is(VillagerProfession.FARMER);
    }

    static boolean exempt(Settings s, ServerLevel level, BlockPos p) {
        if (s.exemptAreas.isEmpty()) return false;
        String dimension = level.dimension().identifier().toString();
        for (var area : s.exemptAreas)
            if (area.contains(dimension, p.getX(), p.getY(), p.getZ())) return true;
        return false;
    }

    /** Food, crops, seeds and what its profession collects: all it could breed, share, farm or compost with. */
    static boolean food(Villager v) {
        var requested = v.getVillagerData().profession().value().requestedItems();
        for (var stack : v.getInventory().getItems())
            if (!stack.isEmpty() && (stack.has(DataComponents.VILLAGER_FOOD) || stack.is(ItemTags.VILLAGER_PICKS_UP)
                    || requested.contains(stack.getItem()))) return true;
        return false;
    }

    static Sleep.Cause hazard(Villager v, BlockPos origin) {
        return Sleep.hazard(v.isInWater() || v.isInLava(), v.isOnFire(), v.hurtTime > 0,
                v.isPassenger(), v.isLeashed(), !v.blockPosition().equals(origin), v.onGround());
    }

    static BlockPos claim(Villager v, MemoryModuleType<GlobalPos> type) {
        return v.getBrain().getMemory(type).map(GlobalPos::pos).orElse(null);
    }

    /** Its workstation, if it is close enough to work there. */
    static BlockPos job(Villager v, ServerLevel level) {
        var job = v.getBrain().getMemory(MemoryModuleType.JOB_SITE).orElse(null);
        return job != null && job.dimension().equals(level.dimension()) &&
                job.pos().closerToCenterThan(v.position(), 1.73) ? job.pos() : null;
    }

    /** Why this villager must stay awake, or null. Does not check its cell. */
    static String problem(Settings s, Villager v, ServerLevel level) {
        if (v.isNoAi() || !v.isAlive()) return "AI disabled or dead";
        if (v.isBaby()) return "baby";
        var profession = v.getVillagerData().profession();
        if (profession.is(VillagerProfession.NONE) || profession.is(VillagerProfession.NITWIT))
            return "no working profession";
        if (v.isTrading()) return "trading";
        if (v.isSleeping()) return "in bed";
        var danger = hazard(v, v.blockPosition());
        if (danger != null) return danger == Sleep.Cause.UNSAFE ? "not on the ground" : danger.name().toLowerCase();
        var brain = v.getBrain();
        if (brain.isActive(Activity.PANIC) || brain.hasMemoryValue(MemoryModuleType.HURT_BY) ||
                brain.hasMemoryValue(MemoryModuleType.NEAREST_HOSTILE)) return "panic or recent danger";
        if (brain.isActive(Activity.HIDE) || brain.hasMemoryValue(MemoryModuleType.HEARD_BELL_TIME))
            return "heard a bell";
        if (brain.isActive(Activity.RAID) || brain.isActive(Activity.PRE_RAID) || level.isRaided(v.blockPosition()))
            return "raid";
        String kept = Sleep.protection(s, farmer(v), brain.hasMemoryValue(MemoryModuleType.HOME),
                s.keepFoodCarriersAwake && food(v), exempt(s, level, v.blockPosition()));
        if (kept != null) return kept;
        var site = job(v, level);
        if (site == null || !level.getPoiManager().exists(site, profession.value().heldJobSite()))
            return "no workstation within reach";
        return null;
    }

    static Set<Cell.Foot> cell(ServerLevel level, Villager v, int limit) {
        var pos = new BlockPos.MutableBlockPos();
        var chunks = new LevelChunk[1];
        return Cell.collect((x, y, z) -> {
            LevelChunk chunk = chunks[0];
            if (chunk == null || chunk.getPos().x() != x >> 4 || chunk.getPos().z() != z >> 4)
                chunk = chunks[0] = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            return chunk == null ? null : block(level, chunk.getBlockState(pos.set(x, y, z)), pos);
        }, v.getX(), v.getY(), v.getZ(), limit);
    }

    private static Cell.Block block(ServerLevel level, BlockState state, BlockPos pos) {
        if (state.isAir()) return Cell.Block.AIR;
        // Villagers open doors, players open gates
        if (state.getBlock() instanceof DoorBlock || state.getBlock() instanceof FenceGateBlock)
            return Cell.Block.AIR;
        boolean unclear = !state.getFluidState().isEmpty() || state.is(BlockTags.CLIMBABLE)
                || state.getBlock() instanceof PowderSnowBlock;
        if (!unclear && state.isCollisionShapeFullBlock(level, pos)) return Cell.Block.FULL;
        VoxelShape shape = state.getCollisionShape(level, pos);
        if (shape.isEmpty()) return unclear ? new Cell.Block(List.of(), true) : Cell.Block.AIR;
        if (BOXES.size() > 2048) BOXES.clear(); // moving blocks make new shapes
        return new Cell.Block(BOXES.computeIfAbsent(shape, Eligibility::boxes), unclear);
    }

    private static List<Cell.Box> boxes(VoxelShape shape) {
        List<Cell.Box> boxes = new ArrayList<>();
        shape.forAllBoxes((x1, y1, z1, x2, y2, z2) -> boxes.add(new Cell.Box(x1, y1, z1, x2, y2, z2)));
        return List.copyOf(boxes);
    }

    /** What vanilla's work behaviour does: memory, sound, composter, restock. Only during working hours. */
    static void work(ServerLevel level, Villager v) {
        var brain = v.getBrain();
        long now = level.getGameTime();
        brain.updateActivityFromSchedule(level.environmentAttributes(), now, v.position());
        if (!brain.isActive(Activity.WORK) || level.getRandom().nextInt(2) != 0 || job(v, level) == null) return;
        ((WorkAtPoiInvoker) (farmer(v) ? FARM_WORK : WORK)).liskov$start(level, v, now);
    }
}
