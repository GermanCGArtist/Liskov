package dev.liskov.extras.villagers.mixin;

import dev.liskov.extras.villagers.VillagerSleep;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PoiManager.class)
abstract class PoiManagerMixin {
    @Inject(method = "add", at = @At("RETURN"))
    private void liskov$added(BlockPos pos, Holder<PoiType> type, CallbackInfoReturnable<PoiRecord> cir) {
        VillagerSleep.onPoiAdded((PoiManager) (Object) this, pos, type);
    }

    @Inject(method = "remove", at = @At("RETURN"))
    private void liskov$removed(BlockPos pos, CallbackInfo ci) {
        VillagerSleep.onPoiRemoved((PoiManager) (Object) this, pos);
    }

    @Inject(method = "release", at = @At("RETURN"))
    private void liskov$released(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        VillagerSleep.onPoiReleased((PoiManager) (Object) this, pos);
    }
}
