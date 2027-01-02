package dev.liskov.extras.frames;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.liskov.extras.mixin.ItemFrameAccessor;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.permissions.PermissionProviderCheck;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * {@code /liskov frame invisible|visible|fix|unfix}: edits the item frame (or glow item frame)
 * the player is looking at. Only the vanilla {@code Invisible} and {@code Fixed} entity flags are
 * changed, so the result is saved with the world and survives removing Liskov.
 *
 * <p>{@code invisible}/{@code visible} are open to every player who may build, limited to their
 * own entity reach. {@code fix}/{@code unfix} are gamemaster-only, because a fixed frame cannot
 * be broken in survival.
 */
public final class ItemFrameCommands {
    private static final String PREFIX = "[Liskov Frames] ";

    private ItemFrameCommands() {}

    public static void registerCommands(LiteralArgumentBuilder<CommandSourceStack> liskovRoot) {
        liskovRoot.then(Commands.literal("frame")
                .then(Commands.literal("invisible").executes(ctx -> setInvisible(ctx, true)))
                .then(Commands.literal("visible").executes(ctx -> setInvisible(ctx, false)))
                .then(Commands.literal("fix")
                        .requires(OP)
                        .executes(ctx -> setFixed(ctx, true)))
                .then(Commands.literal("unfix")
                        .requires(OP)
                        .executes(ctx -> setFixed(ctx, false))));
    }

    private static int setInvisible(CommandContext<CommandSourceStack> ctx, boolean invisible)
            throws CommandSyntaxException {
        CommandSourceStack src = ctx.getSource();
        ServerPlayer player = src.getPlayerOrException();
        if (!player.mayBuild() && !sourceIsOp(src)) {
            src.sendFailure(Component.literal(PREFIX + "You can't edit item frames in this game mode."));
            return 0;
        }
        ItemFrame frame = findTargetFrame(player);
        if (frame == null) return noFrame(src);
        String state = invisible ? "invisible" : "visible";
        if (frame.isInvisible() == invisible) {
            src.sendSuccess(() -> Component.literal(PREFIX + "Item frame is already " + state + "."), false);
            return 0;
        }
        frame.setInvisible(invisible);
        frame.playSound(frame.getRotateItemSound(), 1.0F, 1.0F);
        src.sendSuccess(() -> Component.literal(PREFIX + "Item frame is now " + state + "."), false);
        return 1;
    }

    private static int setFixed(CommandContext<CommandSourceStack> ctx, boolean fixed)
            throws CommandSyntaxException {
        CommandSourceStack src = ctx.getSource();
        ServerPlayer player = src.getPlayerOrException();
        ItemFrame frame = findTargetFrame(player);
        if (frame == null) return noFrame(src);
        ItemFrameAccessor access = (ItemFrameAccessor) frame;
        String state = fixed ? "fixed" : "unfixed";
        if (access.liskov$isFixed() == fixed) {
            src.sendSuccess(() -> Component.literal(PREFIX + "Item frame is already " + state + "."), false);
            return 0;
        }
        access.liskov$setFixed(fixed);
        frame.playSound(frame.getRotateItemSound(), 1.0F, 1.0F);
        src.sendSuccess(() -> Component.literal(PREFIX + "Item frame is now " + state + "."), true);
        return 1;
    }

    private static int noFrame(CommandSourceStack src) {
        src.sendFailure(Component.literal(PREFIX + "Look at an item frame within reach."));
        return 0;
    }

    /**
     * Returns the item frame under the player's crosshair within entity reach, or {@code null}.
     * The ray stops at the first block outline, so frames behind walls cannot be targeted.
     */
    static ItemFrame findTargetFrame(ServerPlayer player) {
        double range = player.entityInteractionRange();
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getViewVector(1.0F);
        Vec3 end = eye.add(look.scale(range));

        HitResult blockHit = player.level().clip(
                new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        double maxDistSq = range * range;
        if (blockHit.getType() != HitResult.Type.MISS) {
            end = blockHit.getLocation();
            maxDistSq = eye.distanceToSqr(end);
        }

        AABB search = player.getBoundingBox().expandTowards(look.scale(range)).inflate(1.0);
        EntityHitResult hit = ProjectileUtil.getEntityHitResult(player, eye, end, search,
                e -> e instanceof ItemFrame && !e.isRemoved(), maxDistSq);
        return hit != null && hit.getEntity() instanceof ItemFrame frame ? frame : null;
    }

    /** Commands are sent to clients as data since 26.4, so {@code requires} needs this instead of a predicate. */
    private static final PermissionProviderCheck<CommandSourceStack> OP = Commands.hasPermission(
            new PermissionCheck.Require(new Permission.HasCommandLevel(PermissionLevel.GAMEMASTERS)));

    private static boolean sourceIsOp(CommandSourceStack src) {
        return src.permissions().hasPermission(new Permission.HasCommandLevel(PermissionLevel.GAMEMASTERS));
    }
}
