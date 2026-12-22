package dev.liskov.extras.neurath.client.ui;

import dev.liskov.core.SemanticColor;
import dev.liskov.ui.host.LiskovUiHost;
import dev.liskov.ui.host.UiLayer;
import dev.liskov.ui.theme.MubTheme;
import dev.liskov.ui.theme.MubWidgets;
import dev.liskov.extras.neurath.client.NeurathClientState;
import dev.liskov.extras.neurath.client.spectate.ClientSpectateController;
import dev.liskov.extras.neurath.core.TeleportFavoritesStore;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImString;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Compact Liskov ImGui panel for selecting and teleporting/spectating to online players
 * or saved Favorite locations, plus adjusting Spectator fly speed.
 */
public final class TeleportWindow implements UiLayer {
    public enum Tab {
        PLAYERS,
        FAVORITES
    }

    private static final TeleportWindow INSTANCE = new TeleportWindow();

    private final ImBoolean open = new ImBoolean(false);
    private Tab activeTab = Tab.PLAYERS;

    private final ImString playerSearchBuf = new ImString(48);
    private final ImString favSearchBuf = new ImString(48);
    private final ImString newFavNameBuf = new ImString(64);
    private final ImString renameBuf = new ImString(64);

    private String selectedPlayerUuid;
    private String selectedFavoriteId;
    private String renamingFavoriteId;

    private TeleportWindow() {}

    public static TeleportWindow get() {
        return INSTANCE;
    }

    public boolean isOpen() {
        return open.get();
    }

    public void setOpen(boolean value) {
        open.set(value);
        if (value) {
            TransitDiagramWindow.releaseMouseIfGrabbed();
        } else {
            renamingFavoriteId = null;
            LiskovUiHost.regrabMouseIfFree();
        }
    }

    public void toggle() {
        setOpen(!open.get());
    }

    public void openTab(Tab tab) {
        this.activeTab = tab == null ? Tab.PLAYERS : tab;
        setOpen(true);
    }

    @Override
    public String id() {
        return "neurath.teleport";
    }

    @Override
    public int order() {
        return 42;
    }

    @Override
    public boolean visible() {
        return open.get();
    }

    @Override
    public boolean blocksMouseGrab() {
        return open.get();
    }

    @Override
    public boolean wantsKey(int key, int scancode, int action, int mods) {
        if (!open.get()) return false;
        // Always allow F1, F2, F3, F11
        if (key == 290 || key == 291 || key == 292 || key == 300) {
            return false;
        }
        // Escape (256) closes window
        if (key == 256 && action == 1) {
            setOpen(false);
            return true;
        }
        return true;
    }

    @Override
    public void draw() {
        if (!open.get()) return;

        var vp = ImGui.getMainViewport();
        float winW = Math.min(460f, vp.getSizeX() - 40f);
        float winH = Math.min(500f, vp.getSizeY() - 60f);
        ImGui.setNextWindowPos(
                vp.getPosX() + (vp.getSizeX() - winW) * 0.5f,
                vp.getPosY() + (vp.getSizeY() - winH) * 0.5f,
                ImGuiCond.FirstUseEver
        );
        ImGui.setNextWindowSize(winW, winH, ImGuiCond.FirstUseEver);

        int flags = ImGuiWindowFlags.NoCollapse;
        if (ImGui.begin("NEURATH // TELEPORT & FAVORITES##neurath_teleport_win", open, flags)) {
            drawHeaderBar();
            ImGui.separator();
            ImGui.spacing();

            if (activeTab == Tab.PLAYERS) {
                drawPlayersTab();
            } else {
                drawFavoritesTab();
            }
        }
        ImGui.end();

        if (!open.get()) {
            renamingFavoriteId = null;
            LiskovUiHost.regrabMouseIfFree();
        }
    }

    private void drawHeaderBar() {
        if (MubWidgets.termButton("PLAYERS", activeTab == Tab.PLAYERS ? SemanticColor.FOCUS : SemanticColor.INK_MUTED, 96f, 22f)) {
            activeTab = Tab.PLAYERS;
        }
        ImGui.sameLine(0f, 4f);
        if (MubWidgets.termButton("FAVORITES", activeTab == Tab.FAVORITES ? SemanticColor.CTA : SemanticColor.INK_MUTED, 96f, 22f)) {
            activeTab = Tab.FAVORITES;
        }

        ClientSpectateController ctrl = ClientSpectateController.get();
        ImGui.sameLine(0f, 12f);
        MubTheme.textColored(MubTheme.DIM, "SPEC SPEED:");
        ImGui.sameLine(0f, 4f);
        if (MubWidgets.termButton("-", SemanticColor.INK_MUTED, 22f, 22f)) {
            ctrl.setSpectatorSpeedMultiplier(ctrl.spectatorSpeedMultiplier() - 0.5f);
        }
        ImGui.sameLine(0f, 3f);
        MubTheme.textColored(MubTheme.PLAYER, String.format(Locale.ROOT, "%.1fx", ctrl.spectatorSpeedMultiplier()));
        ImGui.sameLine(0f, 3f);
        if (MubWidgets.termButton("+", SemanticColor.INK_MUTED, 22f, 22f)) {
            ctrl.setSpectatorSpeedMultiplier(ctrl.spectatorSpeedMultiplier() + 0.5f);
        }

        if (ctrl.isSpectating()) {
            ImGui.sameLine(0f, 10f);
            if (MubWidgets.termButton("RETURN##neurath_tp_return", SemanticColor.WARN)) {
                ctrl.returnToAnchor();
            }
        }
    }

