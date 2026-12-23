package dev.liskov.extras.villagers.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.behavior.WorkAtPoi;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(WorkAtPoi.class)
public interface WorkAtPoiInvoker {
    @Invoker("start")
    void liskov$start(ServerLevel level, Villager body, long timestamp);
}
