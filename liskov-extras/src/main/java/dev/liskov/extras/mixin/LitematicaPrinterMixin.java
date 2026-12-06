package dev.liskov.extras.mixin;

import dev.liskov.extras.printer.net.LiskovPrinterClient;
import dev.liskov.extras.printer.net.LitematicaPrinterBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Intercepts {@code litematica_printer}'s {@code Printer.onGameTick()} when Liskov's per-client
 * server-side printer is active, clearing any pending client-side click queue, routing placement
 * through Liskov's batched exact-BlockState placer, and returning {@code false} to terminate
 * {@code MixinClientPlayerEntity}'s 10x client-click loop.
 */
@Mixin(targets = "me.aleksilassila.litematica.printer.Printer", remap = false)
public abstract class LitematicaPrinterMixin {
    @Inject(method = "onGameTick", at = @At("HEAD"), cancellable = true, require = 0)
    private void liskov$interceptServerPrinterTick(CallbackInfoReturnable<Boolean> cir) {
        LiskovPrinterClient client = LiskovPrinterClient.get();
        if (client.isEffectivelyActive()) {
            LitematicaPrinterBridge.clearPendingActions(this);
            client.onPrinterTickHook();
            cir.setReturnValue(false);
        }
    }
}
