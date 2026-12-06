package dev.liskov.extras.printer.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.liskov.core.LiskovPaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Server-side Litematica printer configuration persisted at {@code <serverWorldRoot>/liskov/printer.json}.
 */
public final class PrinterConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final int MIN_BLOCKS_PER_TICK = 1;
    public static final int MAX_BLOCKS_PER_TICK_CAP = 256;
    public static final double MIN_REACH = 1.0;
    public static final double MAX_REACH_CAP = 32.0;

    public boolean enabled = true;
    public int maxBlocksPerTick = 32;
    public double maxReach = 8.0;
    public boolean allowAirPlace = true;
    public boolean allowStateFix = true;
    public boolean allowShulkerPull = true;
    public boolean allowToolConversions = true;
    public boolean allowSignTextCopy = true;
    public boolean allowlistOnly = false;
    public Set<String> allowedUuids = new LinkedHashSet<>();
    public Set<String> deniedUuids = new LinkedHashSet<>();

    public static PrinterConfig loadOrCreate(Path file) throws IOException {
        PrinterConfig cfg = null;
        if (Files.isRegularFile(file)) {
            try {
                cfg = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), PrinterConfig.class);
            } catch (Exception ignored) {
            }
        }
        if (cfg == null) {
            cfg = new PrinterConfig();
            cfg.sanitize();
            cfg.save(file);
        } else {
            cfg.sanitize();
        }
        return cfg;
    }

    public void save(Path file) throws IOException {
        sanitize();
        LiskovPaths.writeAtomicUtf8(file, GSON.toJson(this));
    }

    public void sanitize() {
        if (maxBlocksPerTick < MIN_BLOCKS_PER_TICK) maxBlocksPerTick = MIN_BLOCKS_PER_TICK;
        if (maxBlocksPerTick > MAX_BLOCKS_PER_TICK_CAP) maxBlocksPerTick = MAX_BLOCKS_PER_TICK_CAP;
        if (Double.isNaN(maxReach) || Double.isInfinite(maxReach)) maxReach = 8.0;
        if (maxReach < MIN_REACH) maxReach = MIN_REACH;
        if (maxReach > MAX_REACH_CAP) maxReach = MAX_REACH_CAP;
        if (allowedUuids == null) allowedUuids = new LinkedHashSet<>();
        if (deniedUuids == null) deniedUuids = new LinkedHashSet<>();
    }

    public boolean isPlayerAllowed(String uuid, boolean isOp) {
        if (!enabled) return false;
        if (isOp) return true;
        if (uuid != null && deniedUuids != null && deniedUuids.contains(uuid)) return false;
        if (allowlistOnly) {
            return uuid != null && allowedUuids != null && allowedUuids.contains(uuid);
        }
        return true;
    }
}
