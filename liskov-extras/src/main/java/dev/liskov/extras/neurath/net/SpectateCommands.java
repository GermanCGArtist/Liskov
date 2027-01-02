package dev.liskov.extras.neurath.net;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.arguments.DoubleArgument;
import net.minecraft.commands.arguments.FloatArgument;
import net.minecraft.commands.arguments.StringArgument;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import dev.liskov.extras.neurath.core.NeurathServerConfig;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.permissions.PermissionProviderCheck;

import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Exposes Neurath Spectate as server-side commands so players without the client mod installed
 * can use it directly:
 * <ul>
 *   <li>{@code /spectate} — toggle in-place Spectate / return to saved anchor</li>
 *   <li>{@code /spectate return} or {@code /return} — return to saved anchor</li>
 *   <li>{@code /spectate speed <1.0..6.0>} — adjust spectator fly speed</li>
 *   <li>{@code /spectate <player>} — hop to an online player in spectator mode</li>
 *   <li>{@code /spectate <x> <y> <z> [dimension]} — hop to coordinates in spectator mode</li>
 * </ul>
 * Also registers OP administration under {@code /liskov spectate ...}.
 */
public final class SpectateCommands {
    private SpectateCommands() {}

    public static void registerTopLevel(
            CommandDispatcher<CommandSourceStack> dispatcher,
            Supplier<ServerSpectateManager> managerSupplier
    ) {
        dispatcher.register(Commands.literal("spectate")
                .executes(ctx -> toggle(ctx, managerSupplier))
                .then(Commands.literal("return")
                        .executes(ctx -> doReturn(ctx, managerSupplier)))
                .then(Commands.literal("speed")
                        .then(Commands.argument("multiplier", FloatArgument.floatArg(1.0f, 6.0f))
                                .executes(ctx -> doSpeed(ctx, managerSupplier, FloatArgument.getFloat(ctx, "multiplier")))))
                .then(Commands.argument("x", DoubleArgument.doubleArg())
                        .then(Commands.argument("y", DoubleArgument.doubleArg())
                                .then(Commands.argument("z", DoubleArgument.doubleArg())
                                        .executes(ctx -> doCoords(ctx, managerSupplier,
                                                DoubleArgument.getDouble(ctx, "x"),
                                                DoubleArgument.getDouble(ctx, "y"),
                                                DoubleArgument.getDouble(ctx, "z"),
                                                null))
                                        .then(Commands.argument("dimension", StringArgument.greedyString())
                                                .executes(ctx -> doCoords(ctx, managerSupplier,
                                                        DoubleArgument.getDouble(ctx, "x"),
                                                        DoubleArgument.getDouble(ctx, "y"),
                                                        DoubleArgument.getDouble(ctx, "z"),
                                                        StringArgument.getString(ctx, "dimension")))))))
                .then(Commands.argument("player", EntityArgument.player())
                        .executes(ctx -> doPlayer(ctx, managerSupplier, EntityArgument.getPlayer(ctx, "player")))));

        dispatcher.register(Commands.literal("return")
                .executes(ctx -> doReturn(ctx, managerSupplier)));
    }

