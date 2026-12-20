package dev.liskov.extras.neurath.client.ui;

import dev.liskov.core.LiskovFs;
import dev.liskov.core.SemanticColor;
import dev.liskov.net.LiskovSyncClient;
import dev.liskov.ui.explorer.FilePickerModal;
import dev.liskov.ui.host.LiskovUiHost;
import dev.liskov.ui.theme.MubTheme;
import dev.liskov.ui.theme.MubWidgets;
import dev.liskov.extras.neurath.client.NeurathClientState;
import dev.liskov.extras.neurath.client.share.ClientShareManager;
import dev.liskov.extras.neurath.core.TransitLine;
import dev.liskov.extras.neurath.core.TransitNetwork;
import dev.liskov.extras.neurath.core.TransitNetworkMerger;
import dev.liskov.extras.neurath.core.TransitShareCodec;
import dev.liskov.extras.neurath.core.TransitStorage;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImString;
import net.minecraft.client.Minecraft;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;

/**
 * Liskov ImGui modal for effortless transit diagram sharing and importing via:
 * <ul>
 *     <li>1-click clipboard Share Codes ({@code NEURATH1:...})</li>
 *     <li>Direct in-game player-to-player sharing ({@code neurath:share}) + session Inbox</li>
 *     <li>{@code .ntransit} file export, Liskov FilePickerModal browsing, and OS Explorer reveal</li>
 *     <li>Liskov Server Drive Publish / Pull</li>
 * </ul>
 */
