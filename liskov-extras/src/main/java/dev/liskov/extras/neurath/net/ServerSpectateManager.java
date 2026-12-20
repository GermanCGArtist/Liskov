package dev.liskov.extras.neurath.net;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import dev.liskov.core.LiskovPaths;
import dev.liskov.extras.neurath.core.NeurathServerConfig;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side Spectate manager: validates permissions, persists each player's original
 * non-spectator {@link SpectateAnchor} in {@code <world>/neurath/spectate-anchors.json},
 * executes cross-dimension teleports and gamemode switches, and syncs state back to the client.
 */
public final class ServerSpectateManager {
    private static final Logger LOG = LoggerFactory.getLogger("neurath-spectate");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type ANCHOR_MAP_TYPE = new TypeToken<Map<String, SpectateAnchor>>() {}.getType();

    private static final float VANILLA_FLY_SPEED = 0.05f;
    private static final float MIN_SPECTATOR_MULTIPLIER = 1.0f;
    private static final float MAX_SPECTATOR_MULTIPLIER = 6.0f;

    private final Path anchorFile;
    private final Map<UUID, SpectateAnchor> activeAnchors = new ConcurrentHashMap<>();
    private volatile NeurathServerConfig config = new NeurathServerConfig();

    public ServerSpectateManager(Path worldNeurathDir) throws IOException {
        Files.createDirectories(worldNeurathDir);
        this.anchorFile = worldNeurathDir.resolve("spectate-anchors.json");
        loadFromDisk();
    }

    public void setConfig(NeurathServerConfig config) {
        this.config = config == null ? new NeurathServerConfig() : config;
    }

    public NeurathServerConfig config() {
        return config;
    }

    public boolean hasActiveAnchor(ServerPlayer player) {
        return player != null && activeAnchors.containsKey(player.getUUID());
    }

    public int activeAnchorCount() {
        return activeAnchors.size();
    }

    /** Returns an error message if the player cannot enter/use Spectate right now, or {@code null} if allowed. */
    public String checkSpectateAccess(ServerPlayer player) {
        if (!canSpectate(player)) {
            return "You don't have permission to use Spectate on this server.";
        }
        if (player.gameMode() == GameType.SPECTATOR && !activeAnchors.containsKey(player.getUUID()) && !hasOpLevel(player)) {
            return "You are already in spectator mode outside of Neurath.";
        }
        return null;
    }

    /** Command helper: toggles in-place Spectate / returns to saved anchor. Returns status message. */
    public String toggleInPlaceCommand(MinecraftServer server, ServerPlayer player) {
        if (activeAnchors.containsKey(player.getUUID()) && player.gameMode() == GameType.SPECTATOR) {
            returnToAnchor(server, player);
            return "Returned from Spectate.";
        }
        String err = checkSpectateAccess(player);
        if (err != null) return null;
        enterInPlace(player, "In-Place Spectate", 0f);
        return "Entered Spectate (use /spectate or /return to go back).";
    }

    /** Command helper: returns to saved anchor if active. */
    public boolean returnCommand(MinecraftServer server, ServerPlayer player) {
        if (!activeAnchors.containsKey(player.getUUID())) {
            return false;
        }
        returnToAnchor(server, player);
        return true;
    }

    /** Command helper: enters Spectate (or hops if already spectating) to an online player. */
    public String hopToPlayerCommand(ServerPlayer player, ServerPlayer target) {
        if (target == null) return "Player not found or offline.";
        String err = checkSpectateAccess(player);
        if (err != null) return err;
        SpectateAnchor anchor = ensureAnchor(player);
        player.setGameMode(GameType.SPECTATOR);
        player.teleportTo(target.level(), target.getX(), target.getY(), target.getZ(),
                Set.of(), target.getYRot(), target.getXRot(), false);
        sendSync(player, true, anchor, target.getGameProfile().name());
        return null;
    }