    public static void registerLiskovSubcommand(
            LiteralArgumentBuilder<CommandSourceStack> root,
            Supplier<ServerSpectateManager> managerSupplier,
            Supplier<NeurathServerConfig> reloadConfig
    ) {
        root.then(Commands.literal("spectate")
                .executes(ctx -> toggle(ctx, managerSupplier))
                .then(Commands.literal("return")
                        .executes(ctx -> doReturn(ctx, managerSupplier)))
                .then(Commands.literal("status")
                        .requires(OP)
                        .executes(ctx -> doStatus(ctx, managerSupplier)))
                .then(Commands.literal("reload")
                        .requires(OP)
                        .executes(ctx -> {
                            ServerSpectateManager mgr = managerSupplier.get();
                            if (mgr == null) {
                                ctx.getSource().sendFailure(Component.literal("[Spectate] Manager not ready."));
                                return 0;
                            }
                            NeurathServerConfig cfg = reloadConfig.get();
                            mgr.setConfig(cfg);
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "[Spectate] Reloaded config: spectate=" + cfg.spectate.mode()
                                            + ", teleport=" + cfg.teleport.mode()
                                            + ", opLevel=" + cfg.clampedOpLevel()), true);
                            return 1;
                        }))
                .then(Commands.literal("access")
                        .requires(OP)
                        .then(Commands.argument("feature", StringArgument.word())
                                .then(Commands.argument("mode", StringArgument.word())
                                        .executes(ctx -> doSetAccess(ctx, managerSupplier,
                                                StringArgument.getString(ctx, "feature"),
                                                StringArgument.getString(ctx, "mode"))))))
                .then(Commands.literal("allow")
                        .requires(OP)
                        .then(Commands.argument("feature", StringArgument.word())
                                .then(Commands.argument("op", StringArgument.word())
                                        .then(Commands.argument("player", StringArgument.word())
                                                .executes(ctx -> doAllow(ctx, managerSupplier,
                                                        StringArgument.getString(ctx, "feature"),
                                                        StringArgument.getString(ctx, "op"),
                                                        StringArgument.getString(ctx, "player"))))))));
    }

    /** Commands are sent to clients as data since 26.4, so {@code requires} needs this instead of a predicate. */
    private static final PermissionProviderCheck<CommandSourceStack> OP = Commands.hasPermission(
            new PermissionCheck.Require(new Permission.HasCommandLevel(PermissionLevel.byId(2))));

    private static boolean isOp(CommandSourceStack src) {
        return src.permissions().hasPermission(new Permission.HasCommandLevel(PermissionLevel.byId(2)));
    }

    private static int toggle(CommandContext<CommandSourceStack> ctx, Supplier<ServerSpectateManager> managerSupplier) {
        ServerSpectateManager mgr = managerSupplier.get();
        ServerPlayer player = ctx.getSource().getPlayer();
        if (mgr == null || player == null) {
            ctx.getSource().sendFailure(Component.literal("[Spectate] Player/manager unavailable."));
            return 0;
        }
        if (mgr.hasActiveAnchor(player)) {
            mgr.returnCommand(ctx.getSource().getServer(), player);
            ctx.getSource().sendSuccess(() -> Component.literal("[Spectate] Returned to saved position."), false);
            return 1;
        }
        String err = mgr.checkSpectateAccess(player);
        if (err != null) {
            ctx.getSource().sendFailure(Component.literal("[Spectate] " + err));
            return 0;
        }
        mgr.toggleInPlaceCommand(ctx.getSource().getServer(), player);
        ctx.getSource().sendSuccess(() -> Component.literal("[Spectate] Entered Spectate. Use /spectate or /return to go back."), false);
        return 1;
    }

    private static int doReturn(CommandContext<CommandSourceStack> ctx, Supplier<ServerSpectateManager> managerSupplier) {
        ServerSpectateManager mgr = managerSupplier.get();
        ServerPlayer player = ctx.getSource().getPlayer();
        if (mgr == null || player == null) return 0;
        if (!mgr.returnCommand(ctx.getSource().getServer(), player)) {
            ctx.getSource().sendFailure(Component.literal("[Spectate] You are not currently in Spectate."));
            return 0;
        }
        ctx.getSource().sendSuccess(() -> Component.literal("[Spectate] Returned to saved position."), false);
        return 1;
    }

    private static int doSpeed(CommandContext<CommandSourceStack> ctx, Supplier<ServerSpectateManager> managerSupplier, float mult) {
        ServerSpectateManager mgr = managerSupplier.get();
        ServerPlayer player = ctx.getSource().getPlayer();
        if (mgr == null || player == null) return 0;
        String err = mgr.setSpeedCommand(player, mult);
        if (err != null) {
            ctx.getSource().sendFailure(Component.literal("[Spectate] " + err));
            return 0;
        }
        ctx.getSource().sendSuccess(() -> Component.literal(String.format(Locale.ROOT, "[Spectate] Speed set to %.1fx.", mult)), false);
        return 1;
    }

    private static int doPlayer(CommandContext<CommandSourceStack> ctx, Supplier<ServerSpectateManager> managerSupplier, ServerPlayer target) {
        ServerSpectateManager mgr = managerSupplier.get();
        ServerPlayer player = ctx.getSource().getPlayer();
        if (mgr == null || player == null) return 0;
        String err = mgr.hopToPlayerCommand(player, target);
        if (err != null) {
            ctx.getSource().sendFailure(Component.literal("[Spectate] " + err));
            return 0;
        }
        ctx.getSource().sendSuccess(() -> Component.literal("[Spectate] Spectating " + target.getGameProfile().name() + " (/return to go back)."), false);
        return 1;
    }

    private static int doCoords(
            CommandContext<CommandSourceStack> ctx,
            Supplier<ServerSpectateManager> managerSupplier,
            double x, double y, double z, String dim
    ) {
        ServerSpectateManager mgr = managerSupplier.get();
        ServerPlayer player = ctx.getSource().getPlayer();
        if (mgr == null || player == null) return 0;
        String err = mgr.hopToCoordsCommand(ctx.getSource().getServer(), player, x, y, z, dim);
        if (err != null) {
            ctx.getSource().sendFailure(Component.literal("[Spectate] " + err));
            return 0;
        }
        ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                Locale.ROOT, "[Spectate] Hopped to %.0f, %.0f, %.0f (/return to go back).", x, y, z)), false);
        return 1;
    }

    private static int doStatus(CommandContext<CommandSourceStack> ctx, Supplier<ServerSpectateManager> managerSupplier) {
        ServerSpectateManager mgr = managerSupplier.get();
        if (mgr == null) {
            ctx.getSource().sendFailure(Component.literal("[Spectate] Manager not ready."));
            return 0;
        }
        NeurathServerConfig cfg = mgr.config();
        ctx.getSource().sendSuccess(() -> Component.literal(
                "[Spectate] spectate=" + cfg.spectate.mode()
                        + " (allowlist=" + cfg.spectate.allowlist.size() + ")"
                        + ", teleport=" + cfg.teleport.mode()
                        + " (allowlist=" + cfg.teleport.allowlist.size() + ")"
                        + ", opLevel=" + cfg.clampedOpLevel()
                        + ", activeAnchors=" + mgr.activeAnchorCount()), false);
        return 1;
    }

    private static int doSetAccess(
            CommandContext<CommandSourceStack> ctx,
            Supplier<ServerSpectateManager> managerSupplier,
            String feature,
            String modeRaw
    ) {
        ServerSpectateManager mgr = managerSupplier.get();
        if (mgr == null) return 0;
        String mode = modeRaw.trim().toLowerCase(Locale.ROOT);
        if (!mode.equals("op") && !mode.equals("allowlist") && !mode.equals("everyone")) {
            ctx.getSource().sendFailure(Component.literal("[Spectate] Mode must be: op, allowlist, or everyone."));
            return 0;
        }
        NeurathServerConfig cfg = mgr.config();
        NeurathServerConfig.Rule rule = pickRule(cfg, feature);
        if (rule == null) {
            ctx.getSource().sendFailure(Component.literal("[Spectate] Feature must be: spectate or teleport."));
            return 0;
        }
        rule.access = mode;
        return saveConfig(ctx, cfg, "[Spectate] Set " + feature.toLowerCase(Locale.ROOT) + " access to " + mode + ".");
    }

    private static int doAllow(
            CommandContext<CommandSourceStack> ctx,
            Supplier<ServerSpectateManager> managerSupplier,
            String feature,
            String op,
            String subject
    ) {
        ServerSpectateManager mgr = managerSupplier.get();
        if (mgr == null) return 0;
        NeurathServerConfig cfg = mgr.config();
        NeurathServerConfig.Rule rule = pickRule(cfg, feature);
        if (rule == null) {
            ctx.getSource().sendFailure(Component.literal("[Spectate] Feature must be: spectate or teleport."));
            return 0;
        }
        String cleanOp = op.trim().toLowerCase(Locale.ROOT);
        if (cleanOp.equals("add")) {
            if (rule.allowlist.stream().noneMatch(e -> e.equalsIgnoreCase(subject))) {
                rule.allowlist.add(subject);
            }
            return saveConfig(ctx, cfg, "[Spectate] Added '" + subject + "' to " + feature + " allowlist.");
        } else if (cleanOp.equals("remove")) {
            rule.allowlist.removeIf(e -> e.equalsIgnoreCase(subject));
            return saveConfig(ctx, cfg, "[Spectate] Removed '" + subject + "' from " + feature + " allowlist.");
        }
        ctx.getSource().sendFailure(Component.literal("[Spectate] Action must be: add or remove."));
        return 0;
    }

    private static NeurathServerConfig.Rule pickRule(NeurathServerConfig cfg, String feature) {
        return switch (feature.trim().toLowerCase(Locale.ROOT)) {
            case "spectate" -> cfg.spectate;
            case "teleport" -> cfg.teleport;
            default -> null;
        };
    }

    private static int saveConfig(CommandContext<CommandSourceStack> ctx, NeurathServerConfig cfg, String msg) {
        Path dir = FabricLoader.getInstance().getConfigDir();
        try {
            cfg.save(dir);
            ctx.getSource().sendSuccess(() -> Component.literal(msg), true);
            return 1;
        } catch (Exception e) {
            ctx.getSource().sendFailure(Component.literal("[Spectate] Failed saving config: " + e.getMessage()));
            return 0;
        }
    }
}