public final class TransitShareModal {
    public enum Tab {
        SHARE,
        IMPORT,
        INBOX
    }

    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());

    private boolean open;
    private Tab activeTab = Tab.SHARE;

    private final ImString networkNameBuf = new ImString(80);
    private final ImString sendNoteBuf = new ImString(120);
    private final ImString importCodeBuf = new ImString(128 * 1024);
    private final ImString importPathBuf = new ImString(512);

    private String lastCopiedCodeInfo = "";
    private Path lastExportedFile;

    private TransitNetwork previewNetwork;
    private TransitShareCodec.NetworkSummary previewSummary;
    private String previewSourceLabel = "";
    private String previewError;
    private String previewInboxId;

    public boolean isOpen() {
        return open;
    }

    public void close() {
        boolean wasOpen = open;
        open = false;
        if (wasOpen) {
            LiskovUiHost.regrabMouseIfFree();
        }
    }

    public void openSmart() {
        if (ClientShareManager.get().pendingCount() > 0) {
            openTab(Tab.INBOX);
        } else {
            openShareTab();
        }
    }

    public void openShareTab() {
        openTab(Tab.SHARE);
    }

    public void openImportTab() {
        openTab(Tab.IMPORT);
    }

    public void openImportFromClipboard() {
        openTab(Tab.IMPORT);
        pasteClipboardIntoPreview();
    }

    public void openImportPreview(TransitNetwork net, String sourceLabel) {
        openTab(Tab.IMPORT);
        setPreview(net, sourceLabel, null);
    }

    public void openInboxItemPreview(ClientShareManager.IncomingShare item) {
        if (item == null) return;
        openTab(Tab.IMPORT);
        setPreview(item.network(), "from " + item.senderName(), item.id());
    }

    private void openTab(Tab tab) {
        this.activeTab = tab;
        TransitNetwork cur = NeurathClientState.get().network();
        this.networkNameBuf.set(cur != null && cur.networkName != null ? cur.networkName : "Default Transit Network");
        this.open = true;
        TransitDiagramWindow.releaseMouseIfGrabbed();
        ClientShareManager.get().requestPeers();
    }

    public void draw() {
        if (!open) return;

        var vp = ImGui.getMainViewport();
        float winW = Math.min(580f, vp.getSizeX() - 60f);
        float winH = Math.min(540f, vp.getSizeY() - 60f);
        ImGui.setNextWindowPos(
                vp.getPosX() + (vp.getSizeX() - winW) * 0.5f,
                vp.getPosY() + (vp.getSizeY() - winH) * 0.5f,
                ImGuiCond.Appearing
        );
        ImGui.setNextWindowSize(winW, winH, ImGuiCond.FirstUseEver);

        int flags = ImGuiWindowFlags.NoCollapse;
        if (ImGui.begin("NEURATH // SHARE & IMPORT##neurath_share_modal", flags)) {
            drawTabBar();
            ImGui.separator();
            ImGui.spacing();

            if (ImGui.beginChild("##share_modal_body", 0f, 0f, false)) {
                switch (activeTab) {
                    case SHARE -> drawShareTab();
                    case IMPORT -> drawImportTab();
                    case INBOX -> drawInboxTab();
                }
            }
            ImGui.endChild();
        }
        ImGui.end();
    }

    private void drawTabBar() {
        int pending = ClientShareManager.get().pendingCount();
        if (MubWidgets.termButton("SHARE", activeTab == Tab.SHARE ? SemanticColor.FOCUS : SemanticColor.INK_MUTED, 92f, 22f)) {
            activeTab = Tab.SHARE;
            ClientShareManager.get().requestPeers();
        }
        ImGui.sameLine(0f, 4f);
        if (MubWidgets.termButton("IMPORT", activeTab == Tab.IMPORT ? SemanticColor.FOCUS : SemanticColor.INK_MUTED, 92f, 22f)) {
            activeTab = Tab.IMPORT;
        }
        ImGui.sameLine(0f, 4f);
        String inboxLabel = pending > 0 ? "INBOX (" + pending + ")" : "INBOX";
        SemanticColor inboxTone = activeTab == Tab.INBOX
                ? SemanticColor.FOCUS
                : (pending > 0 ? SemanticColor.WARN : SemanticColor.INK_MUTED);
        if (MubWidgets.termButton(inboxLabel, inboxTone, 108f, 22f)) {
            activeTab = Tab.INBOX;
        }

        float closeW = 74f;
        float rightX = ImGui.getWindowContentRegionMaxX() - closeW;
        if (rightX > ImGui.getCursorPosX() + 10f) {
            ImGui.sameLine();
            ImGui.setCursorPosX(rightX);
        } else {
            ImGui.sameLine();
        }
        if (MubWidgets.termButton("CLOSE", SemanticColor.INK_MUTED, closeW, 22f)) {
            close();
        }
    }

    private void drawShareTab() {
        NeurathClientState state = NeurathClientState.get();
        TransitNetwork net = state.network();
        TransitShareCodec.NetworkSummary summary = TransitShareCodec.summarize(net);

        MubWidgets.sectionHeader("DIAGRAM NAME & SUMMARY");
        float availW = ImGui.getContentRegionAvailX();
        ImGui.setNextItemWidth(Math.max(140f, availW - 76f));
        ImGui.inputText("##share_net_name", networkNameBuf);
        if (ImGui.isItemDeactivatedAfterEdit()) {
            applyNetworkNameEdit(state, net);
        }
        ImGui.sameLine(0f, 4f);
        if (MubWidgets.termButton("RENAME", SemanticColor.INK_MUTED, 72f, 21f)) {
            applyNetworkNameEdit(state, net);
        }
        String dims = summary.dimensions().isEmpty() ? "-" : String.join(", ", summary.dimensions());
        MubTheme.textColored(MubTheme.DIM, String.format(
                "%d stations · %d lines · %d folders · %d transfers · Dims: %s",
                summary.stationCount(), summary.lineCount(), summary.folderCount(), summary.transferCount(), dims));

        ImGui.spacing();
        ImGui.separator();
        ImGui.spacing();

        // 1. Share Code (universal)
        MubWidgets.sectionHeader("1. SHARE CODE (WORKS ANYWHERE — DISCORD / CHAT)");
        MubTheme.textColored(MubTheme.GUTTER, "Copies a compact NEURATH1:... code. Anyone with Neurath can paste it to import.");
        if (MubWidgets.termButton("COPY SHARE CODE", SemanticColor.CTA, -1f, 26f)) {
            applyNetworkNameEdit(state, net);
            String code = TransitShareCodec.encode(net);
            copyToClipboard(code);
            String preview = code.length() > 36 ? code.substring(0, 36) + "..." : code;
            lastCopiedCodeInfo = String.format("%s (%d chars · %.1f KB)", preview, code.length(), code.length() / 1024.0);
            MubWidgets.ToastHost.push(
                    "Copied share code (" + code.length() + " chars · " + summary.stationCount() + " stn, " + summary.lineCount() + " lines)",
                    SemanticColor.MR);
        }
        if (!lastCopiedCodeInfo.isEmpty()) {
            MubTheme.textColored(MubTheme.OK, "Copied: " + lastCopiedCodeInfo);
        }

        ImGui.spacing();
        ImGui.separator();
        ImGui.spacing();

        // 2. Direct in-game player-to-player sharing
        MubWidgets.sectionHeader("2. SEND TO ONLINE PLAYERS (IN-GAME)");
        ClientShareManager shareMgr = ClientShareManager.get();
        if (shareMgr.isServerSharingAvailable()) {
            ImGui.setNextItemWidth(-1f);
            ImGui.inputTextWithHint("##share_note", "Optional note for recipient(s)...", sendNoteBuf);

            List<ClientShareManager.Peer> peers = shareMgr.peers();
            float btnHalf = (ImGui.getContentRegionAvailX() - 4f) * 0.5f;
            if (MubWidgets.termButton("REFRESH PEERS", SemanticColor.PLAYER, btnHalf, 22f)) {
                shareMgr.requestPeers();
            }
            ImGui.sameLine(0f, 4f);
            if (!peers.isEmpty()) {
                if (MubWidgets.termButton("SEND TO ALL (" + peers.size() + ")", SemanticColor.CTA, btnHalf, 22f)) {
                    applyNetworkNameEdit(state, net);
                    shareMgr.sendToTarget("*", "All (" + peers.size() + ")", net, sendNoteBuf.get());
                }
            } else {
                MubWidgets.termButton("SEND TO ALL (0)", SemanticColor.INK_MUTED, btnHalf, 22f);
            }

            if (peers.isEmpty()) {
                MubTheme.textColored(MubTheme.GUTTER, "No other online players have Neurath installed right now.");
            } else {
                float listH = Math.min(110f, Math.max(46f, peers.size() * 26f + 8f));
                if (ImGui.beginChild("##peer_list", 0f, listH, true)) {
                    for (ClientShareManager.Peer peer : peers) {
                        float rowAvail = ImGui.getContentRegionAvailX();
                        MubTheme.textColored(MubTheme.FG, peer.name());
                        ImGui.sameLine(Math.max(80f, rowAvail - 72f));
                        if (MubWidgets.termButton("SEND##snd_" + peer.uuid(), SemanticColor.MR, 70f, 20f)) {
                            applyNetworkNameEdit(state, net);
                            shareMgr.sendToTarget(peer.uuid(), peer.name(), net, sendNoteBuf.get());
                        }
                    }
                }
                ImGui.endChild();
            }
        } else {
            MubTheme.textColored(MubTheme.GUTTER,
                    "Direct in-game sending requires Neurath on the server. Use Share Code or .ntransit file on any server/world.");
        }

        ImGui.spacing();
        ImGui.separator();
        ImGui.spacing();

        // 3. Export .ntransit file
        MubWidgets.sectionHeader("3. EXPORT .NTRANSIT FILE");
        float thirdW = (ImGui.getContentRegionAvailX() - 8f) / 3f;
        if (MubWidgets.termButton("EXPORT .NTRANSIT", SemanticColor.FOCUS, thirdW, 22f)) {
            try {
                applyNetworkNameEdit(state, net);
                lastExportedFile = state.exportToFile(networkNameBuf.get());
                MubWidgets.ToastHost.push("Exported " + lastExportedFile.getFileName(), SemanticColor.MR);
            } catch (Exception e) {
                MubWidgets.ToastHost.push("Export failed: " + e.getMessage(), SemanticColor.DANGER);
            }
        }
        ImGui.sameLine(0f, 4f);
        if (MubWidgets.termButton("OPEN IN EXPLORER", SemanticColor.PLAYER, thirdW, 22f)) {
            Path target = lastExportedFile != null ? lastExportedFile : state.activeFile();
            if (target != null && LiskovFs.isInitialized()) {
                LiskovFs.get().openInExplorer(target);
            }
        }
        ImGui.sameLine(0f, 4f);
        if (MubWidgets.termButton("COPY FILE PATH", SemanticColor.INK_MUTED, thirdW, 22f)) {
            Path target = lastExportedFile != null ? lastExportedFile : state.activeFile();
            if (target != null && LiskovFs.isInitialized()) {
                LiskovFs.get().copyPathToClipboard(target);
                MubWidgets.ToastHost.push("Copied file path to clipboard", SemanticColor.PLAYER);
            }
        }
        if (lastExportedFile != null) {
            MubTheme.textColored(MubTheme.DIM, "Saved: " + lastExportedFile.toAbsolutePath());
        }

        // 4. Liskov Server Drive Sync (only shown when connected to a Liskov Sync server)
        String activeServerId = LiskovSyncClient.get().activeServerId();
        if (activeServerId != null && !activeServerId.isBlank()) {
            ImGui.spacing();
            ImGui.separator();
            ImGui.spacing();
            String srvName = LiskovSyncClient.get().activeServerName();
            MubWidgets.sectionHeader("4. SERVER DRIVE SYNC (" + (srvName != null && !srvName.isBlank() ? srvName : activeServerId) + ")");
            float halfW = (ImGui.getContentRegionAvailX() - 4f) * 0.5f;
            if (MubWidgets.termButton("PUBLISH TO SERVER", SemanticColor.MR, halfW, 22f)) {
                applyNetworkNameEdit(state, net);
                if (state.publishToServerDrive("Publish transit diagram")) {
                    MubWidgets.ToastHost.push("Published transit diagram to server drive", SemanticColor.MR);
                }
            }
            ImGui.sameLine(0f, 4f);
            if (MubWidgets.termButton("PULL FROM SERVER", SemanticColor.PLAYER, halfW, 22f)) {
                if (state.pullFromServerDrive()) {
                    MubWidgets.ToastHost.push("Requested latest transit diagram from server", SemanticColor.PLAYER);
                } else {
                    MubWidgets.ToastHost.push("No shared transit diagram on server drive yet", SemanticColor.WARN);
                }
            }
        }
    }

    private void drawImportTab() {
        NeurathClientState state = NeurathClientState.get();

        MubWidgets.sectionHeader("FROM SHARE CODE OR JSON");
        if (MubWidgets.termButton("PASTE FROM CLIPBOARD", SemanticColor.CTA, -1f, 26f)) {
            pasteClipboardIntoPreview();
        }
        float availW = ImGui.getContentRegionAvailX();
        ImGui.setNextItemWidth(Math.max(140f, availW - 122f));
        ImGui.inputTextWithHint("##imp_code", "Or paste NEURATH1:... share code or JSON", importCodeBuf);
        ImGui.sameLine(0f, 4f);
        if (MubWidgets.termButton("PARSE", SemanticColor.FOCUS, 62f, 21f)) {
            parseCodeIntoPreview(importCodeBuf.get(), "pasted code");
        }
        ImGui.sameLine(0f, 4f);
        if (MubWidgets.termButton("CLR", SemanticColor.INK_MUTED, 52f, 21f)) {
            importCodeBuf.set("");
            clearPreview();
        }

        ImGui.spacing();
        ImGui.separator();
        ImGui.spacing();

        MubWidgets.sectionHeader("FROM .NTRANSIT FILE");
        if (MubWidgets.termButton("BROWSE .NTRANSIT FILE...", SemanticColor.PLAYER, -1f, 24f)) {
            TransitStorage storage = state.storage();
            Path initialDir = storage != null ? storage.rootDir() : (LiskovFs.isInitialized() ? LiskovFs.get().localRoot() : null);
            FilePickerModal.openPicker(
                    new FilePickerModal.Request("Import Neurath Transit Map", Set.of(TransitStorage.FILE_TYPE_ID), initialDir),
                    this::loadFileIntoPreview
            );
        }
        ImGui.setNextItemWidth(Math.max(140f, availW - 94f));
        ImGui.inputTextWithHint("##imp_path", "Or enter path to .ntransit file", importPathBuf);
        ImGui.sameLine(0f, 4f);
        if (MubWidgets.termButton("LOAD FILE", SemanticColor.FOCUS, 90f, 21f)) {
            String rawPath = importPathBuf.get().trim();
            if (!rawPath.isEmpty()) {
                if ((rawPath.startsWith("\"") && rawPath.endsWith("\"")) || (rawPath.startsWith("'") && rawPath.endsWith("'"))) {
                    rawPath = rawPath.substring(1, rawPath.length() - 1).trim();
                }
                loadFileIntoPreview(Path.of(rawPath));
            }
        }

        if (previewError != null || previewNetwork != null) {
            ImGui.spacing();
            ImGui.separator();
            ImGui.spacing();
            MubWidgets.sectionHeader("IMPORT PREVIEW");
        }

        if (previewError != null) {
            MubTheme.textColored(MubTheme.colorFor(SemanticColor.DANGER), previewError);
        } else if (previewNetwork != null && previewSummary != null) {
            MubTheme.push(MubTheme.uiBold());
            MubTheme.textColored(MubTheme.FG, previewSummary.networkName());
            ImGui.popFont();
            MubTheme.textColored(MubTheme.DIM, "Source: " + previewSourceLabel);

            String dims = previewSummary.dimensions().isEmpty() ? "-" : String.join(", ", previewSummary.dimensions());
            MubTheme.textColored(MubTheme.OK, String.format(
                    "%d stations · %d lines · %d folders · %d transfers · Dims: %s",
                    previewSummary.stationCount(), previewSummary.lineCount(),
                    previewSummary.folderCount(), previewSummary.transferCount(), dims));

            // Compact line preview swatches
            if (!previewNetwork.lines.isEmpty()) {
                ImDrawList dl = ImGui.getWindowDrawList();
                int shown = 0;
                for (TransitLine line : previewNetwork.lines.values()) {
                    float sx = ImGui.getCursorScreenPosX();
                    float sy = ImGui.getCursorScreenPosY();
                    dl.addRectFilled(sx, sy + 2f, sx + 5f, sy + 14f, MubTheme.u32(line.rgbColor));
                    ImGui.dummy(7f, 16f);
                    ImGui.sameLine(0f, 4f);
                    MubTheme.textColored(MubTheme.DIM, line.code + " " + line.name + " (" + line.uniqueStopCount() + " stops)");
                    if (++shown >= 5) {
                        int remaining = previewNetwork.lines.size() - shown;
                        if (remaining > 0) {
                            MubTheme.textColored(MubTheme.GUTTER, "... and " + remaining + " more line(s)");
                        }
                        break;
                    }
                }
            }

            ImGui.spacing();
            float halfW = (ImGui.getContentRegionAvailX() - 4f) * 0.5f;
            if (MubWidgets.termButton("MERGE INTO CURRENT", SemanticColor.MR, halfW, 26f)) {
                TransitNetworkMerger.MergeReport report = state.importMerge(previewNetwork, previewSourceLabel);
                consumeInboxIfApplicable();
                TransitDiagramWindow.get().requestFitView();
                MubWidgets.ToastHost.push("Merged: " + report.summaryText(), SemanticColor.MR);
                clearPreview();
                close();
            }
            ImGui.sameLine(0f, 4f);
            if (MubWidgets.termButton("REPLACE CURRENT", SemanticColor.WARN, halfW, 26f)) {
                TransitShareCodec.NetworkSummary imported = state.importReplace(previewNetwork, previewSourceLabel);
                consumeInboxIfApplicable();
                TransitDiagramWindow.get().requestFitView();
                MubWidgets.ToastHost.push(
                        "Loaded '" + imported.networkName() + "' (" + imported.stationCount() + " stn, " + imported.lineCount() + " lines)",
                        SemanticColor.FOCUS);
                clearPreview();
                close();
            }
            MubTheme.textColored(MubTheme.GUTTER, "Replace automatically saves a VCS backup snapshot of your current map first.");
        }
    }

    private void drawInboxTab() {
        ClientShareManager shareMgr = ClientShareManager.get();
        List<ClientShareManager.IncomingShare> items = shareMgr.inbox();
        if (items.isEmpty()) {
            MubTheme.textColored(MubTheme.GUTTER, "No incoming transit diagrams received this session.");
            MubTheme.textColored(MubTheme.DIM, "When another player sends you a diagram in-game, it will appear here.");
            return;
        }

        MubWidgets.sectionHeader("RECEIVED DIAGRAMS (" + items.size() + ")");
        for (ClientShareManager.IncomingShare item : items) {
            String time = TIME_FMT.format(Instant.ofEpochMilli(item.receivedAtMs()));
            MubTheme.push(MubTheme.uiBold());
            MubTheme.textColored(MubTheme.FG, item.networkName());
            ImGui.popFont();
            MubTheme.textColored(MubTheme.DIM, String.format(
                    "From %s at %s · %d stations · %d lines",
                    item.senderName(), time, item.stationCount(), item.lineCount()));
            if (item.note() != null && !item.note().isBlank()) {
                MubTheme.textColored(MubTheme.PLAYER, "Note: " + item.note());
            }

            float thirdW = (ImGui.getContentRegionAvailX() - 8f) / 3f;
            if (MubWidgets.termButton("REVIEW & IMPORT##rev_" + item.id(), SemanticColor.CTA, thirdW, 22f)) {
                openInboxItemPreview(item);
            }
            ImGui.sameLine(0f, 4f);
            if (MubWidgets.termButton("COPY CODE##cpc_" + item.id(), SemanticColor.FOCUS, thirdW, 22f)) {
                String code = TransitShareCodec.encode(item.network());
                copyToClipboard(code);
                MubWidgets.ToastHost.push("Copied share code for " + item.networkName(), SemanticColor.MR);
            }
            ImGui.sameLine(0f, 4f);
            if (MubWidgets.termButton("DISMISS##dis_" + item.id(), SemanticColor.INK_MUTED, thirdW, 22f)) {
                shareMgr.removeFromInbox(item.id());
            }
            ImGui.spacing();
            ImGui.separator();
            ImGui.spacing();
        }

        if (MubWidgets.termButton("CLEAR ALL INBOX", SemanticColor.DANGER, -1f, 22f)) {
            shareMgr.clearInbox();
        }
    }

    private void pasteClipboardIntoPreview() {
        String clip = readFromClipboard();
        if (clip == null || clip.isBlank()) {
            this.previewNetwork = null;
            this.previewSummary = null;
            this.previewInboxId = null;
            this.previewError = "Clipboard is empty. Copy a NEURATH1:... share code or .ntransit JSON first.";
            return;
        }
        // Populate text field only if it fits cleanly; decode always uses the full Java String
        if (clip.length() < 120 * 1024) {
            importCodeBuf.set(clip);
        }
        parseCodeIntoPreview(clip, "clipboard");
    }

    private void parseCodeIntoPreview(String raw, String sourceLabel) {
        try {
            TransitNetwork parsed = TransitShareCodec.decode(raw);
            setPreview(parsed, sourceLabel, null);
        } catch (Exception e) {
            this.previewNetwork = null;
            this.previewSummary = null;
            this.previewInboxId = null;
            this.previewError = e.getMessage() != null ? e.getMessage() : "Could not parse share input.";
        }
    }

    private void loadFileIntoPreview(Path path) {
        if (path == null) return;
        importPathBuf.set(path.toAbsolutePath().toString());
        TransitStorage storage = NeurathClientState.get().storage();
        try {
            TransitNetwork loaded = storage != null
                    ? storage.loadStrict(path)
                    : TransitShareCodec.decode(java.nio.file.Files.readString(path));
            setPreview(loaded, path.getFileName().toString(), null);
        } catch (Exception e) {
            this.previewNetwork = null;
            this.previewSummary = null;
            this.previewInboxId = null;
            this.previewError = "Failed to load file: " + e.getMessage();
        }
    }

    private void setPreview(TransitNetwork net, String sourceLabel, String inboxId) {
        TransitNetwork sanitized = TransitShareCodec.deepCopy(net);
        this.previewNetwork = sanitized;
        this.previewSummary = TransitShareCodec.summarize(sanitized);
        this.previewSourceLabel = (sourceLabel == null || sourceLabel.isBlank()) ? "import" : sourceLabel;
        this.previewError = null;
        this.previewInboxId = inboxId;
    }

    private void clearPreview() {
        this.previewNetwork = null;
        this.previewSummary = null;
        this.previewSourceLabel = "";
        this.previewError = null;
        this.previewInboxId = null;
    }

    private void consumeInboxIfApplicable() {
        if (previewInboxId != null) {
            ClientShareManager.get().removeFromInbox(previewInboxId);
            previewInboxId = null;
        }
    }

    private void applyNetworkNameEdit(NeurathClientState state, TransitNetwork net) {
        if (net == null) return;
        String edited = networkNameBuf.get().trim();
        if (!edited.isEmpty() && !edited.equals(net.networkName)) {
            net.networkName = edited;
            state.save("Rename diagram to " + edited, true);
        }
    }

    public static boolean copyToClipboard(String text) {
        if (text == null) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.keyboardHandler != null) {
            mc.keyboardHandler.setClipboard(text);
            return true;
        }
        try {
            ImGui.setClipboardText(text);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String readFromClipboard() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.keyboardHandler != null) {
            String clip = mc.keyboardHandler.getClipboard();
            if (clip != null) return clip;
        }
        try {
            return ImGui.getClipboardText();
        } catch (Throwable ignored) {
            return "";
        }
    }
}
