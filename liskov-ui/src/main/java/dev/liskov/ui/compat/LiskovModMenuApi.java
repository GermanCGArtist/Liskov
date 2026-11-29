package dev.liskov.ui.compat;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import dev.liskov.ui.shortcut.ShortcutRegistry;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Optional Mod Menu entrypoint exposing Liskov's Unified Shortcuts & Printer settings screen
 * for Liskov itself and any Liskov-based mod without its own Mod Menu config screen.
 */
public final class LiskovModMenuApi implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return parent -> new LiskovModMenuScreen(parent, null);
    }

    @Override
    public Map<String, ConfigScreenFactory<?>> getProvidedConfigScreenFactories() {
        Map<String, ConfigScreenFactory<?>> map = new LinkedHashMap<>();
        for (String modId : ShortcutRegistry.get().discoverEcosystemMods().keySet()) {
            if ("liskov".equals(modId)) continue;
            map.put(modId, parent -> new LiskovModMenuScreen(parent, modId));
        }
        return map;
    }
}