    /** Command helper: enters Spectate (or hops if already spectating) to coordinates. */
    public String hopToCoordsCommand(MinecraftServer server, ServerPlayer player, double x, double y, double z, String dimId) {
        String err = checkSpectateAccess(player);
        if (err != null) return err;
        ServerLevel targetLevel = (dimId == null || dimId.isBlank()) ? player.level() : resolveLevel(server, dimId);
        if (targetLevel == null) {
            return "Unknown dimension: " + dimId;
        }
        SpectateAnchor anchor = ensureAnchor(player);
        player.setGameMode(GameType.SPECTATOR);
        player.teleportTo(targetLevel, x, y, z, Set.of(), player.getYRot(), player.getXRot(), false);
        String label = String.format("%.0f, %.0f, %.0f", x, y, z);
        sendSync(player, true, anchor, label);
        return null;
    }

    /** Command helper: adjusts spectator fly speed while in spectator mode. */
    public String setSpeedCommand(ServerPlayer player, float multiplier) {
        if (player.gameMode() != GameType.SPECTATOR) {
            return "Enter Spectate first to change spectator speed.";
        }
        String err = checkSpectateAccess(player);
        if (err != null) return err;
        applySpectatorSpeed(player, multiplier);
        return null;
    }

    private boolean hasOpLevel(ServerPlayer player) {
        PermissionLevel level = PermissionLevel.byId(config.clampedOpLevel());
        return player.createCommandSourceStack().permissions()
                .hasPermission(new Permission.HasCommandLevel(level));
    }

    private boolean isAllowed(ServerPlayer player, NeurathServerConfig.Rule rule, String node) {
        if (player == null) return false;
        if (hasOpLevel(player)) return true;
        if (rule.grants(player.getUUID(), player.getGameProfile().name())) return true;
        return config.usePermissionNodes && PermissionNodes.check(player, node);
    }

    public boolean canSpectate(ServerPlayer player) {
        return isAllowed(player, config.spectate, "neurath.spectate");
    }

    public boolean canTeleport(ServerPlayer player) {
        return isAllowed(player, config.teleport, "neurath.teleport");
    }

    public void onPlayerJoin(ServerPlayer player) {
        SpectateAnchor saved = activeAnchors.get(player.getUUID());
        if (saved != null) {
            if (player.gameMode() != GameType.SPECTATOR) {
                activeAnchors.remove(player.getUUID());
                saveToDisk();
                return;
            }
            sendSync(player, true, saved, "Resumed Spectate");
        }
    }

    public void handlePacket(MinecraftServer server, ServerPlayer player, SpectatePayload payload) {
        SpectatePayload.Message msg = payload.decode();
        if (msg == null || msg.action == null) return;

        // Returning only restores the saved position and gamemode, so it is never gated:
        // a player whose access was revoked mid-Spectate must still be able to get out.
        if (msg.action == SpectatePayload.Action.RETURN) {
            returnToAnchor(server, player);
            return;
        }

        boolean spectating = player.gameMode() == GameType.SPECTATOR;
        boolean needsSpectate = switch (msg.action) {
            case TELEPORT_TO_PLAYER, TELEPORT_TO_POINT -> msg.spectate || spectating;
            default -> true;
        };

        if (needsSpectate) {
            if (!canSpectate(player)) {
                sendError(player, "You don't have permission to use Spectate on this server.");
                return;
            }
            // Someone put in spectator by other means (no Neurath anchor) would otherwise get an
            // anchor at their current spot and could "return" into survival there. Only operators may.
            if (spectating && !activeAnchors.containsKey(player.getUUID()) && !hasOpLevel(player)) {
                sendError(player, "You are already in spectator mode outside of Neurath.");
                return;
            }
        } else if (!canTeleport(player)) {
            sendError(player, "You don't have permission to teleport on this server.");
            return;
        }

        switch (msg.action) {
            case ENTER_IN_PLACE -> enterInPlace(player, msg.targetLabel, msg.spectatorSpeed);
            case ENTER_OR_HOP -> enterOrHop(server, player, msg);
            case TELEPORT_TO_PLAYER -> teleportToPlayer(server, player, msg);
            case TELEPORT_TO_POINT -> teleportToPoint(server, player, msg);
            case SET_SPECTATE_SPEED -> applySpectatorSpeedIfSpectating(player, msg.spectatorSpeed);
            default -> {}
        }
    }

