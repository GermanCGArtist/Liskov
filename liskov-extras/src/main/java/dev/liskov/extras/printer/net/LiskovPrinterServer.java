package dev.liskov.extras.printer.net;

import net.minecraft.commands.arguments.BooleanArgument;
import net.minecraft.commands.arguments.DoubleArgument;
import net.minecraft.commands.arguments.IntegerArgument;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.liskov.extras.printer.core.PrinterConfig;
import dev.liskov.extras.printer.net.PrinterPayloads.PrinterAckS2C;
import dev.liskov.extras.printer.net.PrinterPayloads.PrinterBatchC2S;
import dev.liskov.extras.printer.net.PrinterPayloads.PrinterCapsS2C;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.permissions.PermissionProviderCheck;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side lifecycle, rate-limiting, capability sync, and {@code /liskov printer} command handler.
 */
public final class LiskovPrinterServer {
    private static final Logger LOG = LoggerFactory.getLogger("liskov-printer-server");
    private static final LiskovPrinterServer INSTANCE = new LiskovPrinterServer();

    private volatile MinecraftServer server;
    private volatile Path configPath;
    private volatile PrinterConfig config;
    private final Map<UUID, Integer> placedThisTick = new ConcurrentHashMap<>();

    private LiskovPrinterServer() {}

    public static LiskovPrinterServer get() {
        return INSTANCE;
    }

    public void init() {
        ServerLifecycleEvents.SERVER_STARTED.register(srv -> {
            this.server = srv;
            this.configPath = srv.getWorldPath(LevelResource.ROOT).resolve("liskov").resolve("printer.json");
            try {
                this.config = PrinterConfig.loadOrCreate(this.configPath);
                LOG.info("[Liskov Printer] Config ready (enabled={}, maxBlocksPerTick={}, maxReach={})",
                        config.enabled, config.maxBlocksPerTick, config.maxReach);
            } catch (IOException e) {
                LOG.error("[Liskov Printer] Failed loading printer.json, using defaults", e);
                this.config = new PrinterConfig();
            }
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(srv -> {
            this.server = null;
            this.config = null;
            this.configPath = null;
            this.placedThisTick.clear();
        });

        ServerTickEvents.START_SERVER_TICK.register(srv -> placedThisTick.clear());

        ServerPlayConnectionEvents.JOIN.register((handler, sender, srv) -> sendCaps(handler.getPlayer()));

        ServerPlayNetworking.registerGlobalReceiver(PrinterBatchC2S.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            MinecraftServer srv = context.server();
            srv.execute(() -> handleBatch(player, payload));
        });
    }

    private void handleBatch(ServerPlayer player, PrinterBatchC2S batch) {
        PrinterConfig cfg = this.config;
        if (cfg == null) return;
        boolean allowed = cfg.isPlayerAllowed(player.getUUID().toString(), isOp(player));
        if (!allowed) {
            sendCaps(player);
            return;
        }
        int used = placedThisTick.getOrDefault(player.getUUID(), 0);
        int remaining = Math.max(0, cfg.maxBlocksPerTick - used);
        PrinterAckS2C ack = ServerPrinterEngine.processBatch(player, cfg, batch, remaining);
        int delta = ack.placedCount() + ack.stateFixedCount();
        if (delta > 0) {
            placedThisTick.put(player.getUUID(), used + delta);
        }
        if (ServerPlayNetworking.canSend(player, PrinterAckS2C.TYPE)) {
            ServerPlayNetworking.send(player, ack);
        }
    }

    public void sendCaps(ServerPlayer player) {
        PrinterConfig cfg = this.config;
        if (cfg == null || player == null) return;
        if (!ServerPlayNetworking.canSend(player, PrinterCapsS2C.TYPE)) return;
        boolean allowed = cfg.isPlayerAllowed(player.getUUID().toString(), isOp(player));
        ServerPlayNetworking.send(player, new PrinterCapsS2C(
                cfg.enabled,
                allowed,
                cfg.maxBlocksPerTick,
                cfg.maxReach,
                cfg.allowAirPlace,
                cfg.allowStateFix,
                cfg.allowShulkerPull,
                cfg.allowToolConversions,
                cfg.allowSignTextCopy
        ));
    }

    public void broadcastCaps() {
        MinecraftServer srv = this.server;
        if (srv == null) return;
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            sendCaps(p);
        }
    }

