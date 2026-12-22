package dev.liskov.extras.neurath.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.liskov.core.SemanticColor;
import dev.liskov.core.vcs.VcsStore;
import dev.liskov.net.LiskovReloadBus;
import dev.liskov.net.LiskovSyncClient;
import dev.liskov.ui.explorer.FileActionRegistry;
import dev.liskov.ui.host.LiskovUiHost;
import dev.liskov.ui.theme.MubWidgets;
import dev.liskov.extras.neurath.NeurathMod;
import dev.liskov.extras.neurath.client.jm.JmFullscreenToolStripLayer;
import dev.liskov.extras.neurath.client.share.ClientShareManager;
import dev.liskov.extras.neurath.client.spectate.ClientSpectateController;
import dev.liskov.extras.neurath.client.ui.SpectateHudPillLayer;
import dev.liskov.extras.neurath.client.ui.TeleportWindow;
import dev.liskov.extras.neurath.client.ui.TransitDiagramWindow;
import dev.liskov.extras.neurath.client.ui.TransitShareModal;
import dev.liskov.extras.neurath.core.TransitNetwork;
import dev.liskov.extras.neurath.core.TransitShareCodec;
import dev.liskov.extras.neurath.core.TransitStorage;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

/**
 * Fabric Client entrypoint for Neurath.
 * Wires Liskov storage/UI layers, Spectate & Share networking, JourneyMap tool strip,
 * Liskov Explorer actions, and Command Palette entries.
 */
public final class NeurathClientMod implements ClientModInitializer {
    private static final NeurathClientMod INSTANCE = new NeurathClientMod();
    private static KeyMapping spectateKey;
    private static KeyMapping diagramKey;
    private static KeyMapping teleportKey;

    /** How to leave spectating: the bound key, or the command palette while none is bound. */
    public static String returnKeyHint() {
        return spectateKey == null || spectateKey.isUnbound() ? "Ctrl+P"
                : spectateKey.getTranslatedKeyMessage().getString().toUpperCase(java.util.Locale.ROOT);
    }

    public static void initClient() {
        INSTANCE.onInitializeClient();
    }