    private SpectateAnchor ensureAnchor(ServerPlayer player) {
        if (player.gameMode() != GameType.SPECTATOR) {
            SpectateAnchor fresh = captureAnchor(player);
            activeAnchors.put(player.getUUID(), fresh);
            saveToDisk();
            return fresh;
        }
        SpectateAnchor anchor = activeAnchors.computeIfAbsent(player.getUUID(), id -> captureAnchor(player));
        saveToDisk();
        return anchor;
    }

    private void enterInPlace(ServerPlayer player, String label, float speedMultiplier) {
        SpectateAnchor anchor = ensureAnchor(player);
        player.setGameMode(GameType.SPECTATOR);
        applySpectatorSpeed(player, speedMultiplier);
        sendSync(player, true, anchor, (label == null || label.isBlank()) ? "In-Place Spectate" : label);
    }

    private void enterOrHop(MinecraftServer server, ServerPlayer player, SpectatePayload.Message msg) {
        SpectateAnchor anchor = ensureAnchor(player);

        ServerLevel targetLevel = resolveLevel(server, msg.targetDimension);
        if (targetLevel == null) {
            targetLevel = player.level();
        }
        player.setGameMode(GameType.SPECTATOR);
        applySpectatorSpeed(player, msg.spectatorSpeed);
        player.teleportTo(targetLevel, msg.targetX, msg.targetY, msg.targetZ, Set.of(), msg.targetYaw, msg.targetPitch, false);
        sendSync(player, true, anchor, msg.targetLabel);
    }

    private void teleportToPlayer(MinecraftServer server, ServerPlayer player, SpectatePayload.Message msg) {
        ServerPlayer target = resolveTargetPlayer(server, msg.targetPlayerUuid, msg.targetPlayerName);
        if (target == null) {
            sendError(player, "Player not found or offline.");
            return;
        }
        String label = target.getGameProfile().name();
        if (msg.spectate || player.gameMode() == GameType.SPECTATOR) {
            SpectateAnchor anchor = ensureAnchor(player);
            player.setGameMode(GameType.SPECTATOR);
            applySpectatorSpeed(player, msg.spectatorSpeed);
            player.teleportTo(target.level(), target.getX(), target.getY(), target.getZ(),
                    Set.of(), target.getYRot(), target.getXRot(), false);
            sendSync(player, true, anchor, label);
        } else {
            player.teleportTo(target.level(), target.getX(), target.getY(), target.getZ(),
                    Set.of(), target.getYRot(), target.getXRot(), false);
        }
    }

    private void teleportToPoint(MinecraftServer server, ServerPlayer player, SpectatePayload.Message msg) {
        ServerLevel targetLevel = resolveLevel(server, msg.targetDimension);
        if (targetLevel == null) {
            targetLevel = player.level();
        }
        if (msg.spectate || player.gameMode() == GameType.SPECTATOR) {
            SpectateAnchor anchor = ensureAnchor(player);
            player.setGameMode(GameType.SPECTATOR);
            applySpectatorSpeed(player, msg.spectatorSpeed);
            player.teleportTo(targetLevel, msg.targetX, msg.targetY, msg.targetZ,
                    Set.of(), msg.targetYaw, msg.targetPitch, false);
            sendSync(player, true, anchor, msg.targetLabel);
        } else {
            player.teleportTo(targetLevel, msg.targetX, msg.targetY, msg.targetZ,
                    Set.of(), msg.targetYaw, msg.targetPitch, false);
        }
    }

    private void returnToAnchor(MinecraftServer server, ServerPlayer player) {
        SpectateAnchor anchor = activeAnchors.remove(player.getUUID());
        saveToDisk();
        if (anchor == null) {
            sendSync(player, false, null, "");
            return;
        }
        ServerLevel origLevel = resolveLevel(server, anchor.dimensionId());
        if (origLevel == null) {
            origLevel = server.overworld();
        }
        player.teleportTo(origLevel, anchor.x(), anchor.y(), anchor.z(), Set.of(), anchor.yaw(), anchor.pitch(), false);
        GameType restored = GameType.byName(anchor.previousGameMode(), GameType.SURVIVAL);
        if (restored == GameType.SPECTATOR) restored = GameType.SURVIVAL;
        player.setGameMode(restored);
        player.getAbilities().setFlyingSpeed(VANILLA_FLY_SPEED);
        player.onUpdateAbilities();
        sendSync(player, false, null, "");
    }

