package dev.liskov.extras;

import com.mojang.blaze3d.platform.InputConstants;
import dev.liskov.core.SemanticColor;
import dev.liskov.core.ShortcutStore;
import dev.liskov.extras.printer.net.LiskovPrinterClient;
import dev.liskov.extras.printer.ui.LiskovPrinterPanel;
import dev.liskov.extras.printer.ui.PrinterUiConfigStore;
import dev.liskov.ui.explorer.LiskovExplorer;
import dev.liskov.ui.host.LiskovUiHost;
import dev.liskov.ui.shortcut.ShortcutRegistry;
import dev.liskov.ui.theme.MubWidgets;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

/**
 * Fabric Client entrypoint for Liskov Extras: boots {@link LiskovPrinterClient}, registers
 * {@link LiskovPrinterPanel} into {@link LiskovUiHost}, wires shortcuts, Command Palette entries,
 * keybinds, and Explorer quick actions.
 */
public final class LiskovExtrasClientMod implements ClientModInitializer {
    private static KeyMapping togglePrinterKey;
    private static KeyMapping openPrinterPanelKey;

    @Override
    public void onInitializeClient() {
        initServerPrinter();
        LiskovUiHost.register(LiskovPrinterPanel.get());

        ShortcutRegistry reg = ShortcutRegistry.get();
        reg.register(new ShortcutRegistry.ShortcutSpec(
                "liskov.printer_panel_combo", "liskov_extras", "Liskov Extras", "Global",
                "Server Printer Panel (Combo)", "Open/close Liskov's Server Printer panel via chord.",
                ShortcutStore.KEY_UNBOUND, 0, true, LiskovPrinterPanel.get()::toggle));

        LiskovExplorer.registerGlobalKeyHandler((key, scancode, action, mods) -> {
            if (ShortcutRegistry.get().matches("liskov.printer_panel_combo", key, mods)
                    && !LiskovUiHost.imguiWantsTextInput()) {
                LiskovPrinterPanel.get().toggle();
                return true;
            }
            return false;
        });

        LiskovExplorer.registerToolbarAction(new LiskovExplorer.ToolbarAction(
                "printer",
                "PRINTER",
                "Server-Side Litematica Printer",
                "Configure & toggle Liskov's fast server-side schematic printer.",
                () -> LiskovPrinterClient.get().isEnabled() ? SemanticColor.MR : SemanticColor.INK_MUTED,
                () -> LiskovPrinterPanel.get().setOpen(true)
        ));

        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "liskov.printer.toggle", "Liskov Extras: Toggle Server-Side Printer (F9)", "Pr", SemanticColor.MR,
                LiskovExtrasClientMod::togglePrinterWithToast));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "liskov.printer.panel", "Liskov Extras: Open Server-Side Printer Settings", "Pr", SemanticColor.PLAYER,
                () -> LiskovPrinterPanel.get().setOpen(true)));

        KeyMapping.Category cat = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("liskov_extras", "main"));
        togglePrinterKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.liskov_extras.printer_toggle", InputConstants.KEY_F9, cat));
        openPrinterPanelKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.liskov_extras.printer_panel", InputConstants.UNKNOWN.getValue(), cat));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (togglePrinterKey.consumeClick()) {
                togglePrinterWithToast();
            }
            while (openPrinterPanelKey.consumeClick()) {
                LiskovPrinterPanel.get().toggle();
            }
        });
    }

    private static void initServerPrinter() {
        LiskovPrinterClient printer = LiskovPrinterClient.get();
        printer.initClientNetworking();
        PrinterUiConfigStore.PrinterUiConfig pc = PrinterUiConfigStore.load();
        printer.applyPersistedSettings(
                pc.enabled,
                pc.blocksPerTick,
                pc.reach,
                pc.usePrinterModRange,
                pc.fixWrongStates,
                pc.copySignText,
                pc.showHudPill,
                pc.redstoneSafe
        );
        printer.setOnConfigChanged(() -> {
            PrinterUiConfigStore.PrinterUiConfig dst = new PrinterUiConfigStore.PrinterUiConfig();
            dst.enabled = printer.isEnabled();
            dst.blocksPerTick = printer.blocksPerTick();
            dst.reach = printer.reach();
            dst.usePrinterModRange = printer.usePrinterModRange();
            dst.fixWrongStates = printer.fixWrongStates();
            dst.redstoneSafe = printer.redstoneSafe();
            dst.copySignText = printer.copySignText();
            dst.showHudPill = printer.showHudPill();
            PrinterUiConfigStore.save(dst);
        });
    }

    private static void togglePrinterWithToast() {
        boolean on = LiskovPrinterClient.get().toggle();
        if (!on) {
            MubWidgets.ToastHost.push("Server Printer: OFF (Client fallback)", SemanticColor.INK_MUTED);
        } else if (LiskovPrinterClient.get().isServerAllowed()) {
            MubWidgets.ToastHost.push("Server Printer: ON (" + LiskovPrinterClient.get().effectiveMaxBlocksPerTick() + "/tick)", SemanticColor.MR);
        } else if (!LiskovPrinterClient.get().isServerSupported()) {
            MubWidgets.ToastHost.push("Server Printer: ON (waiting for Liskov Extras server)", SemanticColor.WARN);
        } else {
            MubWidgets.ToastHost.push("Server Printer: ON (blocked by server config)", SemanticColor.DANGER);
        }
    }
}
