package dev.liskov.ui.shortcut;

import com.mojang.blaze3d.platform.InputConstants;
import dev.liskov.core.LiskovFs;
import dev.liskov.core.ShortcutStore;
import dev.liskov.ui.host.InputMap;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Unified Shortcuts & Keybinds Registry for Liskov and all installed Liskov-ecosystem mods.
 * <p>
 * Combines:
 * <ul>
 *     <li>Programmatic {@link ShortcutSpec} combo shortcuts registered by Liskov and sibling mods
 *     (persisted in {@code <gameDir>/liskov/shortcuts.json}).</li>
 *     <li>Automatic discovery of Minecraft {@link KeyMapping} entries belonging to Liskov and any
 *     installed mod that depends on {@code liskov} (or known ModsUndBots mod IDs).</li>
 * </ul>
 */
public final class ShortcutRegistry {
    private static final Logger LOG = LoggerFactory.getLogger("liskov-shortcuts");
    private static final ShortcutRegistry INSTANCE = new ShortcutRegistry();
    private static final Set<String> KNOWN_SUITE_MOD_IDS = Set.of(
            "liskov", "liskov_extras", "manhattan", "vitruvius", "neurath", "heavymatica", "schematicarray", "litematica_printer"
    );

    public record ShortcutSpec(
            String id,
            String modId,
            String modName,
            String category,
            String label,
            String description,
            int defaultGlfwKey,
            int defaultMods,
            boolean allowModifiers,
            Runnable action
    ) {}

    public record EntryView(
            String id,
            String modId,
            String modName,
            String category,
            String label,
            String description,
            int currentGlfwKey,
            int currentMods,
            int defaultGlfwKey,
            int defaultMods,
            boolean allowModifiers,
            boolean isVanillaKeyMapping,
            KeyMapping keyMapping,
            ShortcutSpec spec
    ) {
        public boolean isDefault() {
            return currentGlfwKey == defaultGlfwKey && currentMods == defaultMods;
        }

        public boolean isUnbound() {
            return currentGlfwKey == ShortcutStore.KEY_UNBOUND;
        }
    }

    public record ModTab(String modId, String displayName, int count) {}

    private final List<ShortcutSpec> specs = new CopyOnWriteArrayList<>();
    private final Map<String, ShortcutSpec> specsById = new LinkedHashMap<>();
    private ShortcutStore store = new ShortcutStore();
    private boolean initialized;

    private ShortcutRegistry() {}

    public static ShortcutRegistry get() {
        return INSTANCE;
    }

    public synchronized void init() {
        if (initialized) return;
        initialized = true;
        if (LiskovFs.isInitialized()) {
            try {
                store = ShortcutStore.loadOrCreate(LiskovFs.get().shortcutsFile());
            } catch (IOException e) {
                LOG.warn("[Liskov Shortcuts] Failed loading shortcuts.json, starting empty", e);
                store = new ShortcutStore();
            }
        }
    }

    public synchronized void register(ShortcutSpec spec) {
        if (spec == null || spec.id() == null || spec.id().isBlank()) return;
        specs.removeIf(s -> s.id().equals(spec.id()));
        specs.add(spec);
        specsById.put(spec.id(), spec);
    }

    public synchronized ShortcutStore.Binding bindingOf(String id) {
        ShortcutStore.Binding ov = store.get(id);
        if (ov != null) return ov;
        ShortcutSpec spec = specsById.get(id);
        if (spec == null) return new ShortcutStore.Binding(ShortcutStore.KEY_UNBOUND, 0);
        return new ShortcutStore.Binding(spec.defaultGlfwKey(), spec.defaultMods());
    }

    public boolean matches(String id, int glfwKey, int mods) {
        if (glfwKey <= 0) return false;
        ShortcutStore.Binding b = bindingOf(id);
        if (b.glfwKey == ShortcutStore.KEY_UNBOUND) return false;
        int normMods = normalizeMods(mods);
        return b.glfwKey == glfwKey && normalizeMods(b.mods) == normMods;
    }

    public synchronized void setBinding(String id, int glfwKey, int mods) {
        ShortcutSpec spec = specsById.get(id);
        if (spec != null) {
            int effMods = spec.allowModifiers() ? normalizeMods(mods) : 0;
            if (glfwKey == spec.defaultGlfwKey() && effMods == normalizeMods(spec.defaultMods())) {
                store.remove(id);
            } else {
                store.set(id, glfwKey, effMods);
            }
            saveStore();
        }
    }

