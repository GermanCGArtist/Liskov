package dev.liskov.extras.mixin;

import net.minecraft.world.entity.decoration.ItemFrame;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Exposes the vanilla {@code ItemFrame.fixed} flag (saved as the {@code Fixed} NBT tag), which
 * has no public setter. Only vanilla state is touched, so frames stay fixed without Liskov.
 */
@Mixin(ItemFrame.class)
public interface ItemFrameAccessor {
    @Accessor("fixed")
    boolean liskov$isFixed();

    @Accessor("fixed")
    void liskov$setFixed(boolean fixed);
}
