package dev.liskov.extras.neurath.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.liskov.core.LiskovPaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Persists per-world/server favorite teleport locations and spectator speed preferences
 * under Neurath's Liskov local directory.
 */
public final class TeleportFavoritesStore {
    public static final class FavoriteLocation {
        public String id;
        public String name;
        public String dimensionId;
        public double x;
        public double y;
        public double z;
        public float yaw;
        public float pitch;

        public FavoriteLocation() {}

        public FavoriteLocation(String id, String name, String dimensionId,
                                double x, double y, double z, float yaw, float pitch) {
            this.id = id;
            this.name = name;
            this.dimensionId = dimensionId;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
        }

        public String formattedCoords() {
            return String.format("%d, %d, %d", (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        }

        public String shortDimensionName() {
            if (dimensionId == null) return "OVERWORLD";
            if (dimensionId.endsWith("overworld")) return "OVERWORLD";
            if (dimensionId.contains("nether")) return "NETHER";
            if (dimensionId.contains("end")) return "THE END";
            int idx = dimensionId.indexOf(':');
            return (idx >= 0 ? dimensionId.substring(idx + 1) : dimensionId).toUpperCase();
        }
    }

    private static final class StoreData {
        float spectatorSpeedMultiplier = 2.5f;
        List<FavoriteLocation> favorites = new ArrayList<>();
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path favoritesDir;
    private final Path prefsFile;
    private Path activeFile;
    private final List<FavoriteLocation> favorites = new ArrayList<>();
    private float spectatorSpeedMultiplier = 2.5f;

    public TeleportFavoritesStore(Path neurathRootDir) throws IOException {
        this.favoritesDir = neurathRootDir.resolve("favorites");
        Files.createDirectories(this.favoritesDir);
        this.prefsFile = neurathRootDir.resolve("spectate-prefs.json");
        loadPrefs();
    }

    public void loadForContext(String contextKey) {
        String safe = LiskovPaths.safeName(contextKey == null || contextKey.isBlank() ? "default" : contextKey);
        this.activeFile = LiskovPaths.resolveInside(favoritesDir, safe + ".json");
        this.favorites.clear();
        if (Files.isRegularFile(activeFile)) {
            try {
                String raw = Files.readString(activeFile, StandardCharsets.UTF_8);
                StoreData data = GSON.fromJson(raw, StoreData.class);
                if (data != null && data.favorites != null) {
                    for (FavoriteLocation loc : data.favorites) {
                        if (loc != null && loc.name != null && !loc.name.isBlank()) {
                            if (loc.id == null || loc.id.isBlank()) {
                                loc.id = UUID.randomUUID().toString();
                            }
                            favorites.add(loc);
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
    }

    public List<FavoriteLocation> list() {
        return Collections.unmodifiableList(favorites);
    }

    public FavoriteLocation findById(String id) {
        if (id == null) return null;
        for (FavoriteLocation loc : favorites) {
            if (id.equals(loc.id)) return loc;
        }
        return null;
    }

    public FavoriteLocation add(String name, String dimensionId, double x, double y, double z, float yaw, float pitch) {
        String cleanName = (name == null || name.isBlank())
                ? String.format("Spot (%d, %d)", (int) Math.floor(x), (int) Math.floor(z))
                : name.trim();
        String dim = (dimensionId == null || dimensionId.isBlank()) ? "minecraft:overworld" : dimensionId;
        FavoriteLocation loc = new FavoriteLocation(
                UUID.randomUUID().toString(), cleanName, dim, x, y, z, yaw, pitch);
        favorites.add(loc);
        saveFavorites();
        return loc;
    }

    public boolean rename(String id, String newName) {
        if (id == null || newName == null || newName.isBlank()) return false;
        FavoriteLocation loc = findById(id);
        if (loc == null) return false;
        loc.name = newName.trim();
        saveFavorites();
        return true;
    }

    public boolean remove(String id) {
        if (id == null) return false;
        boolean removed = favorites.removeIf(loc -> id.equals(loc.id));
        if (removed) saveFavorites();
        return removed;
    }

    public float spectatorSpeedMultiplier() {
        return spectatorSpeedMultiplier;
    }

    public void setSpectatorSpeedMultiplier(float multiplier) {
        this.spectatorSpeedMultiplier = Math.max(1.0f, Math.min(6.0f, multiplier));
        savePrefs();
    }

    private void saveFavorites() {
        if (activeFile == null) return;
        try {
            StoreData data = new StoreData();
            data.favorites = new ArrayList<>(favorites);
            LiskovPaths.writeAtomicUtf8(activeFile, GSON.toJson(data));
        } catch (IOException ignored) {}
    }

    private void loadPrefs() {
        if (!Files.isRegularFile(prefsFile)) return;
        try {
            String raw = Files.readString(prefsFile, StandardCharsets.UTF_8);
            StoreData data = GSON.fromJson(raw, StoreData.class);
            if (data != null && data.spectatorSpeedMultiplier >= 1.0f && data.spectatorSpeedMultiplier <= 6.0f) {
                this.spectatorSpeedMultiplier = data.spectatorSpeedMultiplier;
            }
        } catch (Exception ignored) {}
    }

    private void savePrefs() {
        try {
            StoreData data = new StoreData();
            data.spectatorSpeedMultiplier = this.spectatorSpeedMultiplier;
            LiskovPaths.writeAtomicUtf8(prefsFile, GSON.toJson(data));
        } catch (IOException ignored) {}
    }
}
