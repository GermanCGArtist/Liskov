package dev.liskov.extras.neurath.client;

import dev.liskov.core.DriveMount;
import dev.liskov.core.LiskovDrives;
import dev.liskov.core.LiskovFs;
import dev.liskov.core.LiskovPaths;
import dev.liskov.core.SemanticColor;
import dev.liskov.core.sync.SyncWire;
import dev.liskov.core.vcs.VcsCommit;
import dev.liskov.core.vcs.VcsStore;
import dev.liskov.net.LiskovSyncClient;
import dev.liskov.ui.theme.MubWidgets;
import dev.liskov.extras.neurath.core.Station;
import dev.liskov.extras.neurath.core.TeleportFavoritesStore;
import dev.liskov.extras.neurath.core.TransitLine;
import dev.liskov.extras.neurath.core.TransitMode;
import dev.liskov.extras.neurath.core.TransitNetwork;
import dev.liskov.extras.neurath.core.TransitNetworkMerger;
import dev.liskov.extras.neurath.core.TransitShareCodec;
import dev.liskov.extras.neurath.core.TransitStorage;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Client-side state holder for the active {@link TransitNetwork}, persistence via
 * {@link TransitStorage}, import/merge/export helpers, Liskov server sync, and JourneyMap/UI listeners.
 */
public final class NeurathClientState {
    public static final String SERVER_SYNC_RELATIVE_PATH = "neurath/network.ntransit";

    private static final Logger LOG = LoggerFactory.getLogger("neurath-client");
    private static final NeurathClientState INSTANCE = new NeurathClientState();

    public enum MapToolMode {
        SELECT,
        PLACE_STATION,
        CONNECT_LINE,
        SPECTATE_AREA
    }

    private TransitStorage storage;
    private TeleportFavoritesStore favoritesStore;
    private Path activeFile;
    private TransitNetwork network = new TransitNetwork();
    private String activeLineId;
    private String selectedStationId;
    private String pendingConnectFromId;
    private MapToolMode mapToolMode = MapToolMode.SELECT;
    private boolean showLinesOverlay = true;
    private boolean showStationsOverlay = true;
    private final List<Runnable> changeListeners = new CopyOnWriteArrayList<>();
    private static final int HISTORY_LIMIT = 100;
    private final Deque<String> undoHistory = new ArrayDeque<>();
    private final Deque<String> redoHistory = new ArrayDeque<>();
    private String lastHistorySnapshot;
    private TransitNetwork pendingServerNetwork;
    private String pendingServerAuthor;
    private int pendingServerVersion;

    private NeurathClientState() {}

    public static NeurathClientState get() {
        return INSTANCE;
    }

    public void initStorage() {
        try {
            this.storage = TransitStorage.createWithLiskovFs();
            Path nsDir = LiskovFs.get().localRoot().resolve(TransitStorage.NAMESPACE_ID);
            this.favoritesStore = new TeleportFavoritesStore(nsDir);
            dev.liskov.extras.neurath.client.spectate.ClientSpectateController.get()
                    .setSpectatorSpeedMultiplier(favoritesStore.spectatorSpeedMultiplier());
            loadForContext("default");
        } catch (IOException e) {
            LOG.error("[Neurath] Failed to initialize TransitStorage", e);
        }
    }

    public TeleportFavoritesStore favorites() {
        return favoritesStore;
    }

    public void loadForContext(String contextKey) {
        if (favoritesStore != null) {
            favoritesStore.loadForContext(contextKey);
        }
        if (storage == null) return;
        this.activeFile = storage.fileForContext(contextKey);
        try {
            this.network = storage.load(activeFile);
            ensureDefaultLineIfEmpty();
            clearHistory();
            clearPendingServerNetwork();
            notifyChanged();
        } catch (IOException e) {
            LOG.warn("[Neurath] Failed loading transit network {}", activeFile, e);
            this.network = new TransitNetwork();
            clearHistory();
            clearPendingServerNetwork();
            notifyChanged();
        }
    }

