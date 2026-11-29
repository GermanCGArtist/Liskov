package dev.liskov.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pure-Java persistence store for client shortcut overrides at {@code <gameDir>/liskov/shortcuts.json}.
 */
public final class ShortcutStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final int KEY_UNBOUND = -1;
    public static final int MOD_SHIFT = 1;
    public static final int MOD_CONTROL = 2;
    public static final int MOD_ALT = 4;
    public static final int MOD_SUPER = 8;

    public static final class Binding {
        public int glfwKey;
        public int mods;

        public Binding() {
            this.glfwKey = KEY_UNBOUND;
            this.mods = 0;
        }

        public Binding(int glfwKey, int mods) {
            this.glfwKey = glfwKey;
            this.mods = mods;
        }
    }

    public Map<String, Binding> overrides = new LinkedHashMap<>();

    public static ShortcutStore loadOrCreate(Path file) throws IOException {
        ShortcutStore store = null;
        if (Files.isRegularFile(file)) {
            try {
                store = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), ShortcutStore.class);
            } catch (Exception ignored) {
            }
        }
        if (store == null) {
            store = new ShortcutStore();
        }
        if (store.overrides == null) {
            store.overrides = new LinkedHashMap<>();
        }
        return store;
    }

    public void save(Path file) throws IOException {
        if (overrides == null) overrides = new LinkedHashMap<>();
        LiskovPaths.writeAtomicUtf8(file, GSON.toJson(this));
    }

    public Binding get(String id) {
        return id == null || overrides == null ? null : overrides.get(id);
    }

    public void set(String id, int glfwKey, int mods) {
        if (id == null || id.isBlank()) return;
        if (overrides == null) overrides = new LinkedHashMap<>();
        overrides.put(id, new Binding(glfwKey, mods));
    }

    public void remove(String id) {
        if (id != null && overrides != null) {
            overrides.remove(id);
        }
    }

    public void clear() {
        if (overrides != null) {
            overrides.clear();
        }
    }
}
