package dev.liskov.extras.villagers.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.liskov.extras.villagers.Sleep;
import dev.liskov.extras.villagers.VillagerSleep;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Villager.class)
abstract class VillagerMixin implements VillagerSleep.Sleeper {
    @Unique private Sleep liskov$sleep;

    @Override
    public Sleep liskov$sleep() {
        if (liskov$sleep == null) liskov$sleep = new Sleep();
        return liskov$sleep;
    }

    @Invoker("customServerAiStep")
    public abstract void liskov$step(ServerLevel level);

    @WrapWithCondition(method = "customServerAiStep", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/ai/Brain;tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V"))
    private boolean liskov$brain(Brain<?> brain, ServerLevel level, LivingEntity body) {
        return VillagerSleep.tickBrain(level, (Villager) (Object) this);
    }

    @Inject(method = "mobInteract", at = @At("HEAD"))
    private void liskov$interact(Player player, InteractionHand hand, CallbackInfoReturnable<InteractionResult> cir) {
        VillagerSleep.onInteract((Villager) (Object) this);
    }

    @Inject(method = "pickUpItem", at = @At("HEAD"))
    private void liskov$pickUp(ServerLevel level, ItemEntity item, CallbackInfo ci) {
        VillagerSleep.onPickUp((Villager) (Object) this);
    }
}
