package dev.liskov.extras.villagers.mixin;

import dev.liskov.extras.villagers.VillagerSleep;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BellBlockEntity.class)
abstract class BellBlockEntityMixin {
    @Inject(method = "updateEntities", at = @At("RETURN"))
    private void liskov$rung(CallbackInfo ci) {
        BlockEntity bell = (BlockEntity) (Object) this;
        VillagerSleep.onBell(bell.getLevel(), bell.getBlockPos());
    }
}
