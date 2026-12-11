package dev.liskov.extras.printer.ui;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.liskov.core.LiskovFs;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Persists client-side Server Printer UI settings in {@code <gameDir>/liskov/printer.json}.
 * Automatically reads legacy {@code printer} settings from {@code liskov.json} on first load
 * if {@code printer.json} does not yet exist.
 */
public final class PrinterUiConfigStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "printer.json";

    public static final class PrinterUiConfig {
        public boolean enabled = false;
        public int blocksPerTick = 16;
        public double reach = 6.0;
        public boolean usePrinterModRange = false;
        public boolean fixWrongStates = true;
        public boolean redstoneSafe = true;
        public boolean copySignText = true;
        public boolean showHudPill = true;
        // Litematica Printer style controls
        public boolean printingMode = false;
        public boolean printInAir = false;
        public boolean replaceFluids = true;
        public boolean stripLogs = true;
        public boolean interactBlocks = true;
    }

    private PrinterUiConfigStore() {}

    public static PrinterUiConfig load() {
        Path file = configFile();
        if (Files.isRegularFile(file)) {
            try {
                PrinterUiConfig loaded = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), PrinterUiConfig.class);
                if (loaded != null) return loaded;
            } catch (Exception ignored) {
            }
        }
        // Fallback migration from legacy liskov.json ("printer" field)
        Path legacy = liskovRoot().resolve("liskov.json");
        if (Files.isRegularFile(legacy)) {
            try {
                JsonElement root = JsonParser.parseString(Files.readString(legacy, StandardCharsets.UTF_8));
                if (root != null && root.isJsonObject()) {
                    JsonObject obj = root.getAsJsonObject();
                    if (obj.has("printer") && obj.get("printer").isJsonObject()) {
                        PrinterUiConfig migrated = GSON.fromJson(obj.get("printer"), PrinterUiConfig.class);
                        if (migrated != null) {
                            save(migrated);
                            return migrated;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return new PrinterUiConfig();
    }

    public static void save(PrinterUiConfig config) {
        if (config == null) return;
        try {
            Path file = configFile();
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(config), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
    }

    private static Path liskovRoot() {
        if (LiskovFs.isInitialized()) {
            return LiskovFs.get().liskovRoot();
        }
        return FabricLoader.getInstance().getGameDir().resolve("liskov");
    }

    private static Path configFile() {
        return liskovRoot().resolve(FILE_NAME);
    }
}
