package dev.liskov.extras.villagers;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

final class Settings {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    boolean enabled, sleeping, failedSearches, sharedScans, pushing;
    boolean sleepingFarmers = true, keepBedOwnersAwake = true, keepFoodCarriersAwake = true;
    int maxCellBlocks = 2;
    List<Area> exemptAreas = new ArrayList<>();

    record Area(String name, String dimension, int x1, int y1, int z1, int x2, int y2, int z2) {
        boolean contains(String dim, int x, int y, int z) {
            return dimension.equals(dim) && between(x,x1,x2) && between(y,y1,y2) && between(z,z1,z2);
        }
        private static boolean between(int n, int a, int b) {
            return n >= Math.min(a,b) && n <= Math.max(a,b);
        }
    }

    boolean active() { return enabled && sleeping; }
    /** A mistyped size in the file must not turn the cell check into a search of the whole area. */
    int cellLimit() { return Math.min(maxCellBlocks, 8); }

    static Settings load(Path file) throws IOException {
        if (Files.notExists(file)) return new Settings();
        try {
            Settings s = JSON.fromJson(Files.readString(file), Settings.class);
            if (s == null || s.maxCellBlocks < 1 || s.exemptAreas == null ||
                    s.exemptAreas.stream().anyMatch(a -> a == null || a.name == null || a.dimension == null))
                throw new IOException("Invalid villager settings");
            return s;
        } catch (RuntimeException e) {
            throw new IOException("Invalid villager settings", e);
        }
    }

    Settings copy() { return JSON.fromJson(JSON.toJson(this), Settings.class); }
    @Override public String toString() { return JSON.toJson(this); }

    void save(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(file.getParent(), "villagers", ".tmp");
        try {
            Files.writeString(tmp, toString());
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(tmp); }
    }
}