    public void registerCommands(LiteralArgumentBuilder<CommandSourceStack> liskovRoot) {
        liskovRoot.then(Commands.literal("printer")
                .then(Commands.literal("status").executes(ctx -> {
                    PrinterConfig cfg = this.config;
                    if (cfg == null) return 0;
                    boolean op = sourceIsOp(ctx.getSource());
                    boolean allowed = ctx.getSource().getEntity() instanceof ServerPlayer sp
                            ? cfg.isPlayerAllowed(sp.getUUID().toString(), op) : cfg.enabled;
                    ctx.getSource().sendSuccess(() -> Component.literal(
                            "[Liskov Printer] enabled=" + cfg.enabled
                                    + ", allowed=" + allowed
                                    + ", maxBlocksPerTick=" + cfg.maxBlocksPerTick
                                    + ", maxReach=" + cfg.maxReach
                                    + ", shulkerPull=" + cfg.allowShulkerPull
                                    + ", allowlistOnly=" + cfg.allowlistOnly), false);
                    return 1;
                }))
                .then(Commands.literal("enable")
                        .requires(OP)
                        .executes(ctx -> updateConfig(ctx.getSource(), cfg -> cfg.enabled = true,
                                "[Liskov Printer] Server-side printer enabled.")))
                .then(Commands.literal("disable")
                        .requires(OP)
                        .executes(ctx -> updateConfig(ctx.getSource(), cfg -> cfg.enabled = false,
                                "[Liskov Printer] Server-side printer disabled.")))
                .then(Commands.literal("speed")
                        .requires(OP)
                        .then(Commands.argument("blocksPerTick",
                                        IntegerArgument.integer(PrinterConfig.MIN_BLOCKS_PER_TICK, PrinterConfig.MAX_BLOCKS_PER_TICK_CAP))
                                .executes(ctx -> {
                                    int v = IntegerArgument.getInteger(ctx, "blocksPerTick");
                                    return updateConfig(ctx.getSource(), cfg -> cfg.maxBlocksPerTick = v,
                                            "[Liskov Printer] Max speed set to " + v + " blocks/tick.");
                                })))
                .then(Commands.literal("reach")
                        .requires(OP)
                        .then(Commands.argument("blocks",
                                        DoubleArgument.doubleArg(PrinterConfig.MIN_REACH, PrinterConfig.MAX_REACH_CAP))
                                .executes(ctx -> {
                                    double v = DoubleArgument.getDouble(ctx, "blocks");
                                    return updateConfig(ctx.getSource(), cfg -> cfg.maxReach = v,
                                            "[Liskov Printer] Max reach set to " + v + " blocks.");
                                })))
                .then(Commands.literal("allowlist")
                        .requires(OP)
                        .then(Commands.argument("only", BooleanArgument.bool())
                                .executes(ctx -> {
                                    boolean v = BooleanArgument.getBool(ctx, "only");
                                    return updateConfig(ctx.getSource(), cfg -> cfg.allowlistOnly = v,
                                            "[Liskov Printer] Allowlist mode = " + v);
                                })))
                .then(Commands.literal("shulker")
                        .requires(OP)
                        .then(Commands.argument("enabled", BooleanArgument.bool())
                                .executes(ctx -> {
                                    boolean v = BooleanArgument.getBool(ctx, "enabled");
                                    return updateConfig(ctx.getSource(), cfg -> cfg.allowShulkerPull = v,
                                            "[Liskov Printer] Taking from Shulker Boxes = " + v);
                                })))
                .then(Commands.literal("allow")
                        .requires(OP)
                        .then(Commands.argument("player", EntityArgument.player()).executes(ctx -> {
                            ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                            String uuid = target.getUUID().toString();
                            return updatePlayerAccess(ctx.getSource(), target, cfg -> {
                                cfg.deniedUuids.remove(uuid);
                                cfg.allowedUuids.add(uuid);
                            }, "[Liskov Printer] Allowed " + target.getGameProfile().name());
                        })))
                .then(Commands.literal("deny")
                        .requires(OP)
                        .then(Commands.argument("player", EntityArgument.player()).executes(ctx -> {
                            ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                            String uuid = target.getUUID().toString();
                            return updatePlayerAccess(ctx.getSource(), target, cfg -> {
                                cfg.allowedUuids.remove(uuid);
                                cfg.deniedUuids.add(uuid);
                            }, "[Liskov Printer] Denied " + target.getGameProfile().name());
                        })))
                .then(Commands.literal("reset")
                        .requires(OP)
                        .then(Commands.argument("player", EntityArgument.player()).executes(ctx -> {
                            ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                            String uuid = target.getUUID().toString();
                            return updatePlayerAccess(ctx.getSource(), target, cfg -> {
                                cfg.allowedUuids.remove(uuid);
                                cfg.deniedUuids.remove(uuid);
                            }, "[Liskov Printer] Reset access overrides for " + target.getGameProfile().name());
                        }))));
    }

    private int updateConfig(CommandSourceStack src, java.util.function.Consumer<PrinterConfig> mutator, String msg) {
        PrinterConfig cfg = this.config;
        if (cfg == null) return 0;
        mutator.accept(cfg);
        cfg.sanitize();
        saveQuietly(cfg);
        broadcastCaps();
        src.sendSuccess(() -> Component.literal(msg), true);
        return 1;
    }

    private int updatePlayerAccess(
            CommandSourceStack src,
            ServerPlayer target,
            java.util.function.Consumer<PrinterConfig> mutator,
            String msg
    ) {
        PrinterConfig cfg = this.config;
        if (cfg == null) return 0;
        mutator.accept(cfg);
        cfg.sanitize();
        saveQuietly(cfg);
        sendCaps(target);
        src.sendSuccess(() -> Component.literal(msg), true);
        return 1;
    }

    private void saveQuietly(PrinterConfig cfg) {
        Path p = this.configPath;
        if (p == null) return;
        try {
            cfg.save(p);
        } catch (IOException e) {
            LOG.warn("[Liskov Printer] Failed saving printer.json", e);
        }
    }

    private static boolean isOp(ServerPlayer player) {
        return player != null && player.createCommandSourceStack().permissions()
                .hasPermission(new Permission.HasCommandLevel(PermissionLevel.GAMEMASTERS));
    }

    /** Commands are sent to clients as data since 26.4, so {@code requires} needs this instead of a predicate. */
    private static final PermissionProviderCheck<CommandSourceStack> OP = Commands.hasPermission(
            new PermissionCheck.Require(new Permission.HasCommandLevel(PermissionLevel.GAMEMASTERS)));

    private static boolean sourceIsOp(CommandSourceStack src) {
        return src.permissions().hasPermission(new Permission.HasCommandLevel(PermissionLevel.GAMEMASTERS));
    }
}