    public void save(String commitMessage, boolean autoSave) {
        save(commitMessage, autoSave, true);
    }

    public void save(String commitMessage, boolean autoSave, boolean publishToServer) {
        if (storage == null || activeFile == null) return;
        recordHistoryIfChanged();
        persist(commitMessage, autoSave, publishToServer);
    }

    private void persist(String commitMessage, boolean autoSave, boolean publishToServer) {
        if (storage == null || activeFile == null) return;
        try {
            Minecraft mc = Minecraft.getInstance();
            String uuid = (mc != null && mc.player != null) ? mc.player.getUUID().toString() : "local";
            String name = (mc != null && mc.player != null) ? mc.player.getGameProfile().name() : "Player";
            VcsCommit commit = storage.save(activeFile, network, uuid, name, commitMessage, autoSave);
            // Also publish to Liskov Server Drive if connected
            String serverId = publishToServer ? LiskovSyncClient.get().activeServerId() : null;
            if (serverId != null && !serverId.isBlank()) {
                try {
                    LiskovSyncClient.get().setOpen(VcsStore.repoIdFor(SERVER_SYNC_RELATIVE_PATH), true);
                    LiskovSyncClient.get().publishPath(
                            "shared",
                            activeFile,
                            SERVER_SYNC_RELATIVE_PATH,
                            TransitStorage.FILE_TYPE_ID,
                            uuid,
                            name,
                            commitMessage,
                            autoSave
                    );
                } catch (Exception syncErr) {
                    LOG.debug("[Neurath] Optional server sync skipped: {}", syncErr.getMessage());
                }
            }
            if (!autoSave && commit != null) {
                MubWidgets.ToastHost.push("Saved VCS snapshot: " + commitMessage, SemanticColor.BOT);
            }
        } catch (IOException e) {
            LOG.error("[Neurath] Failed saving transit network", e);
            MubWidgets.ToastHost.push("Save failed: " + e.getMessage(), SemanticColor.DANGER);
        }
        notifyChanged();
    }

    public boolean canUndo() { return !undoHistory.isEmpty(); }
    public boolean canRedo() { return !redoHistory.isEmpty(); }

    public boolean undo() {
        if (!canUndo()) return false;
        pushBounded(redoHistory, TransitShareCodec.toCompactJson(network));
        network = TransitShareCodec.decodeJson(undoHistory.pop());
        lastHistorySnapshot = TransitShareCodec.toCompactJson(network);
        clearInvalidSelections();
        persist("Undo transit edit", true, true);
        return true;
    }

    public boolean redo() {
        if (!canRedo()) return false;
        pushBounded(undoHistory, TransitShareCodec.toCompactJson(network));
        network = TransitShareCodec.decodeJson(redoHistory.pop());
        lastHistorySnapshot = TransitShareCodec.toCompactJson(network);
        clearInvalidSelections();
        persist("Redo transit edit", true, true);
        return true;
    }

    private void recordHistoryIfChanged() {
        String current = TransitShareCodec.toCompactJson(network);
        if (lastHistorySnapshot != null && !lastHistorySnapshot.equals(current)) {
            pushBounded(undoHistory, lastHistorySnapshot);
            redoHistory.clear();
        }
        lastHistorySnapshot = current;
    }

    private static void pushBounded(Deque<String> stack, String value) {
        stack.push(value);
        while (stack.size() > HISTORY_LIMIT) stack.removeLast();
    }

    private void clearHistory() {
        undoHistory.clear();
        redoHistory.clear();
        lastHistorySnapshot = network == null ? null : TransitShareCodec.toCompactJson(network);
    }

    private void clearInvalidSelections() {
        if (selectedStationId != null && !network.stations.containsKey(selectedStationId)) selectedStationId = null;
        if (activeLineId != null && !network.lines.containsKey(activeLineId)) activeLineId = null;
        ensureDefaultLineIfEmpty();
    }

