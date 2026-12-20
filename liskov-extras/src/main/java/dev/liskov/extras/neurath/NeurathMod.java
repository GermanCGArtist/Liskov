package dev.liskov.extras.neurath;

import dev.liskov.extras.neurath.core.NeurathServerConfig;
import dev.liskov.extras.neurath.net.ServerShareManager;
import dev.liskov.extras.neurath.net.ServerSpectateManager;
import dev.liskov.extras.neurath.net.SpectateCommands;
import dev.liskov.extras.neurath.net.SpectatePayload;
import dev.liskov.extras.neurath.net.TransitSharePayload;
import dev.liskov.net.LiskovNetMod;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Common initializer for merged Neurath transit &amp; Spectate inside {@code liskov-extras}.
 * Registers {@code neurath:spectate} and {@code neurath:share} payloads, top-level
 * {@code /spectate} / {@code /return} commands, {@code /liskov spectate} admin subcommands,
 * and manages server-side Spectate anchors and direct diagram sharing.
 */
public final class NeurathMod implements ModInitializer {
    public static final String MOD_ID = "neurath";
    public static final Logger LOG = LoggerFactory.getLogger(MOD_ID);

    private static final NeurathMod INSTANCE = new NeurathMod();
    private volatile ServerSpectateManager spectateManager;
    private final ServerShareManager shareManager = new ServerShareManager();

    public static void initCommon() {
        INSTANCE.onInitialize();
    }

    @Override
    public void onInitialize() {
        PayloadTypeRegistry.serverboundPlay().register(SpectatePayload.TYPE, SpectatePayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SpectatePayload.TYPE, SpectatePayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(TransitSharePayload.TYPE, TransitSharePayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(TransitSharePayload.TYPE, TransitSharePayload.CODEC);

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                SpectateCommands.registerTopLevel(dispatcher, () -> spectateManager));
        LiskovNetMod.registerSubcommand(root ->
                SpectateCommands.registerLiskovSubcommand(root, () -> spectateManager, NeurathMod::loadServerConfig));

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            try {
                Path dir = server.getWorldPath(LevelResource.ROOT).resolve(MOD_ID);
                ServerSpectateManager mgr = new ServerSpectateManager(dir);
                mgr.setConfig(loadServerConfig());
                spectateManager = mgr;
                LOG.info("[Neurath] Server Spectate manager ready at {}", dir);
            } catch (IOException e) {
                LOG.error("[Neurath] Failed to initialize ServerSpectateManager", e);
            }
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> spectateManager = null);

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerSpectateManager mgr = spectateManager;
            if (mgr != null) {
                mgr.onPlayerJoin(handler.getPlayer());
            }
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
                shareManager.onPlayerDisconnect(handler.getPlayer().getUUID()));

        ServerPlayNetworking.registerGlobalReceiver(SpectatePayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> {
                ServerSpectateManager mgr = spectateManager;
                if (mgr != null) {
                    mgr.handlePacket(server, player, payload);
                }
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(TransitSharePayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> shareManager.handlePacket(server, player, payload));
        });
    }

    private static NeurathServerConfig loadServerConfig() {
        Path dir = FabricLoader.getInstance().getConfigDir();
        try {
            NeurathServerConfig cfg = NeurathServerConfig.loadOrCreate(dir);
            LOG.info("[Neurath] Access: spectate={}, teleport={}, opLevel={}, permissionNodes={}",
                    cfg.spectate.mode(), cfg.teleport.mode(), cfg.clampedOpLevel(), cfg.usePermissionNodes);
            return cfg;
        } catch (Exception e) {
            LOG.error("[Neurath] Could not read {}; using defaults (OP only)",
                    dir.resolve(NeurathServerConfig.FILE_NAME), e);
            return new NeurathServerConfig();
        }
    }
}
