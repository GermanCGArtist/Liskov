package dev.liskov.extras.villagers;

import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;

final class Eligibility {
    static boolean farmer(Villager v) {
        return v.getVillagerData().profession().is(VillagerProfession.FARMER);
    }

    static boolean exempt(Settings s, ServerLevel level, BlockPos p) {
        for (var area : s.exemptAreas)
            if (area.contains(level.dimension().identifier().toString(),p.getX(),p.getY(),p.getZ())) return true;
        return false;
    }

    private static boolean food(Villager v) {
        var inv = v.getInventory();
        for (int i=0; i<inv.getContainerSize(); i++) {
            var stack = inv.getItem(i);
            if (stack.isEmpty()) continue;
            String name = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
            if (stack.has(DataComponents.FOOD) || name.contains("seed") ||
                    Set.of("wheat","pumpkin","melon","nether_wart","pitcher_pod","cocoa_beans",
                            "sugar_cane","bamboo","cactus","kelp","hay_block").contains(name)) return true;
        }
        return false;
    }

    static Sleep.Cause hazard(Villager v, BlockPos origin) {
        return Sleep.hazard(v.isInWater() || v.isInLava(), v.isOnFire(), v.hurtTime > 0,
                v.isPassenger(), v.isLeashed(), !v.blockPosition().equals(origin), v.onGround());
    }

    static BlockPos job(Villager v, ServerLevel level) {
        var job = v.getBrain().getMemory(MemoryModuleType.JOB_SITE).orElse(null);
        return job != null && job.dimension().equals(level.dimension()) &&
                job.pos().closerToCenterThan(v.position(),1.73) ? job.pos() : null;
    }

    static String problem(Settings s, Villager v, ServerLevel level) {
        if (v.isNoAi() || !v.isAlive()) return "AI disabled or dead";
        if (v.isBaby()) return "baby";
        var profession = v.getVillagerData().profession();
        if (profession.is(VillagerProfession.NONE) || profession.is(VillagerProfession.NITWIT))
            return "no working profession";
        if (v.isTrading()) return "trading";
        var danger = hazard(v,v.blockPosition());
        if (danger != null) return danger.name();
        var brain = v.getBrain();
        if (brain.isActive(Activity.PANIC) || brain.hasMemoryValue(MemoryModuleType.HURT_BY) ||
                brain.hasMemoryValue(MemoryModuleType.NEAREST_HOSTILE)) return "panic or recent danger";
        if (level.isRaided(v.blockPosition()) || brain.isActive(Activity.RAID) ||
                brain.isActive(Activity.PRE_RAID)) return "raid";
        var site = job(v,level);
        if (site == null || !level.hasChunkAt(site) || !level.getPoiManager().exists(site,
                poi -> profession.value().heldJobSite().test(poi))) return "missing or distant workstation";
        return Sleep.protection(s,farmer(v),brain.hasMemoryValue(MemoryModuleType.HOME),
                s.keepFoodCarriersAwake && food(v),exempt(s,level,v.blockPosition()));
    }

    static Set<Cell.Foot> cell(ServerLevel level, BlockPos p, int limit) {
        return Cell.collect((x,y,z) -> {
            BlockPos pos = new BlockPos(x,y,z);
            if (!level.hasChunkAt(pos)) return Cell.Shape.UNKNOWN;
            var state = level.getBlockState(pos);
            if (!state.getFluidState().isEmpty()) return Cell.Shape.UNKNOWN;
            if (state.getBlock() instanceof DoorBlock || state.getBlock() instanceof FenceGateBlock)
                return Cell.Shape.CLEAR;
            if (state.getCollisionShape(level,pos).isEmpty()) return Cell.Shape.CLEAR;
            return state.isCollisionShapeFullBlock(level,pos) ? Cell.Shape.SOLID : Cell.Shape.PARTIAL;
        },new Cell.Foot(p.getX(),p.getY(),p.getZ()),limit);
    }

    static void work(ServerLevel level, Villager v) {
        var brain = v.getBrain();
        long now = level.getGameTime();
        brain.updateActivityFromSchedule(level.getDayTime(),now);
        if (!brain.isActive(Activity.WORK) || !v.getRandom().nextBoolean() || job(v,level) == null) return;
        brain.setMemory(MemoryModuleType.LAST_WORKED_AT_POI,now);
        v.playWorkSound();
        if (v.shouldRestock()) v.restock();
    }
}