    @Override
    public void onInitializeClient() {
        NeurathClientState.get().initStorage();
        ClientSpectateController.get().initNetworking();
        ClientShareManager.get().initNetworking();
        LiskovSyncClient.get().setOpen(VcsStore.repoIdFor(NeurathClientState.SERVER_SYNC_RELATIVE_PATH), true);

        // Register Liskov ImGui layers
        LiskovUiHost.register(SpectateHudPillLayer.get());
        LiskovUiHost.register(JmFullscreenToolStripLayer.get());
        LiskovUiHost.register(TransitDiagramWindow.get());
        LiskovUiHost.register(TeleportWindow.get());

        // Reload transit network when Liskov Sync updates a .ntransit file on a server drive
        LiskovReloadBus.subscribe(notice -> {
            if (notice == null || notice.relativePath() == null || !notice.relativePath().endsWith(".ntransit")) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            Runnable apply = () -> {
                boolean updated = NeurathClientState.get().applySyncedFromServerDrive(
                        notice.driveId(), notice.relativePath(), notice.versionNum(), notice.authorName());
                if (updated) {
                    TransitDiagramWindow.get().requestFitView();
                    TransitDiagramWindow.get().showSyncConflict();
                    MubWidgets.ToastHost.push(
                            "A different server transit map is ready. Choose which version to keep.",
                            SemanticColor.WARN);
                }
            };
            if (mc != null) mc.execute(apply);
            else apply.run();
        });

        // Switch network context per world/server on join and reset session state on disconnect
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) ->
                client.execute(() -> NeurathClientState.get().loadForContext(resolveCurrentContextKey())));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
                client.execute(() -> {
                    ClientSpectateController.get().resetOnDisconnect();
                    ClientShareManager.get().resetOnDisconnect();
                }));

        // Register keybindings. Spectate and teleport start unbound: V is "hold to print" and K is Manhattan's Capture menu.
        KeyMapping.Category cat = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(NeurathMod.MOD_ID, "main"));
        spectateKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.neurath.spectate", InputConstants.UNKNOWN.getValue(), cat));
        diagramKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.neurath.diagram", InputConstants.KEY_N, cat));
        teleportKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.neurath.teleport", InputConstants.UNKNOWN.getValue(), cat));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            ClientSpectateController.get().tickSpectatorSpeed(mc);
            while (spectateKey.consumeClick()) {
                ClientSpectateController.get().toggleStandalone();
            }
            while (diagramKey.consumeClick()) {
                TransitDiagramWindow.get().toggle();
            }
            while (teleportKey.consumeClick()) {
                TeleportWindow.get().toggle();
            }
        });

        registerExplorerActions();
        registerCommandPalette();
    }

    private static void registerExplorerActions() {
        FileActionRegistry.registerAction(new FileActionRegistry.Action(
                "neurath.import_file",
                "IMPORT IN NEURATH",
                SemanticColor.CTA,
                ft -> ft != null && TransitStorage.FILE_TYPE_ID.equals(ft.id()),
                path -> {
                    TransitStorage storage = NeurathClientState.get().storage();
                    if (storage == null) return;
                    try {
                        TransitNetwork loaded = storage.loadStrict(path);
                        TransitDiagramWindow.get().setOpen(true);
                        TransitDiagramWindow.get().shareModal().openImportPreview(loaded, path.getFileName().toString());
                    } catch (Exception e) {
                        MubWidgets.ToastHost.push("Import failed: " + e.getMessage(), SemanticColor.DANGER);
                    }
                }
        ));

        FileActionRegistry.registerAction(new FileActionRegistry.Action(
                "neurath.copy_file_code",
                "COPY SHARE CODE",
                SemanticColor.FOCUS,
                ft -> ft != null && TransitStorage.FILE_TYPE_ID.equals(ft.id()),
                path -> {
                    TransitStorage storage = NeurathClientState.get().storage();
                    if (storage == null) return;
                    try {
                        TransitNetwork loaded = storage.loadStrict(path);
                        String code = TransitShareCodec.encode(loaded);
                        TransitShareModal.copyToClipboard(code);
                        MubWidgets.ToastHost.push(
                                "Copied share code for " + loaded.networkName + " (" + code.length() + " chars)",
                                SemanticColor.MR);
                    } catch (Exception e) {
                        MubWidgets.ToastHost.push("Failed encoding share code: " + e.getMessage(), SemanticColor.DANGER);
                    }
                }
        ));
    }

    private static void registerCommandPalette() {
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "neurath.diagram", "Neurath: Open Transit Diagram (N / J Menu)", "Nt", SemanticColor.FOCUS,
                () -> TransitDiagramWindow.get().toggle()));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "neurath.share", "Neurath: Share / Import Transit Diagram", "Nt", SemanticColor.CTA,
                () -> {
                    TransitDiagramWindow.get().setOpen(true);
                    TransitDiagramWindow.get().shareModal().openSmart();
                }));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "neurath.copy_code", "Neurath: Copy Transit Share Code", "Nt", SemanticColor.MR,
                () -> {
                    TransitNetwork net = NeurathClientState.get().network();
                    String code = TransitShareCodec.encode(net);
                    TransitShareModal.copyToClipboard(code);
                    MubWidgets.ToastHost.push(
                            "Copied share code (" + code.length() + " chars · " + net.stations.size() + " stn, " + net.lines.size() + " lines)",
                            SemanticColor.MR);
                }));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "neurath.paste_import", "Neurath: Import Transit Diagram from Clipboard", "Nt", SemanticColor.PLAYER,
                () -> {
                    TransitDiagramWindow.get().setOpen(true);
                    TransitDiagramWindow.get().shareModal().openImportFromClipboard();
                }));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "neurath.spectate", "Neurath: Toggle Spectate / Return to Anchor", "Sp", SemanticColor.PLAYER,
                () -> ClientSpectateController.get().toggleStandalone()));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "neurath.teleport", "Neurath: Open Teleport & Favorites Menu", "Tp", SemanticColor.CTA,
                () -> TeleportWindow.get().toggle()));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "neurath.add_station", "Neurath: Add Transit Station at Current Position", "Nt", SemanticColor.MR,
                () -> {
                    Minecraft mc = Minecraft.getInstance();
                    if (mc != null && mc.player != null) {
                        String dim = mc.level != null ? mc.level.dimension().identifier().toString() : "minecraft:overworld";
                        TransitDiagramWindow.get().editModal().openNewStation(
                                dim,
                                (int) Math.floor(mc.player.getX()),
                                (int) Math.floor(mc.player.getY()),
                                (int) Math.floor(mc.player.getZ())
                        );
                    }
                }));
    }

    private static String resolveCurrentContextKey() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return "default";
        if (mc.getCurrentServer() != null && mc.getCurrentServer().ip != null) {
            return "server_" + mc.getCurrentServer().ip;
        }
        if (mc.getSingleplayerServer() != null) {
            return "world_" + mc.getSingleplayerServer().getWorldData().getLevelName();
        }
        return "default";
    }
}
