package dev.liskov.extras.villagers.mixin;

import dev.liskov.extras.villagers.VillagerSleep;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.entity.raid.Raids;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Raids.class)
abstract class RaidsMixin {
    @Inject(method = "createOrExtendRaid", at = @At("RETURN"))
    private void liskov$raid(ServerPlayer player, BlockPos pos, CallbackInfoReturnable<Raid> cir) {
        VillagerSleep.onRaid(player.level(), cir.getReturnValue());
    }
}