    private void drawPlayersTab() {
        ImGui.setNextItemWidth(-1f);
        ImGui.inputTextWithHint("##tp_player_search", "Filter online players...", playerSearchBuf);
        ImGui.spacing();

        List<PlayerInfo> players = collectOnlinePlayers(playerSearchBuf.get());
        Minecraft mc = Minecraft.getInstance();
        String selfUuid = (mc != null && mc.player != null) ? mc.player.getUUID().toString() : "";

        float footerH = 38f;
        if (ImGui.beginChild("##tp_players_list", 0f, -footerH, true)) {
            if (players.isEmpty()) {
                MubTheme.textColored(MubTheme.DIM, "No matching online players.");
            } else {
                for (PlayerInfo info : players) {
                    String uuid = info.getProfile().id().toString();
                    String name = info.getProfile().name();
                    boolean isSelf = uuid.equals(selfUuid);
                    boolean selected = uuid.equals(selectedPlayerUuid);

                    String modeTag = info.getGameMode() != null
                            ? info.getGameMode().getName().toUpperCase(Locale.ROOT)
                            : "";
                    String label = name + (isSelf ? " (you)" : "") + (modeTag.isEmpty() ? "" : "  [" + modeTag + "]");

                    if (ImGui.selectable(label + "##pl_" + uuid, selected)) {
                        selectedPlayerUuid = uuid;
                    }
                    if (!isSelf && ImGui.isItemHovered() && ImGui.isMouseDoubleClicked(0)) {
                        ClientSpectateController.get().teleportToPlayer(uuid, name, false);
                    }
                }
            }
        }
        ImGui.endChild();

        PlayerInfo chosen = findSelectedPlayer(players, selectedPlayerUuid);
        boolean canTp = chosen != null && !chosen.getProfile().id().toString().equals(selfUuid);

        ImGui.spacing();
        if (!canTp) ImGui.beginDisabled();
        if (MubWidgets.termButton("TELEPORT", SemanticColor.CTA, 120f, 24f) && chosen != null) {
            ClientSpectateController.get().teleportToPlayer(
                    chosen.getProfile().id().toString(),
                    chosen.getProfile().name(),
                    false);
        }
        ImGui.sameLine(0f, 6f);
        if (MubWidgets.termButton("SPECTATE", SemanticColor.PLAYER, 120f, 24f) && chosen != null) {
            ClientSpectateController.get().teleportToPlayer(
                    chosen.getProfile().id().toString(),
                    chosen.getProfile().name(),
                    true);
        }
        if (!canTp) ImGui.endDisabled();

        if (chosen != null) {
            ImGui.sameLine(0f, 10f);
            MubTheme.textColored(MubTheme.DIM, "Selected: " + chosen.getProfile().name());
        }
    }