    public TransitStorage storage() {
        return storage;
    }

    public TransitShareCodec.NetworkSummary importReplace(TransitNetwork incoming, String sourceLabel) {
        TransitNetwork copy = TransitShareCodec.deepCopy(incoming);
        String label = (sourceLabel == null || sourceLabel.isBlank()) ? "import" : sourceLabel.trim();
        if (network != null && !network.stations.isEmpty()) {
            save("Backup before importing " + label, false, false);
        }
        this.network = copy;
        this.selectedStationId = null;
        this.pendingConnectFromId = null;
        ensureDefaultLineIfEmpty();
        save("Import '" + copy.networkName + "' (" + label + ")", false, true);
        return TransitShareCodec.summarize(this.network);
    }

    public TransitNetworkMerger.MergeReport importMerge(TransitNetwork incoming, String sourceLabel) {
        String label = (sourceLabel == null || sourceLabel.isBlank()) ? "import" : sourceLabel.trim();
        TransitNetworkMerger.MergeReport report = TransitNetworkMerger.mergeInto(this.network, incoming);
        ensureDefaultLineIfEmpty();
        String incomingName = (incoming != null && incoming.networkName != null && !incoming.networkName.isBlank())
                ? incoming.networkName : "Transit Network";
        save("Merge '" + incomingName + "' (" + label + ")", false, true);
        return report;
    }

    public boolean applySyncedFromServerDrive(String driveId, String relativePath, int versionNum, String authorName) {
        if (storage == null || driveId == null || relativePath == null || LiskovDrives.LOCAL_DRIVE_ID.equals(driveId)) {
            return false;
        }
        if (!LiskovFs.isInitialized()) return false;
        DriveMount mount = LiskovFs.get().drives().get(driveId);
        if (mount == null) return false;
        Path syncedFile = LiskovPaths.resolveInside(mount.rootDir(), relativePath);
        if (!Files.isRegularFile(syncedFile)) return false;

        try {
            TransitNetwork synced = storage.loadStrict(syncedFile);
            String currentCompact = TransitShareCodec.toCompactJson(this.network);
            String syncedCompact = TransitShareCodec.toCompactJson(synced);
            if (currentCompact.equals(syncedCompact)) {
                clearPendingServerNetwork();
                return false;
            }
            this.pendingServerNetwork = TransitShareCodec.deepCopy(synced);
            this.pendingServerAuthor = authorName;
            this.pendingServerVersion = versionNum;
            notifyChanged();
            return true;
        } catch (Exception e) {
            LOG.warn("[Neurath] Failed applying synced transit map from {}", syncedFile, e);
            return false;
        }
    }

    public boolean hasPendingServerNetwork() { return pendingServerNetwork != null; }
    public String pendingServerAuthor() { return pendingServerAuthor; }
    public int pendingServerVersion() { return pendingServerVersion; }

    public void usePendingServerNetwork() {
        if (pendingServerNetwork == null) return;
        save("Backup before applying server transit map", false, false);
        network = TransitShareCodec.deepCopy(pendingServerNetwork);
        pendingConnectFromId = null;
        clearInvalidSelections();
        clearPendingServerNetwork();
        clearHistory();
        persist("Apply server transit map", true, false);
    }

    public void keepLocalAndPublish() {
        if (pendingServerNetwork == null) return;
        clearPendingServerNetwork();
        save("Keep local transit map", true, true);
    }

    private void clearPendingServerNetwork() {
        pendingServerNetwork = null;
        pendingServerAuthor = null;
        pendingServerVersion = 0;
    }

    public boolean publishToServerDrive(String message) {
        String serverId = LiskovSyncClient.get().activeServerId();
        if (serverId == null || serverId.isBlank()) {
            return false;
        }
        String msg = (message == null || message.isBlank()) ? "Publish transit diagram" : message;
        save(msg, false, true);
        return true;
    }