    public synchronized void resetBinding(String id) {
        store.remove(id);
        saveStore();
    }

    public synchronized void resetAll(String modFilter) {
        if (modFilter == null || modFilter.isBlank()) {
            store.clear();
            saveStore();
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.options != null) {
                for (EntryView ev : collectEntries(null)) {
                    if (ev.isVanillaKeyMapping() && ev.keyMapping() != null) {
                        ev.keyMapping().setKey(ev.keyMapping().getDefaultKey());
                    }
                }
                KeyMapping.resetMapping();
                mc.options.save();
            }
            return;
        }

        for (ShortcutSpec s : specs) {
            if (modFilter.equals(s.modId())) {
                store.remove(s.id());
            }
        }
        saveStore();
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.options != null) {
            boolean touchedMc = false;
            for (EntryView ev : collectEntries(modFilter)) {
                if (ev.isVanillaKeyMapping() && ev.keyMapping() != null) {
                    ev.keyMapping().setKey(ev.keyMapping().getDefaultKey());
                    touchedMc = true;
                }
            }
            if (touchedMc) {
                KeyMapping.resetMapping();
                mc.options.save();
            }
        }
    }

    public void setKeyMappingBinding(KeyMapping km, int glfwKey) {
        if (km == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (glfwKey == ShortcutStore.KEY_UNBOUND) {
            km.setKey(InputConstants.UNKNOWN);
        } else {
            int sdl = InputMap.sdlScancode(glfwKey);
            if (sdl <= 0) return;
            km.setKey(InputConstants.Type.KEYBOARD.getOrCreate(sdl));
        }
        KeyMapping.resetMapping();
        if (mc != null && mc.options != null) {
            mc.options.save();
        }
    }

    public void resetKeyMapping(KeyMapping km) {
        if (km == null) return;
        Minecraft mc = Minecraft.getInstance();
        km.setKey(km.getDefaultKey());
        KeyMapping.resetMapping();
        if (mc != null && mc.options != null) {
            mc.options.save();
        }
    }

    public List<ShortcutSpec> specs() {
        return List.copyOf(specs);
    }

    /** Returns all installed mods that depend on {@code liskov} (plus {@code liskov} itself and suite mods). */
    public Map<String, String> discoverEcosystemMods() {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("liskov", "Liskov");
        for (ModContainer mc : FabricLoader.getInstance().getAllMods()) {
            ModMetadata meta = mc.getMetadata();
            String id = meta.getId();
            if ("liskov".equals(id)) continue;
            boolean isLiskovBased = KNOWN_SUITE_MOD_IDS.contains(id);
            if (!isLiskovBased) {
                for (ModDependency dep : meta.getDependencies()) {
                    if ("liskov".equals(dep.getModId())) {
                        isLiskovBased = true;
                        break;
                    }
                }
            }
            if (isLiskovBased) {
                out.put(id, meta.getName() != null && !meta.getName().isBlank() ? meta.getName() : id);
            }
        }
        return out;
    }

    public List<ModTab> modTabs() {
        List<EntryView> all = collectEntries(null);
        Map<String, String> modNames = discoverEcosystemMods();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (EntryView e : all) {
            counts.merge(e.modId(), 1, Integer::sum);
            modNames.putIfAbsent(e.modId(), e.modName());
        }
        List<ModTab> tabs = new ArrayList<>();
        for (var e : counts.entrySet()) {
            tabs.add(new ModTab(e.getKey(), modNames.getOrDefault(e.getKey(), e.getKey()), e.getValue()));
        }
        return tabs;
    }

    public List<EntryView> collectEntries(String modFilter) {
        Map<String, String> ecoMods = discoverEcosystemMods();
        List<EntryView> out = new ArrayList<>();

        // 1. Registered Liskov / downstream ShortcutSpecs
        for (ShortcutSpec s : specs) {
            if (modFilter != null && !modFilter.isBlank() && !modFilter.equals(s.modId())) continue;
            ShortcutStore.Binding cur = bindingOf(s.id());
            out.add(new EntryView(
                    s.id(),
                    s.modId(),
                    s.modName(),
                    s.category(),
                    s.label(),
                    s.description(),
                    cur.glfwKey,
                    cur.mods,
                    s.defaultGlfwKey(),
                    normalizeMods(s.defaultMods()),
                    s.allowModifiers(),
                    false,
                    null,
                    s
            ));
        }

        // 2. Discovered Minecraft KeyMappings from Liskov & Liskov-based mods
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.options != null && mc.options.keyMappings != null) {
            for (KeyMapping km : mc.options.keyMappings) {
                String modId = resolveKeyMappingModId(km, ecoMods.keySet());
                if (modId == null) continue;
                if (modFilter != null && !modFilter.isBlank() && !modFilter.equals(modId)) continue;

                String modName = ecoMods.getOrDefault(modId, modId);
                String cat = translateOrHuman(km.getCategory().id().getPath());
                String translated = I18n.get(km.getName());
                String label = (translated == null || translated.equals(km.getName()))
                        ? humanizeKeyName(km.getName()) : translated;
                int curGlfw = keyMappingToGlfw(km);
                int defGlfw = keyToGlfw(km.getDefaultKey());

                out.add(new EntryView(
                        "mc:" + km.getName(),
                        modId,
                        modName,
                        cat,
                        label,
                        km.getName(),
                        curGlfw,
                        0,
                        defGlfw,
                        0,
                        false,
                        true,
                        km,
                        null
                ));
            }
        }

        out.sort(Comparator
                .comparing((EntryView e) -> !"liskov".equals(e.modId()))
                .thenComparing(EntryView::modName)
                .thenComparing(EntryView::category)
                .thenComparing(EntryView::label));
        return out;
    }

    /** Returns map of entry ID -> list of conflicting entry labels (non-empty only when duplicate binding exists). */
    public Map<String, List<String>> findConflicts(List<EntryView> entries) {
        Map<Long, List<EntryView>> byChord = new LinkedHashMap<>();
        for (EntryView e : entries) {
            if (e.isUnbound()) continue;
            long chord = (((long) normalizeMods(e.currentMods())) << 32) | (e.currentGlfwKey() & 0xFFFFFFFFL);
            byChord.computeIfAbsent(chord, k -> new ArrayList<>()).add(e);
        }
        Map<String, List<String>> conflicts = new LinkedHashMap<>();
        for (List<EntryView> group : byChord.values()) {
            if (group.size() < 2) continue;
            for (EntryView e : group) {
                List<String> others = new ArrayList<>();
                for (EntryView o : group) {
                    if (!o.id().equals(e.id())) {
                        others.add(o.modName() + ": " + o.label());
                    }
                }
                if (!others.isEmpty()) conflicts.put(e.id(), others);
            }
        }
        return conflicts;
    }

    public static String formatBinding(int glfwKey, int mods) {
        if (glfwKey == ShortcutStore.KEY_UNBOUND || glfwKey <= 0) return "Unbound";
        StringBuilder sb = new StringBuilder();
        int m = normalizeMods(mods);
        if ((m & ShortcutStore.MOD_CONTROL) != 0) sb.append("Ctrl+");
        if ((m & ShortcutStore.MOD_SHIFT) != 0) sb.append("Shift+");
        if ((m & ShortcutStore.MOD_ALT) != 0) sb.append("Alt+");
        if ((m & ShortcutStore.MOD_SUPER) != 0) sb.append("Super+");
        sb.append(glfwKeyName(glfwKey));
        return sb.toString();
    }

    public static String formatBinding(EntryView e) {
        if (e.isVanillaKeyMapping() && e.keyMapping() != null) {
            if (e.keyMapping().isUnbound()) return "Unbound";
            if (e.currentGlfwKey() <= 0) return e.keyMapping().getTranslatedKeyMessage().getString();
        }
        return formatBinding(e.currentGlfwKey(), e.currentMods());
    }

    public static int normalizeMods(int mods) {
        // Treat Super as Ctrl on macOS-compatible bindings? Keep distinct flags masked cleanly.
        return mods & (ShortcutStore.MOD_SHIFT | ShortcutStore.MOD_CONTROL | ShortcutStore.MOD_ALT | ShortcutStore.MOD_SUPER);
    }

    private static String resolveKeyMappingModId(KeyMapping km, Set<String> ecoModIds) {
        String catNs = km.getCategory().id().getNamespace();
        if (ecoModIds.contains(catNs)) return catNs;
        String name = km.getName();
        if (name != null && name.startsWith("key.")) {
            String rest = name.substring(4);
            int dot = rest.indexOf('.');
            if (dot > 0) {
                String ns = rest.substring(0, dot);
                if (ecoModIds.contains(ns)) return ns;
            }
        }
        return null;
    }

    private static int keyMappingToGlfw(KeyMapping km) {
        if (km.isUnbound()) return ShortcutStore.KEY_UNBOUND;
        // Read key via saveString() -> "key.keyboard.f8" or InputConstants
        String save = km.saveString();
        if (save == null || save.equals("key.keyboard.unknown")) return ShortcutStore.KEY_UNBOUND;
        return keyFromSaveString(save);
    }

    private static int keyToGlfw(InputConstants.Key key) {
        if (key == null || key == InputConstants.UNKNOWN) return ShortcutStore.KEY_UNBOUND;
        if (key.getType() == InputConstants.Type.KEYBOARD) {
            int g = InputMap.glfwKey(key.getValue());
            if (g > 0) return g;
        }
        return keyFromSaveString(key.getName());
    }

    private static int keyFromSaveString(String save) {
        if (save == null) return ShortcutStore.KEY_UNBOUND;
        if (save.startsWith("key.keyboard.")) {
            String k = save.substring("key.keyboard.".length());
            if (k.length() == 1) {
                char c = Character.toUpperCase(k.charAt(0));
                if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) return c;
            }
            if (k.startsWith("f") && k.length() <= 3) {
                try {
                    int fn = Integer.parseInt(k.substring(1));
                    if (fn >= 1 && fn <= 24) return 289 + fn;
                } catch (NumberFormatException ignored) {}
            }
            return switch (k) {
                case "space" -> 32;
                case "enter" -> 257;
                case "escape" -> 256;
                case "backspace" -> 259;
                case "tab" -> 258;
                case "delete" -> 261;
                case "insert" -> 260;
                case "home" -> 268;
                case "end" -> 269;
                case "page.up" -> 266;
                case "page.down" -> 267;
                case "left" -> 263;
                case "right" -> 262;
                case "up" -> 265;
                case "down" -> 264;
                case "minus" -> 45;
                case "equal" -> 61;
                case "left.bracket" -> 91;
                case "right.bracket" -> 93;
                case "backslash" -> 92;
                case "semicolon" -> 59;
                case "apostrophe" -> 39;
                case "grave.accent" -> 96;
                case "comma" -> 44;
                case "period" -> 46;
                case "slash" -> 47;
                default -> ShortcutStore.KEY_UNBOUND;
            };
        }
        return ShortcutStore.KEY_UNBOUND;
    }

    private static String glfwKeyName(int glfw) {
        if (glfw >= 65 && glfw <= 90) return String.valueOf((char) glfw);
        if (glfw >= 48 && glfw <= 57) return String.valueOf((char) glfw);
        if (glfw >= 290 && glfw <= 313) return "F" + (glfw - 289);
        if (glfw >= 320 && glfw <= 329) return "KP" + (glfw - 320);
        return switch (glfw) {
            case 32 -> "Space";
            case 256 -> "Esc";
            case 257 -> "Enter";
            case 258 -> "Tab";
            case 259 -> "Backspace";
            case 260 -> "Insert";
            case 261 -> "Delete";
            case 262 -> "Right";
            case 263 -> "Left";
            case 264 -> "Down";
            case 265 -> "Up";
            case 266 -> "PgUp";
            case 267 -> "PgDn";
            case 268 -> "Home";
            case 269 -> "End";
            case 45 -> "-";
            case 61 -> "=";
            case 91 -> "[";
            case 93 -> "]";
            case 92 -> "\\";
            case 59 -> ";";
            case 39 -> "'";
            case 96 -> "`";
            case 44 -> ",";
            case 46 -> ".";
            case 47 -> "/";
            default -> "Key#" + glfw;
        };
    }

    private static String translateOrHuman(String raw) {
        if (raw == null || raw.isBlank()) return "General";
        String[] parts = raw.split("[._]");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1).toLowerCase(Locale.ROOT));
        }
        return sb.isEmpty() ? "General" : sb.toString();
    }

    private static String humanizeKeyName(String keyName) {
        if (keyName == null) return "Key";
        int lastDot = keyName.lastIndexOf('.');
        String tail = lastDot >= 0 ? keyName.substring(lastDot + 1) : keyName;
        return translateOrHuman(tail);
    }

    private void saveStore() {
        if (!LiskovFs.isInitialized()) return;
        try {
            store.save(LiskovFs.get().shortcutsFile());
        } catch (IOException e) {
            LOG.warn("[Liskov Shortcuts] Failed saving shortcuts.json", e);
        }
    }
}