    private void drawFavoritesTab() {
        TeleportFavoritesStore store = NeurathClientState.get().favorites();
        if (store == null) {
            MubTheme.textColored(MubTheme.colorFor(SemanticColor.DANGER), "Favorites storage not initialized.");
            return;
        }

        // Save current position bar
        ImGui.setNextItemWidth(-135f);
        ImGui.inputTextWithHint("##new_fav_name", "New favorite name...", newFavNameBuf);
        ImGui.sameLine(0f, 6f);
        if (MubWidgets.termButton("+ SAVE HERE", SemanticColor.MR, 128f, 22f)) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.player != null) {
                String dim = mc.level != null ? mc.level.dimension().identifier().toString() : "minecraft:overworld";
                TeleportFavoritesStore.FavoriteLocation added = store.add(
                        newFavNameBuf.get(),
                        dim,
                        mc.player.getX(),
                        mc.player.getY(),
                        mc.player.getZ(),
                        mc.player.getYRot(),
                        mc.player.getXRot()
                );
                selectedFavoriteId = added.id;
                newFavNameBuf.set("");
                MubWidgets.ToastHost.push("Saved favorite: " + added.name, SemanticColor.MR);
            }
        }

        ImGui.spacing();
        ImGui.setNextItemWidth(-1f);
        ImGui.inputTextWithHint("##fav_search", "Filter favorites...", favSearchBuf);
        ImGui.spacing();

        String filter = favSearchBuf.get().trim().toLowerCase(Locale.ROOT);
        List<TeleportFavoritesStore.FavoriteLocation> allFavs = store.list();
        List<TeleportFavoritesStore.FavoriteLocation> filtered = new ArrayList<>();
        for (TeleportFavoritesStore.FavoriteLocation loc : allFavs) {
            if (filter.isEmpty()
                    || loc.name.toLowerCase(Locale.ROOT).contains(filter)
                    || loc.shortDimensionName().toLowerCase(Locale.ROOT).contains(filter)) {
                filtered.add(loc);
            }
        }

        float footerH = (renamingFavoriteId != null) ? 68f : 38f;
        if (ImGui.beginChild("##tp_favorites_list", 0f, -footerH, true)) {
            if (filtered.isEmpty()) {
                MubTheme.textColored(MubTheme.DIM, allFavs.isEmpty()
                        ? "No favorites saved yet. Use + SAVE HERE above."
                        : "No matching favorites.");
            } else {
                for (TeleportFavoritesStore.FavoriteLocation loc : filtered) {
                    boolean selected = loc.id.equals(selectedFavoriteId);
                    String row = loc.name + "  [" + loc.shortDimensionName() + " · " + loc.formattedCoords() + "]";
                    if (ImGui.selectable(row + "##fav_" + loc.id, selected)) {
                        selectedFavoriteId = loc.id;
                    }
                    if (ImGui.isItemHovered() && ImGui.isMouseDoubleClicked(0)) {
                        ClientSpectateController.get().teleportToPoint(
                                loc.dimensionId, loc.x, loc.y, loc.z, loc.yaw, loc.pitch, loc.name, false);
                    }
                }
            }
        }
        ImGui.endChild();

        TeleportFavoritesStore.FavoriteLocation chosen = store.findById(selectedFavoriteId);
        if (renamingFavoriteId != null && chosen != null && renamingFavoriteId.equals(chosen.id)) {
            ImGui.setNextItemWidth(-140f);
            ImGui.inputText("##fav_rename_input", renameBuf);
            ImGui.sameLine(0f, 4f);
            if (MubWidgets.termButton("APPLY", SemanticColor.MR, 64f, 20f)) {
                store.rename(chosen.id, renameBuf.get());
                renamingFavoriteId = null;
            }
            ImGui.sameLine(0f, 4f);
            if (MubWidgets.termButton("CANCEL", SemanticColor.INK_MUTED, 64f, 20f)) {
                renamingFavoriteId = null;
            }
        }

        ImGui.spacing();
        boolean hasChosen = chosen != null;
        if (!hasChosen) ImGui.beginDisabled();
        if (MubWidgets.termButton("TELEPORT", SemanticColor.CTA, 100f, 24f) && chosen != null) {
            ClientSpectateController.get().teleportToPoint(
                    chosen.dimensionId, chosen.x, chosen.y, chosen.z, chosen.yaw, chosen.pitch, chosen.name, false);
        }
        ImGui.sameLine(0f, 6f);
        if (MubWidgets.termButton("SPECTATE", SemanticColor.PLAYER, 100f, 24f) && chosen != null) {
            ClientSpectateController.get().teleportToPoint(
                    chosen.dimensionId, chosen.x, chosen.y, chosen.z, chosen.yaw, chosen.pitch, chosen.name, true);
        }
        ImGui.sameLine(0f, 6f);
        if (MubWidgets.termButton("RENAME", SemanticColor.FOCUS, 78f, 24f) && chosen != null) {
            renamingFavoriteId = chosen.id;
            renameBuf.set(chosen.name);
        }
        ImGui.sameLine(0f, 6f);
        if (MubWidgets.termButton("DELETE", SemanticColor.DANGER, 78f, 24f) && chosen != null) {
            store.remove(chosen.id);
            if (chosen.id.equals(selectedFavoriteId)) selectedFavoriteId = null;
            if (chosen.id.equals(renamingFavoriteId)) renamingFavoriteId = null;
        }
        if (!hasChosen) ImGui.endDisabled();
    }

    private static List<PlayerInfo> collectOnlinePlayers(String rawFilter) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return List.of();
        ClientPacketListener conn = mc.getConnection();
        if (conn == null) return List.of();

        String filter = rawFilter == null ? "" : rawFilter.trim().toLowerCase(Locale.ROOT);
        List<PlayerInfo> out = new ArrayList<>();
        for (PlayerInfo info : conn.getOnlinePlayers()) {
            if (info == null || info.getProfile() == null || info.getProfile().name() == null) continue;
            if (filter.isEmpty() || info.getProfile().name().toLowerCase(Locale.ROOT).contains(filter)) {
                out.add(info);
            }
        }
        out.sort(Comparator.comparing(p -> p.getProfile().name().toLowerCase(Locale.ROOT)));
        return out;
    }

    private static PlayerInfo findSelectedPlayer(List<PlayerInfo> players, String uuid) {
        if (uuid == null) return null;
        for (PlayerInfo p : players) {
            if (uuid.equals(p.getProfile().id().toString())) {
                return p;
            }
        }
        return null;
    }
}
