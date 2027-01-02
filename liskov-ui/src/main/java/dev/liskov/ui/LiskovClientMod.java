package dev.liskov.ui;

import com.mojang.blaze3d.platform.InputConstants;
import dev.liskov.core.LiskovFs;
import dev.liskov.core.LiskovMigration;
import dev.liskov.core.LiskovNamespace;
import dev.liskov.core.ReloadWatcher;
import dev.liskov.core.SemanticColor;
import dev.liskov.core.ShortcutStore;
import dev.liskov.net.LiskovSyncClient;
import dev.liskov.ui.explorer.LiskovExplorer;
import dev.liskov.ui.host.LiskovUiHost;
import dev.liskov.ui.menu.MenuOverviewRegistry;
import dev.liskov.ui.shortcut.LiskovShortcutsWindow;
import dev.liskov.ui.shortcut.ShortcutRegistry;
import dev.liskov.ui.theme.MubTheme;
import dev.liskov.ui.theme.MubWidgets;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Fabric Client entrypoint for Liskov: initializes {@link LiskovFs}, runs non-destructive
 * {@link LiskovMigration#migrateLegacyOnce}, boots {@link LiskovSyncClient},
 * registers global keybinds & {@link ShortcutRegistry}, and wires ImGui UI layers into {@link LiskovUiHost}.
 */
public final class LiskovClientMod implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("liskov-client");
    private static final ReloadWatcher WATCHER = new ReloadWatcher();
    private static KeyMapping openExplorerKey;
    private static KeyMapping openShortcutsKey;

    public static ReloadWatcher watcher() {
        return WATCHER;
    }

    public static boolean matchesExplorerKey(int sdlScancode) {
        if (openExplorerKey != null) {
            return openExplorerKey.matches(new KeyEvent(sdlScancode, 0, 0, false));
        }
        return sdlScancode == InputConstants.KEY_F8;
    }

    @Override
    public void onInitializeClient() {
        Path gameDir = FabricLoader.getInstance().getGameDir();
        Path configDir = FabricLoader.getInstance().getConfigDir();
        try {
            LiskovFs fs = LiskovFs.init(gameDir, configDir);
            fs.setClipboardBridge(text -> {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && mc.keyboardHandler != null) mc.keyboardHandler.setClipboard(text);
            });
            LiskovMigration.Receipt receipt = LiskovMigration.migrateLegacyOnce(fs);
            if (receipt != null && !receipt.copiedFiles.isEmpty()) {
                LOG.info("[Liskov] Non-destructively migrated {} file(s) into {}", receipt.copiedFiles.size(), fs.localRoot());
            }
            for (LiskovNamespace ns : fs.namespaces()) {
                WATCHER.watch(ns.id(), ns.rootDir());
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to initialize Liskov filesystem", e);
        }

        MubTheme.loadFromDisk();
        initShortcuts();

        LiskovSyncClient.get().initClientNetworking();
        LiskovSyncClient.get().setErrorListener(msg -> MubWidgets.ToastHost.push("Sync error: " + msg, SemanticColor.DANGER));
        LiskovExplorer.get().init(WATCHER);

        LiskovUiHost.register(MenuOverviewRegistry.get());
        LiskovUiHost.register(LiskovExplorer.get());
        LiskovUiHost.register(LiskovShortcutsWindow.get());

        registerPaletteCommands();

        KeyMapping.Category cat = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("liskov", "main"));
        openExplorerKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.liskov.explorer", InputConstants.KEY_F8, cat));
        openShortcutsKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.liskov.shortcuts", InputConstants.UNKNOWN.getValue(), cat));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (openExplorerKey.consumeClick()) {
                LiskovExplorer.get().toggle();
            }
            while (openShortcutsKey.consumeClick()) {
                LiskovShortcutsWindow.get().toggle();
            }
            WATCHER.pollIfDue(System.currentTimeMillis());
        });
    }

    private static void initShortcuts() {
        ShortcutRegistry reg = ShortcutRegistry.get();
        reg.init();
        reg.register(new ShortcutRegistry.ShortcutSpec(
                "liskov.command_palette", "liskov", "Liskov", "Global",
                "Command Palette", "Open the unified Liskov Command Palette.",
                80 /* P */, ShortcutStore.MOD_CONTROL, true, MubWidgets.CommandPalette::toggle));
        reg.register(new ShortcutRegistry.ShortcutSpec(
                "liskov.shortcuts_combo", "liskov", "Liskov", "Global",
                "Shortcuts Window (Combo)", "Open/close Liskov's unified Shortcuts editor via chord.",
                ShortcutStore.KEY_UNBOUND, 0, true, LiskovShortcutsWindow.get()::toggle));

        reg.register(new ShortcutRegistry.ShortcutSpec(
                "liskov.explorer.search", "liskov", "Liskov", "Explorer",
                "Focus Search", "Jump cursor into Explorer search input.",
                70 /* F */, ShortcutStore.MOD_CONTROL, true, null));
        reg.register(new ShortcutRegistry.ShortcutSpec(
                "liskov.explorer.new_window", "liskov", "Liskov", "Explorer",
                "New Explorer Window", "Spawn an additional side-by-side Explorer window.",
                78 /* N */, ShortcutStore.MOD_CONTROL, true, null));
        reg.register(new ShortcutRegistry.ShortcutSpec(
                "liskov.explorer.new_folder", "liskov", "Liskov", "Explorer",
                "New Folder", "Create a new folder in the active directory.",
                78 /* N */, ShortcutStore.MOD_CONTROL | ShortcutStore.MOD_SHIFT, true, null));
        reg.register(new ShortcutRegistry.ShortcutSpec(
                "liskov.explorer.close_window", "liskov", "Liskov", "Explorer",
                "Close Window", "Close active Explorer window.",
                87 /* W */, ShortcutStore.MOD_CONTROL, true, null));
        reg.register(new ShortcutRegistry.ShortcutSpec(
                "liskov.explorer.select_all", "liskov", "Liskov", "Explorer",
                "Select All", "Select all visible items in current pane.",
                65 /* A */, ShortcutStore.MOD_CONTROL, true, null));
        reg.register(new ShortcutRegistry.ShortcutSpec(
                "liskov.explorer.copy", "liskov", "Liskov", "Explorer",
                "Copy Selection", "Copy selected files/folders.",
                67 /* C */, ShortcutStore.MOD_CONTROL, true, null));
        reg.register(new ShortcutRegistry.ShortcutSpec(
                "liskov.explorer.cut", "liskov", "Liskov", "Explorer",
                "Cut Selection", "Cut selected files/folders.",
                88 /* X */, ShortcutStore.MOD_CONTROL, true, null));
        reg.register(new ShortcutRegistry.ShortcutSpec(
                "liskov.explorer.paste", "liskov", "Liskov", "Explorer",
                "Paste", "Paste copied/cut items.",
                86 /* V */, ShortcutStore.MOD_CONTROL, true, null));
        reg.register(new ShortcutRegistry.ShortcutSpec(
                "liskov.explorer.reload", "liskov", "Liskov", "Explorer",
                "Reload Files", "Trigger immediate ReloadWatcher disk scan.",
                294 /* F5 */, 0, true, null));
        reg.register(new ShortcutRegistry.ShortcutSpec(
                "liskov.explorer.rename", "liskov", "Liskov", "Explorer",
                "Rename Item", "Rename selected file or folder.",
                291 /* F2 */, 0, true, null));
        reg.register(new ShortcutRegistry.ShortcutSpec(
                "liskov.explorer.delete", "liskov", "Liskov", "Explorer",
                "Move to Trash", "Move selected items to .trash/.",
                261 /* Delete */, 0, true, null));
    }

    private static void registerPaletteCommands() {
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "liskov.toggle", "Liskov: Toggle File Explorer (F8)", "Lk", SemanticColor.FOCUS,
                () -> LiskovExplorer.get().toggle()));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "liskov.shortcuts", "Liskov: Open Unified Shortcuts & Keybinds", "Kb", SemanticColor.META,
                () -> LiskovShortcutsWindow.get().open("")));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "liskov.new_window", "Liskov: Open New Explorer Window (Ctrl+N)", "Lk", SemanticColor.PLAYER,
                () -> {
                    LiskovExplorer.get().setOpen(true);
                    LiskovExplorer.get().spawnSecondWindow();
                }));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "liskov.toggle_menu_card", "Liskov: Toggle Title/Pause Menu Card", "Lk", SemanticColor.INK_MUTED,
                () -> {
                    MubTheme.config().showMenuOverview = !MubTheme.config().showMenuOverview;
                    MubTheme.saveToDisk();
                    MubWidgets.ToastHost.push(
                            MubTheme.config().showMenuOverview ? "Menu card visible" : "Menu card hidden",
                            SemanticColor.FOCUS);
                }));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "liskov.reload", "Liskov: Force ReloadWatcher Scan Now (F5)", "Fs", SemanticColor.MR,
                () -> {
                    WATCHER.reloadNow();
                    MubWidgets.ToastHost.push("ReloadWatcher scan complete", SemanticColor.MR);
                }));
        for (MubTheme.Preset p : MubTheme.Preset.values()) {
            MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                    "liskov.theme." + p.id, "Theme: Switch to " + p.displayName, "Th", SemanticColor.META,
                    () -> MubTheme.setPreset(p)));
        }
    }
}