    private static void applySpectatorSpeedIfSpectating(ServerPlayer player, float multiplier) {
        if (player.gameMode() == GameType.SPECTATOR) {
            applySpectatorSpeed(player, multiplier);
        }
    }

    private static void applySpectatorSpeed(ServerPlayer player, float multiplier) {
        if (multiplier <= 0f) return;
        float clamped = Math.max(MIN_SPECTATOR_MULTIPLIER, Math.min(MAX_SPECTATOR_MULTIPLIER, multiplier));
        player.getAbilities().setFlyingSpeed(VANILLA_FLY_SPEED * clamped);
        player.onUpdateAbilities();
    }

    private static ServerPlayer resolveTargetPlayer(MinecraftServer server, String uuidStr, String name) {
        if (uuidStr != null && !uuidStr.isBlank()) {
            try {
                ServerPlayer byId = server.getPlayerList().getPlayer(UUID.fromString(uuidStr.trim()));
                if (byId != null) return byId;
            } catch (IllegalArgumentException ignored) {}
        }
        if (name != null && !name.isBlank()) {
            return server.getPlayerList().getPlayerByName(name.trim());
        }
        return null;
    }

    private static SpectateAnchor captureAnchor(ServerPlayer player) {
        GameType cur = player.gameMode();
        if (cur == null || cur == GameType.SPECTATOR) {
            GameType prev = player.gameMode.getPreviousGameModeForPlayer();
            cur = (prev != null && prev != GameType.SPECTATOR) ? prev : GameType.SURVIVAL;
        }
        String dim = player.level().dimension().identifier().toString();
        return new SpectateAnchor(dim, player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot(), cur.getName());
    }

    private static ServerLevel resolveLevel(MinecraftServer server, String dimensionId) {
        if (dimensionId == null || dimensionId.isBlank()) return server.overworld();
        Identifier id = Identifier.tryParse(dimensionId);
        if (id == null) return server.overworld();
        ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, id);
        return server.getLevel(key);
    }

    private static void sendSync(ServerPlayer player, boolean active, SpectateAnchor anchor, String label) {
        SpectatePayload.Message out = new SpectatePayload.Message();
        out.action = SpectatePayload.Action.STATE_SYNC;
        out.active = active;
        out.anchor = anchor;
        out.targetLabel = label;
        ServerPlayNetworking.send(player, SpectatePayload.encode(out));
    }

    private static void sendError(ServerPlayer player, String error) {
        SpectatePayload.Message out = new SpectatePayload.Message();
        out.action = SpectatePayload.Action.ERROR;
        out.error = error;
        ServerPlayNetworking.send(player, SpectatePayload.encode(out));
    }

    private void loadFromDisk() {
        if (!Files.isRegularFile(anchorFile)) return;
        try {
            String raw = Files.readString(anchorFile, StandardCharsets.UTF_8);
            Map<String, SpectateAnchor> loaded = GSON.fromJson(raw, ANCHOR_MAP_TYPE);
            if (loaded != null) {
                for (Map.Entry<String, SpectateAnchor> e : loaded.entrySet()) {
                    try {
                        activeAnchors.put(UUID.fromString(e.getKey()), e.getValue());
                    } catch (IllegalArgumentException ignored) {}
                }
            }
        } catch (Exception e) {
            LOG.warn("[Neurath] Failed loading spectate anchors from {}", anchorFile, e);
        }
    }

    private void saveToDisk() {
        try {
            Map<String, SpectateAnchor> out = new ConcurrentHashMap<>();
            for (Map.Entry<UUID, SpectateAnchor> e : activeAnchors.entrySet()) {
                out.put(e.getKey().toString(), e.getValue());
            }
            LiskovPaths.writeAtomicUtf8(anchorFile, GSON.toJson(out));
        } catch (Exception e) {
            LOG.warn("[Neurath] Failed saving spectate anchors to {}", anchorFile, e);
        }
    }
}