    public boolean pullFromServerDrive() {
        String serverId = LiskovSyncClient.get().activeServerId();
        if (serverId == null || serverId.isBlank()) {
            return false;
        }
        SyncWire.RepoEntry fallback = null;
        for (SyncWire.FolderSummary fs : LiskovSyncClient.get().foldersOf(serverId)) {
            if (fs.entries == null) continue;
            for (SyncWire.RepoEntry entry : fs.entries) {
                if (entry == null || entry.relativePath == null) continue;
                if (SERVER_SYNC_RELATIVE_PATH.equals(entry.relativePath)) {
                    LiskovSyncClient.get().setOpen(entry.repoId, true);
                    LiskovSyncClient.get().requestDownload(entry);
                    return true;
                }
                if (fallback == null && entry.relativePath.endsWith(".ntransit")) {
                    fallback = entry;
                }
            }
        }
        if (fallback != null) {
            LiskovSyncClient.get().setOpen(fallback.repoId, true);
            LiskovSyncClient.get().requestDownload(fallback);
            return true;
        }
        return false;
    }

    public Path exportToFile(String preferredName) throws IOException {
        if (storage == null) {
            throw new IOException("Transit storage is not initialized.");
        }
        return storage.exportCopy(network, preferredName);
    }

    private void ensureDefaultLineIfEmpty() {
        if (network.lines.isEmpty()) {
            TransitLine m1 = new TransitLine(null, "M1", "M1 Central Metro", TransitMode.METRO, TransitMode.METRO.defaultRgb());
            network.addLine(m1);
            activeLineId = m1.id;
        } else if (activeLineId == null || !network.lines.containsKey(activeLineId)) {
            activeLineId = network.lines.keySet().iterator().next();
        }
    }

    public TransitNetwork network() {
        return network;
    }

    public Path activeFile() {
        return activeFile;
    }

    public String activeLineId() {
        ensureDefaultLineIfEmpty();
        return activeLineId;
    }

    public void setActiveLineId(String id) {
        if (id != null && network.lines.containsKey(id)) {
            this.activeLineId = id;
            notifyChanged();
        }
    }

    public TransitLine activeLine() {
        return network.lines.get(activeLineId());
    }

    public String selectedStationId() {
        return selectedStationId;
    }

    public void setSelectedStationId(String id) {
        this.selectedStationId = id;
        notifyChanged();
    }

    public Station selectedStation() {
        return selectedStationId == null ? null : network.stations.get(selectedStationId);
    }

    public String pendingConnectFromId() {
        return pendingConnectFromId;
    }

    public void setPendingConnectFromId(String id) {
        this.pendingConnectFromId = id;
    }

    public MapToolMode mapToolMode() {
        return mapToolMode;
    }

    public void setMapToolMode(MapToolMode mode) {
        this.mapToolMode = mode == null ? MapToolMode.SELECT : mode;
        if (this.mapToolMode != MapToolMode.CONNECT_LINE) {
            this.pendingConnectFromId = null;
        }
        notifyChanged();
    }

    public boolean isShowLinesOverlay() {
        return showLinesOverlay;
    }

    public void setShowLinesOverlay(boolean show) {
        if (this.showLinesOverlay != show) {
            this.showLinesOverlay = show;
            notifyChanged();
        }
    }

    public void toggleLinesOverlay() {
        setShowLinesOverlay(!this.showLinesOverlay);
    }

    public boolean isShowStationsOverlay() {
        return showStationsOverlay;
    }

    public void setShowStationsOverlay(boolean show) {
        if (this.showStationsOverlay != show) {
            this.showStationsOverlay = show;
            notifyChanged();
        }
    }

    public void toggleStationsOverlay() {
        setShowStationsOverlay(!this.showStationsOverlay);
    }

    public void addChangeListener(Runnable r) {
        if (r != null) changeListeners.add(r);
    }

    public void notifyChanged() {
        for (Runnable r : changeListeners) {
            try {
                r.run();
            } catch (Exception ignored) {}
        }
    }
}
