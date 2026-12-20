package dev.liskov.extras.neurath.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Server-side Neurath settings, stored in {@code config/neurath-server.json}.
 *
 * <p>Controls who may use Spectate and Teleport when Neurath is installed on the server.
 * Players with the configured {@link #opLevel} are always allowed; on top of that each
 * feature can be opened to everyone or to an allowlist of player names/UUIDs. If the
 * Fabric Permissions API (e.g. LuckPerms) is installed, the nodes {@code neurath.spectate}
 * and {@code neurath.teleport} grant access as well.</p>
 *
 * <p>This class has no Minecraft dependencies so it can be unit-tested.</p>
 */
public final class NeurathServerConfig {
    public static final String FILE_NAME = "neurath-server.json";
    public static final int DEFAULT_OP_LEVEL = 2;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** Who may use a feature in addition to operators. */
    public enum Access {
        /** Only players with at least {@link #opLevel} (vanilla behaviour). */
        OP,
        /** Operators plus the players listed in the feature's allowlist. */
        ALLOWLIST,
        /** Every player on the server. */
        EVERYONE;

        static Access parse(String raw) {
            if (raw == null) return OP;
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return OP;
            }
        }
    }

    /** Access rule for one feature. */
    public static final class Rule {
        /** One of {@code op}, {@code allowlist}, {@code everyone}. Unknown values fall back to {@code op}. */
        public String access = "op";
        /** Player names (case-insensitive) or UUIDs, used when {@code access} is {@code allowlist}. */
        public List<String> allowlist = new ArrayList<>();

        public Rule() {}

        public Rule(String access) {
            this.access = access;
        }

        public Access mode() {
            return Access.parse(access);
        }

        /** Whether the config itself (ignoring OP level and permission nodes) grants this player access. */
        public boolean grants(UUID uuid, String name) {
            return switch (mode()) {
                case EVERYONE -> true;
                case ALLOWLIST -> isListed(uuid, name);
                case OP -> false;
            };
        }

        private boolean isListed(UUID uuid, String name) {
            if (allowlist == null) return false;
            String uuidStr = uuid == null ? null : uuid.toString();
            for (String entry : allowlist) {
                if (entry == null) continue;
                String e = entry.trim();
                if (e.isEmpty()) continue;
                if (uuidStr != null && e.equalsIgnoreCase(uuidStr)) return true;
                if (name != null && e.equalsIgnoreCase(name)) return true;
            }
            return false;
        }
    }

    /** Minimum vanilla permission level (0-4) that always has access to both features. */
    public int opLevel = DEFAULT_OP_LEVEL;

    /**
     * Spectate: entering spectator mode, flying around in it (including hopping to players and
     * favorites while spectating), changing spectator speed. Returning to the saved position is
     * always allowed. Defaults to {@code everyone} so non-OP players can spectate out of the box.
     */
    public Rule spectate = new Rule("everyone");

    /** Teleport: moving your real (non-spectator) body to a player or a saved location. */
    public Rule teleport = new Rule();

    /** Check Fabric Permissions API nodes {@code neurath.spectate} / {@code neurath.teleport} when available. */
    public boolean usePermissionNodes = true;

    public int clampedOpLevel() {
        return Math.max(0, Math.min(4, opLevel));
    }

    /**
     * Loads the config from {@code dir/neurath-server.json}, writing defaults if the file is
     * missing. A malformed file is left untouched and defaults are used.
     */
    public static NeurathServerConfig loadOrCreate(Path dir) throws IOException {
        Path file = dir.resolve(FILE_NAME);
        if (!Files.isRegularFile(file)) {
            NeurathServerConfig defaults = new NeurathServerConfig();
            Files.createDirectories(dir);
            Files.writeString(file, GSON.toJson(defaults), StandardCharsets.UTF_8);
            return defaults;
        }
        return parse(Files.readString(file, StandardCharsets.UTF_8));
    }

    /** Saves this config atomically to {@code dir/neurath-server.json}. */
    public void save(Path dir) throws IOException {
        Files.createDirectories(dir);
        Path file = dir.resolve(FILE_NAME);
        Files.writeString(file, GSON.toJson(this), StandardCharsets.UTF_8);
    }

    /** Parses JSON, filling missing fields with defaults. Throws {@link JsonParseException} on bad JSON. */
    public static NeurathServerConfig parse(String json) {
        NeurathServerConfig cfg = GSON.fromJson(json, NeurathServerConfig.class);
        if (cfg == null) cfg = new NeurathServerConfig();
        if (cfg.spectate == null) cfg.spectate = new Rule();
        if (cfg.teleport == null) cfg.teleport = new Rule();
        if (cfg.spectate.allowlist == null) cfg.spectate.allowlist = new ArrayList<>();
        if (cfg.teleport.allowlist == null) cfg.teleport.allowlist = new ArrayList<>();
        return cfg;
    }
}
