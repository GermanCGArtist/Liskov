package dev.liskov.extras.villagers.mixin;

import dev.liskov.extras.villagers.VillagerSleep;
import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemEntity.class)
abstract class ItemEntityMixin {
    @Inject(method = "tick", at = @At("RETURN"))
    private void liskov$item(CallbackInfo ci) {
        VillagerSleep.onItemTick((ItemEntity) (Object) this);
    }
}
