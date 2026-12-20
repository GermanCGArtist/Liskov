package dev.liskov.ui.explorer;

import dev.liskov.core.CacheState;
import dev.liskov.core.DriveMount;
import dev.liskov.core.FavoritesStore;
import dev.liskov.core.LiskovDrives;
import dev.liskov.core.LiskovFileType;
import dev.liskov.core.LiskovFs;
import dev.liskov.core.LiskovNamespace;
import dev.liskov.core.LiskovPaths;
import dev.liskov.core.ReloadWatcher;
import dev.liskov.core.SemanticColor;
import dev.liskov.core.TrashManager;
import dev.liskov.core.sync.SyncWire;
import dev.liskov.core.vcs.VcsStore;
import dev.liskov.net.LiskovReloadBus;
import dev.liskov.net.LiskovSyncClient;
import dev.liskov.ui.LiskovClientMod;
import dev.liskov.ui.host.InputMap;
import dev.liskov.ui.host.LiskovUiHost;
import dev.liskov.ui.host.UiLayer;
import dev.liskov.ui.menu.MenuOverviewRegistry;
import dev.liskov.ui.shortcut.LiskovShortcutsWindow;
import dev.liskov.ui.shortcut.ShortcutRegistry;
import dev.liskov.ui.theme.LiskovIcons;
import dev.liskov.ui.theme.MubTheme;
import dev.liskov.ui.theme.MubWidgets;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.ImGuiIO;
import imgui.ImVec2;
import imgui.callback.ImGuiInputTextCallback;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiDragDropFlags;
import imgui.flag.ImGuiFocusedFlags;
import imgui.flag.ImGuiInputTextFlags;
import imgui.flag.ImGuiMouseButton;
import imgui.flag.ImGuiMouseCursor;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImString;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * Multi-window Liskov File Explorer ({@code UiLayer} + embeddable workspace panel).
 * Supports Miller Columns / List / Grid views, Shift+Click / Ctrl+Click multi-selection,
 * standard PC keyboard shortcuts, right-click context menus, {@code LOCAL} + Server Drives,
 * cross-window drag-and-drop, clickable breadcrumbs, sortable list columns, recursive search,
 * cloud-only server entries, Favorites + Recent, {@code .trash/}, and {@link InspectorPane}.
 */
public final class LiskovExplorer implements UiLayer {
    private static final String DND_PAYLOAD = "LISKOV_ITEM";
    private static final long FAVORITES_FLUSH_INTERVAL_MS = 3_000L;
    private static final DateTimeFormatter LIST_DATE_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());
    private static final LiskovExplorer INSTANCE = new LiskovExplorer();

    /**
     * Optional quick-action button registered by Liskov add-on mods (e.g. {@code liskov-extras})
     * and surfaced in the Explorer toolbar, Title/Pause overview card, and Shortcuts header.
     */
    public record ToolbarAction(
            String id,
            String label,
            String tooltipTitle,
            String tooltipDescription,
            Supplier<SemanticColor> colorSupplier,
            Runnable onClick
    ) {}

    /**
     * Global key handler invoked by {@link #handleGlobalKey} even when no ImGui layer is open.
     */
    @FunctionalInterface
    public interface GlobalKeyHandler {
        boolean onGlobalKey(int key, int scancode, int action, int mods);
    }

    private static final List<ToolbarAction> TOOLBAR_ACTIONS = new CopyOnWriteArrayList<>();
    private static final List<GlobalKeyHandler> GLOBAL_KEY_HANDLERS = new CopyOnWriteArrayList<>();

    public static void registerToolbarAction(ToolbarAction action) {
        if (action == null) return;
        TOOLBAR_ACTIONS.removeIf(a -> a.id().equals(action.id()));
        TOOLBAR_ACTIONS.add(action);
    }

    public static List<ToolbarAction> toolbarActions() {
        return List.copyOf(TOOLBAR_ACTIONS);
    }

    public static void registerGlobalKeyHandler(GlobalKeyHandler handler) {
        if (handler != null) {
            GLOBAL_KEY_HANDLERS.add(handler);
        }
    }

    private final List<ExplorerWindowState> windows = new ArrayList<>();
    private final InspectorPane inspector = new InspectorPane();
    private final DirectoryCache dirCache = new DirectoryCache();

    private boolean open = false;
    private int nextWindowId = 1;
    private int activeWindowId = 1;
    private ReloadWatcher watcher;
    private TrashManager trash;
    private FavoritesStore favorites;
    private boolean favoritesDirty = false;
    private long lastFavoritesFlushMs = 0L;
    private VcsStore vcs;

    private record DragPayload(String driveId, List<String> relativePaths) {}
    private DragPayload pendingDrag;

    // Internal file clipboard for Ctrl+C / Ctrl+X / Ctrl+V
    private String clipDriveId;
    private final List<String> clipRelPaths = new ArrayList<>();
    private boolean clipCut = false;

    private LiskovExplorer() {
        windows.add(new ExplorerWindowState(nextWindowId++));
    }

    public static LiskovExplorer get() {
        return INSTANCE;
    }

    DirectoryCache directoryCache() {
        return dirCache;
    }

    void invalidateCache() {
        dirCache.invalidateAll();
    }

    public void init(ReloadWatcher watcher) {
        this.watcher = watcher;
        LiskovFs fs = LiskovFs.get();
        try {
            this.trash = new TrashManager(fs.trashDir());
            this.favorites = FavoritesStore.loadOrCreate(fs.favoritesFile());
            this.vcs = new VcsStore(fs.vcsRootDir());
        } catch (IOException e) {
            throw new IllegalStateException("Failed to initialize LiskovExplorer stores", e);
        }

        // Apply persisted Explorer preferences to Window #1
        MubTheme.UiConfig cfg = MubTheme.config();
        cfg.normalize();
        if (!windows.isEmpty()) {
            ExplorerWindowState w = windows.get(0);
            w.viewMode = ExplorerWindowState.ViewMode.fromId(cfg.defaultViewMode);
            w.sortColumn = ExplorerWindowState.SortColumn.fromId(cfg.sortColumn);
            w.sortAscending = cfg.sortAscending;
            if (fs.drives().get(cfg.lastDriveId) != null) {
                w.driveId = cfg.lastDriveId;
            }
            if (fs.namespace(cfg.lastNamespaceId) != null) {
                w.namespaceId = cfg.lastNamespaceId;
            }
        }

        if (watcher != null) {
            watcher.addListener(p -> dirCache.invalidateAll());
        }

        MenuOverviewRegistry.get().register(new MenuOverviewRegistry.CardProvider() {
            @Override public String id() { return "liskov.overview"; }
            @Override public String title() { return "LISKOV DRIVES"; }
            @Override public SemanticColor accentRole() { return SemanticColor.FOCUS; }
            @Override public int order() { return 10; }
            @Override public boolean supports(MenuOverviewRegistry.Surface s) {
                return s == MenuOverviewRegistry.Surface.TITLE_SCREEN || s == MenuOverviewRegistry.Surface.PAUSE_MENU;
            }
            @Override public void drawCardBody(MenuOverviewRegistry.Surface s) {
                LiskovFs lfs = LiskovFs.get();
                int srvCount = lfs.drives().serverDrives().size();
                MubTheme.textColored(MubTheme.DIM, "1 LOCAL | " + srvCount + " Server Drive(s)");
                if (!favorites.favorites.isEmpty()) {
                    MubWidgets.sectionHeader("FAVORITES");
                    for (int i = 0; i < Math.min(3, favorites.favorites.size()); i++) {
                        var fav = favorites.favorites.get(i);
                        if (MubWidgets.termButton("* " + fav.label + "##ovf_" + i, SemanticColor.INK_MUTED)) {
                            jumpTo(fav.driveId, fav.relativePath);
                            setOpen(true);
                        }
                    }
                }
                if (MubWidgets.termButton("OPEN LISKOV (F8)", SemanticColor.FOCUS)) {
                    setOpen(true);
                }
                MubWidgets.tooltip("Open Liskov Explorer", "Browse local & server files, 3D previews, and snapshots.");
                ImGui.sameLine();
                if (MubWidgets.termButton("COPY ROOT", SemanticColor.INK_MUTED)) {
                    lfs.copyPathToClipboard(lfs.liskovRoot());
                    MubWidgets.ToastHost.push("Copied Liskov root path", SemanticColor.PLAYER);
                }
                MubWidgets.tooltip("Copy Root Folder Path", "Copy <gameDir>/liskov path to clipboard.");
                if (MubWidgets.termButton("SHORTCUTS", SemanticColor.META)) {
                    LiskovShortcutsWindow.get().open("");
                }
                MubWidgets.tooltip("Unified Shortcuts & Keybinds", "Inspect and rebind shortcuts for Liskov and all Liskov-based mods.");
                for (ToolbarAction act : TOOLBAR_ACTIONS) {
                    ImGui.sameLine();
                    SemanticColor role = act.colorSupplier() != null ? act.colorSupplier().get() : SemanticColor.PLAYER;
                    if (MubWidgets.termButton(act.label() + "##ov_" + act.id(), role != null ? role : SemanticColor.PLAYER)) {
                        act.onClick().run();
                    }
                    if (act.tooltipTitle() != null) {
                        MubWidgets.tooltip(act.tooltipTitle(), act.tooltipDescription() != null ? act.tooltipDescription() : "");
                    }
                }
            }
        });
    }

    public boolean isOpen() { return open; }

    public void setOpen(boolean open) {
        this.open = open;
        if (open && windows.isEmpty()) {
            windows.add(new ExplorerWindowState(nextWindowId++));
            activeWindowId = windows.get(0).windowId;
        }
        if (open) {
            LiskovUiHost.releaseMouseIfGrabbed();
            dirCache.invalidateAll();
        } else {
            flushFavoritesIfDirty(true);
            LiskovUiHost.regrabMouseIfFree();
        }
    }

    public void toggle() { setOpen(!open); }

    public void spawnSecondWindow() {
        if (windows.size() >= 6) {
            MubWidgets.ToastHost.push("Maximum 6 Liskov windows open", SemanticColor.WARN);
            return;
        }
        ExplorerWindowState w = new ExplorerWindowState(nextWindowId++);
        ExplorerWindowState active = activeWindow();
        if (active != null) {
            w.viewMode = active.viewMode;
            w.sortColumn = active.sortColumn;
            w.sortAscending = active.sortAscending;
        }
        var servers = LiskovFs.get().drives().serverDrives();
        if (!servers.isEmpty()) {
            w.driveId = servers.get(0).driveId();
        }
        windows.add(w);
        activeWindowId = w.windowId;
        MubWidgets.ToastHost.push("Opened Window #" + w.windowId + " - drag files between windows", SemanticColor.FOCUS);
    }

    public void jumpTo(String driveId, String relPath) {
        ExplorerWindowState w = activeWindow();
        if (w == null) return;
        DriveMount d = LiskovFs.get().drives().get(driveId);
        if (d == null) {
            MubWidgets.ToastHost.push("Drive not found: " + driveId, SemanticColor.WARN);
            return;
        }
        w.pushBack();
        w.driveId = driveId;
        w.viewingTrash = false;
        w.columnDirs.clear();
        w.multiSelection.clear();
        w.selectedPath = null;
        w.selectionAnchor = null;

        String normRel = DriveMount.normalizeRel(relPath);
        Path targetRoot = d.rootDir();
        if (d.isLocal() && !normRel.isEmpty()) {
            int slash = normRel.indexOf('/');
            String firstSeg = slash >= 0 ? normRel.substring(0, slash) : normRel;
            LiskovNamespace ns = LiskovFs.get().namespace(firstSeg);
            if (ns != null) {
                w.namespaceId = ns.id();
                targetRoot = ns.rootDir();
            }
        }

        if (!normRel.isEmpty()) {
            try {
                Path p = LiskovPaths.resolveInside(d.rootDir(), normRel);
                if (Files.exists(p)) {
                    boolean isDir = Files.isDirectory(p);
                    Path walkTarget = isDir ? p : p.getParent();
                    if (walkTarget != null && walkTarget.startsWith(targetRoot) && !walkTarget.equals(targetRoot)) {
                        Path relCols = targetRoot.relativize(walkTarget);
                        Path acc = targetRoot;
                        for (int i = 0; i < relCols.getNameCount(); i++) {
                            acc = acc.resolve(relCols.getName(i));
                            w.columnDirs.add(acc);
                        }
                    }
                    w.selectedPath = p;
                    w.multiSelection.add(p);
                    w.selectionAnchor = p;
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        persistWindowPrefs(w);
    }

    private ExplorerWindowState activeWindow() {
        for (ExplorerWindowState w : windows) {
            if (w.windowId == activeWindowId) return w;
        }
        return windows.isEmpty() ? null : windows.get(0);
    }

    /**
     * Global key interception invoked by {@link dev.liskov.ui.host.HostCore#onKey} even when no ImGui layer is open.
     */
    public boolean handleGlobalKey(int key, int scancode, int action, int mods) {
        if (action != InputMap.GLFW_PRESS) return false;
        ShortcutRegistry reg = ShortcutRegistry.get();
        if (reg.matches("liskov.command_palette", key, mods)) {
            MubWidgets.CommandPalette.toggle();
            Minecraft mc = Minecraft.getInstance();
            if (MubWidgets.CommandPalette.isOpen() && mc != null && mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed()) {
                mc.mouseHandler.releaseMouse();
            }
            return true;
        }
        if (reg.matches("liskov.shortcuts_combo", key, mods) && !LiskovUiHost.imguiWantsTextInput()) {
            LiskovShortcutsWindow.get().toggle();
            return true;
        }
        for (GlobalKeyHandler handler : GLOBAL_KEY_HANDLERS) {
            if (handler.onGlobalKey(key, scancode, action, mods)) {
                return true;
            }
        }
        if (LiskovClientMod.matchesExplorerKey(scancode) && !LiskovUiHost.imguiWantsTextInput()) {
            Minecraft mc = Minecraft.getInstance();
            var scr = mc != null && mc.gui != null ? mc.gui.screen() : null;
            boolean menuOrWorld = scr == null || scr instanceof TitleScreen || scr instanceof PauseScreen;
            if (open || menuOrWorld) {
                toggle();
                return true;
            }
        }
        return false;
    }

    @Override public String id() { return "liskov.explorer"; }
    @Override public int order() { return 100; }

    @Override
    public boolean visible() {
        return open || FilePickerModal.isOpen() || MubWidgets.CommandPalette.isOpen();
    }

    @Override
    public boolean blocksMouseGrab() {
        return visible();
    }

    @Override
    public boolean wantsKey(int key, int scancode, int action, int mods) {
        if (!visible()) return false;
        // Always let Minecraft's HUD toggle (F1), Debug screen (F3), and Fullscreen (F11) pass through
        if (key == 290 /* F1 */ || key == 292 /* F3 */ || key == 300 /* F11 */) {
            return false;
        }
        return open || FilePickerModal.isOpen() || MubWidgets.CommandPalette.isOpen() || LiskovUiHost.imguiWantsKeyboard();
    }

    @Override
    public void onKey(int key, int scancode, int action, int mods) {
        boolean isPress = action == InputMap.GLFW_PRESS;
        boolean isRepeat = action == InputMap.GLFW_REPEAT;
        if (!isPress && !isRepeat) return;

        boolean ctrl = (mods & (InputMap.GLFW_MOD_CONTROL | InputMap.GLFW_MOD_SUPER)) != 0;
        boolean shift = (mods & InputMap.GLFW_MOD_SHIFT) != 0;
        boolean alt = (mods & InputMap.GLFW_MOD_ALT) != 0;

        if (isPress && key == 256 /* Esc */) {
            if (MubWidgets.CommandPalette.isOpen()) { MubWidgets.CommandPalette.close(); return; }
            if (FilePickerModal.isOpen()) { FilePickerModal.close(); return; }
            ExplorerWindowState win = activeWindow();
            if (win != null && win.editingPathBar) { win.editingPathBar = false; return; }
            if (win != null && win.renamingPath != null) { win.renamingPath = null; return; }
            if (win != null && win.showShortcutsPopup) { win.showShortcutsPopup = false; return; }
            if (!LiskovUiHost.imguiWantsTextInput() && open) {
                if (win != null && !win.search.get().isEmpty()) {
                    win.search.set("");
                    return;
                }
                setOpen(false);
            }
            return;
        }

        if (!open || MubWidgets.CommandPalette.isOpen() || FilePickerModal.isOpen()) return;
        ExplorerWindowState win = activeWindow();
        if (win == null) return;

        ShortcutRegistry reg = ShortcutRegistry.get();
        if (isPress && reg.matches("liskov.explorer.search", key, mods)) {
            win.focusSearchNextFrame = true;
            return;
        }

        if (LiskovUiHost.imguiWantsTextInput() || win.renamingPath != null || win.editingPathBar) return;

        LiskovFs fs = LiskovFs.get();
        DriveMount drive = fs.drives().get(win.driveId);
        if (drive == null) drive = fs.drives().local();

        if (alt && key == 263 /* Alt+Left */) {
            navigateBack(win);
            return;
        }
        if (alt && key == 262 /* Alt+Right */) {
            navigateForward(win);
            return;
        }

        // Arrow up/down navigation (supports key hold repeat)
        if (key == 264 /* Down */ || key == 265 /* Up */) {
            stepSelection(win, drive, key == 264 ? 1 : -1, shift);
            return;
        }
        if (key == 259 /* Backspace */ || (isPress && key == 263 /* Left */)) {
            navigateUp(win);
            return;
        }
        if (!isPress) return;

        if (reg.matches("liskov.explorer.new_window", key, mods)) { spawnSecondWindow(); return; }
        if (reg.matches("liskov.explorer.new_folder", key, mods)) { win.focusNewFolderNextFrame = true; return; }
        if (reg.matches("liskov.explorer.close_window", key, mods)) { closeWindow(win.windowId); return; }
        if (reg.matches("liskov.explorer.select_all", key, mods)) {
            win.multiSelection.clear();
            win.multiSelection.addAll(win.activeEntries);
            if (!win.activeEntries.isEmpty()) {
                win.selectionAnchor = win.activeEntries.get(0);
                win.selectedPath = win.activeEntries.get(win.activeEntries.size() - 1);
            }
            return;
        }
        if (reg.matches("liskov.explorer.copy", key, mods)) { copySelection(win, drive, false); return; }
        if (reg.matches("liskov.explorer.cut", key, mods)) { copySelection(win, drive, true); return; }
        if (reg.matches("liskov.explorer.paste", key, mods)) { pasteClipboard(win, drive); return; }
        if (reg.matches("liskov.explorer.reload", key, mods) || (ctrl && key == 82 /* Ctrl+R */)) {
            forceReload();
            return;
        }
        if (ctrl && key == 49 /* Ctrl+1 */) { setViewMode(win, ExplorerWindowState.ViewMode.COLUMNS); return; }
        if (ctrl && key == 50 /* Ctrl+2 */) { setViewMode(win, ExplorerWindowState.ViewMode.LIST); return; }
        if (ctrl && key == 51 /* Ctrl+3 */) { setViewMode(win, ExplorerWindowState.ViewMode.GRID); return; }

        if (reg.matches("liskov.explorer.rename", key, mods) && !drive.isOffline() && win.selectedPath != null) {
            beginRename(win, win.selectedPath);
            return;
        }
        if (reg.matches("liskov.explorer.delete", key, mods) && !drive.isOffline() && !win.viewingTrash) {
            trashSelection(win, fs);
            return;
        }
        if ((key == 257 /* Enter */ || key == 262 /* Right */) && win.selectedPath != null && Files.isDirectory(win.selectedPath)) {
            enterDirectory(win, win.selectedPath);
        }
    }

    @Override
    public void draw() {
        flushFavoritesIfDirty(false);
        if (open) {
            for (int i = 0; i < windows.size(); i++) {
                ExplorerWindowState win = windows.get(i);
                ImBoolean pOpen = new ImBoolean(true);
                var vp = ImGui.getMainViewport();
                float w = Math.min(1120f, vp.getSizeX() - 48f);
                float h = Math.min(680f, vp.getSizeY() - 64f);
                float offsetX = Math.min(vp.getSizeX() - 280f, 24f + i * 48f);
                float offsetY = Math.min(vp.getSizeY() - 220f, 28f + i * 36f);
                ImGui.setNextWindowPos(vp.getPosX() + offsetX, vp.getPosY() + offsetY, ImGuiCond.FirstUseEver);
                ImGui.setNextWindowSize(w, h, ImGuiCond.FirstUseEver);

                if (ImGui.begin("Liskov Explorer #" + win.windowId + "###LiskovWin_" + win.windowId, pOpen, ImGuiWindowFlags.NoCollapse)) {
                    if (ImGui.isWindowFocused(ImGuiFocusedFlags.RootAndChildWindows)) {
                        activeWindowId = win.windowId;
                    }
                    drawWindowContents(win);
                }
                ImGui.end();
                if (!pOpen.get()) {
                    if (win.windowId == 1) setOpen(false);
                    else {
                        windows.remove(i);
                        i--;
                    }
                }
            }
        }
        FilePickerModal.draw();
        MubWidgets.CommandPalette.draw();
        MubWidgets.ToastHost.drawOverlay();
    }

    /** Embeddable render call for Manhattan's docked workspace {@code FILES} tab. */
    public void drawEmbedded() {
        flushFavoritesIfDirty(false);
        if (!windows.isEmpty()) {
            drawWindowContents(windows.get(0));
        }
    }

    private void drawWindowContents(ExplorerWindowState win) {
        LiskovFs fs = LiskovFs.get();
        DriveMount drive = fs.drives().get(win.driveId);
        if (drive == null) {
            drive = fs.drives().local();
            win.driveId = drive.driveId();
        }
        Path activeRoot = resolveActiveRoot(fs, drive, win);
        List<SyncWire.FolderSummary> remoteFolders = drive.isLocal()
                ? List.of()
                : LiskovSyncClient.get().foldersOf(drive.driveId());

        // Row 1: Focused Action Toolbar + right-aligned Settings menu
        drawToolbarRow(win, fs, drive, activeRoot);

        // Row 2: Clickable Breadcrumbs (or inline path editor)
        drawPathBar(win, fs, drive, activeRoot);

        // Offline server banner
        if (drive.isOffline()) {
            MubWidgets.termBadge("OFFLINE | READ-ONLY", SemanticColor.INK_MUTED);
            ImGui.sameLine();
            MubTheme.textColored(MubTheme.DIM, "Server ID " + drive.driveId() + " | Browse cached or drag to LOCAL.");
        }

        // Non-destructive Peer Conflict Banner
        for (LiskovReloadBus.ConflictNotice cn : LiskovSyncClient.get().activeConflicts().values()) {
            MubWidgets.termBadge("SYNC CONFLICT", SemanticColor.WARN);
            ImGui.sameLine();
            MubTheme.textColored(MubTheme.FG, cn.relativePath() + " updated to v" + cn.serverVersion() + " by " + cn.authorName());
            ImGui.sameLine();
            if (MubWidgets.termButton("USE SERVER##us_" + cn.repoId(), SemanticColor.WARN)) {
                LiskovSyncClient.get().setDirty(cn.repoId(), false);
                LiskovSyncClient.get().clearConflict(cn.repoId());
                for (SyncWire.FolderSummary fsSum : LiskovSyncClient.get().foldersOf(cn.serverId())) {
                    for (SyncWire.RepoEntry e : fsSum.entries) {
                        if (e.repoId.equals(cn.repoId())) LiskovSyncClient.get().requestDownload(e);
                    }
                }
            }
            ImGui.sameLine();
            if (MubWidgets.termButton("DISMISS##dc_" + cn.repoId(), SemanticColor.INK_MUTED)) {
                LiskovSyncClient.get().clearConflict(cn.repoId());
            }
        }

        // Row 3: Search, Recursive Toggle, File-Type Filter Chips & View Mode Switcher
        drawFilterRow(win, fs);

        ImGui.separator();
        float bodyH = ImGui.getContentRegionAvailY();
        MubTheme.UiConfig cfg = MubTheme.config();

        // 1. Left Drives Sidebar (resizable)
        float sidebarW = Math.max(130f, Math.min(360f, cfg.sidebarWidth));
        if (ImGui.beginChild("##sidebar_" + win.windowId, sidebarW, bodyH, true)) {
            drawDrivesSidebar(win, fs);
        }
        ImGui.endChild();
        ImGui.sameLine(0f, 0f);
        drawVerticalSplitter("##split_side_" + win.windowId, bodyH, true);
        ImGui.sameLine(0f, 0f);

        // 2. Center Miller Columns / List / Grid
        boolean showInsp = (win.windowId == activeWindowId || windows.size() == 1);
        float inspW = showInsp ? Math.max(260f, Math.min(640f, cfg.inspectorWidth)) : 0f;
        float splitterOverhead = showInsp ? 6f : 0f;
        float centerW = Math.max(220f, ImGui.getContentRegionAvailX() - inspW - splitterOverhead);
        int centerFlags = (win.viewMode == ExplorerWindowState.ViewMode.COLUMNS && !isRecursiveActive(win))
                ? ImGuiWindowFlags.HorizontalScrollbar
                : ImGuiWindowFlags.None;
        if (ImGui.beginChild("##center_" + win.windowId, centerW, bodyH, true, centerFlags)) {
            if (win.viewingTrash) {
                drawTrashView(win);
            } else if (isRecursiveActive(win)) {
                drawDirectoryListView(win, fs, drive, activeRoot, activeRoot, remoteFolders, true);
            } else if (win.viewMode == ExplorerWindowState.ViewMode.COLUMNS) {
                drawMillerColumns(win, fs, drive, activeRoot, remoteFolders, bodyH - 16f);
            } else if (win.viewMode == ExplorerWindowState.ViewMode.LIST) {
                Path curDir = currentDirectory(win, activeRoot);
                drawDirectoryListView(win, fs, drive, activeRoot, curDir, remoteFolders, false);
            } else {
                Path curDir = currentDirectory(win, activeRoot);
                drawDirectoryGridView(win, fs, drive, activeRoot, curDir, remoteFolders);
            }
        }
        ImGui.endChild();

        // 3. Right Inspector (resizable, AlwaysVerticalScrollbar prevents width oscillation)
        if (showInsp) {
            ImGui.sameLine(0f, 0f);
            drawVerticalSplitter("##split_insp_" + win.windowId, bodyH, false);
            ImGui.sameLine(0f, 0f);
            if (ImGui.beginChild("##insp_" + win.windowId, inspW, bodyH, true, ImGuiWindowFlags.AlwaysVerticalScrollbar)) {
                inspector.draw(win, drive, vcs, favorites, trash, watcher, this::invalidateCache);
            }
            ImGui.endChild();
        }

        drawRenameModal(win, drive);
        drawShortcutsModal(win);
    }

    private void drawToolbarRow(ExplorerWindowState win, LiskovFs fs, DriveMount drive, Path activeRoot) {
        MubWidgets.termBadge(drive.isLocal() ? "LOCAL" : drive.displayName(),
                drive.isLocal() ? SemanticColor.FOCUS : SemanticColor.BOT);
        MubWidgets.tooltip("Active Drive", drive.rootDir().toString());

        ImGui.sameLine();
        if (MubWidgets.termButton("<##bk_" + win.windowId, win.backStack.isEmpty() ? SemanticColor.INK_MUTED : SemanticColor.FOCUS)) {
            navigateBack(win);
        }
        MubWidgets.tooltip("Back (Alt+Left)", "Return to previous folder or drive.");
        ImGui.sameLine();
        if (MubWidgets.termButton(">##fw_" + win.windowId, win.forwardStack.isEmpty() ? SemanticColor.INK_MUTED : SemanticColor.FOCUS)) {
            navigateForward(win);
        }
        MubWidgets.tooltip("Forward (Alt+Right)", "Move forward in navigation history.");

        ImGui.sameLine();
        if (MubWidgets.termButton(LiskovIcons.label(LiskovIcons.FILE, "COPY PATH") + "##cp_" + win.windowId, SemanticColor.INK_MUTED)) {
            fs.copyPathToClipboard(win.selectedPath != null ? win.selectedPath : (win.activeDir != null ? win.activeDir : activeRoot));
            MubWidgets.ToastHost.push("Copied path", SemanticColor.PLAYER);
        }
        MubWidgets.tooltip("Copy Path", "Copy current folder or selected file path to clipboard.");

        ImGui.sameLine();
        if (MubWidgets.termButton(LiskovIcons.label(LiskovIcons.FOLDER_OPEN, "OS EXPLORER") + "##ex_" + win.windowId, SemanticColor.INK_MUTED)) {
            fs.openInExplorer(win.selectedPath != null ? win.selectedPath : (win.activeDir != null ? win.activeDir : activeRoot));
        }
        MubWidgets.tooltip("Open in OS File Explorer", "Open the selected location in Windows Explorer / Finder.");

        ImGui.sameLine();
        if (watcher != null && MubWidgets.termButton(LiskovIcons.label(LiskovIcons.REFRESH, "RELOAD") + "##rl_" + win.windowId, SemanticColor.INK_MUTED)) {
            forceReload();
        }
        MubWidgets.tooltip("Reload Files (F5 / Ctrl+R)", "Scan disk immediately for external modifications.");

        ImGui.sameLine();
        if (MubWidgets.termButton(LiskovIcons.label(LiskovIcons.FOLDER_PLUS, "NEW WINDOW") + "##nw_" + win.windowId, SemanticColor.FOCUS)) {
            spawnSecondWindow();
        }
        MubWidgets.tooltip("Open Second Window (Ctrl+N)", "Open an extra Explorer window for side-by-side drag & drop between drives.");

        for (ToolbarAction act : TOOLBAR_ACTIONS) {
            ImGui.sameLine();
            SemanticColor role = act.colorSupplier() != null ? act.colorSupplier().get() : SemanticColor.INK_MUTED;
            if (MubWidgets.termButton(act.label() + "##tb_" + act.id() + "_" + win.windowId,
                    role != null ? role : SemanticColor.INK_MUTED)) {
                act.onClick().run();
            }
            if (act.tooltipTitle() != null) {
                MubWidgets.tooltip(act.tooltipTitle(), act.tooltipDescription() != null ? act.tooltipDescription() : "");
            }
        }

        // Right-aligned compact Settings dropdown
        String settingsLabel = LiskovIcons.label(LiskovIcons.SETTINGS, "SETTINGS") + "##cfg_" + win.windowId;
        float btnW = ImGui.calcTextSize(settingsLabel.substring(0, settingsLabel.indexOf("##"))).x + 20f;
        float targetX = ImGui.getCursorPosX() + Math.max(8f, ImGui.getContentRegionAvailX() - btnW);
        ImGui.sameLine();
        ImGui.setCursorPosX(targetX);
        if (MubWidgets.termButton(settingsLabel, SemanticColor.META)) {
            ImGui.openPopup("##liskov_settings_" + win.windowId);
        }
        MubWidgets.tooltip("Explorer Settings", "Auto-watch, theme preset, title/pause card, and shortcuts.");

        if (ImGui.beginPopup("##liskov_settings_" + win.windowId)) {
            if (watcher != null) {
                boolean on = watcher.isEnabled();
                if (ImGui.menuItem((on ? "[x] " : "[ ] ") + "Auto-Watch Disk (2s)")) {
                    watcher.setEnabled(!on);
                }
            }
            boolean showCard = MubTheme.config().showMenuOverview;
            if (ImGui.menuItem((showCard ? "[x] " : "[ ] ") + "Title/Pause Menu Card")) {
                MubTheme.config().showMenuOverview = !showCard;
                MubTheme.saveToDisk();
            }
            if (ImGui.menuItem("Cycle Theme (" + MubTheme.preset().displayName + ")")) {
                MubTheme.cyclePreset();
            }
            ImGui.separator();
            if (ImGui.menuItem("Explorer Cheatsheet")) {
                win.showShortcutsPopup = true;
            }
            if (ImGui.menuItem("Configure All Shortcuts...")) {
                LiskovShortcutsWindow.get().open("");
            }
            ImGui.endPopup();
        }
    }

    private void drawPathBar(ExplorerWindowState win, LiskovFs fs, DriveMount drive, Path activeRoot) {
        if (win.editingPathBar) {
            if (win.focusPathBarNextFrame) {
                ImGui.setKeyboardFocusHere();
                win.focusPathBarNextFrame = false;
            }
            float w = Math.max(200f, ImGui.getContentRegionAvailX() - 72f);
            ImGui.setNextItemWidth(w);
            boolean submit = ImGui.inputText("##path_edit_" + win.windowId, win.pathBarBuf,
                    ImGuiInputTextFlags.EnterReturnsTrue | ImGuiInputTextFlags.AutoSelectAll);
            ImGui.sameLine();
            if (submit || MubWidgets.termButton("GO##pgo_" + win.windowId, SemanticColor.FOCUS)) {
                navigateToRawPath(win, fs, win.pathBarBuf.get());
                win.editingPathBar = false;
            }
            ImGui.sameLine();
            if (MubWidgets.termButton("X##pc_" + win.windowId, SemanticColor.INK_MUTED)) {
                win.editingPathBar = false;
            }
            return;
        }

        // Clickable Breadcrumb segments
        String driveLabel = drive.isLocal() ? "LOCAL" : drive.displayName();
        if (MubWidgets.termButton(driveLabel + "##bc_drv_" + win.windowId, SemanticColor.FOCUS)) {
            win.pushBack();
            win.viewingTrash = false;
            win.columnDirs.clear();
            win.selectedPath = null;
            win.multiSelection.clear();
        }
        if (win.viewingTrash) {
            ImGui.sameLine();
            MubTheme.textColored(MubTheme.GUTTER, ">");
            ImGui.sameLine();
            MubTheme.textColored(MubTheme.ERR, ".trash");
        } else {
            if (drive.isLocal()) {
                ImGui.sameLine();
                MubTheme.textColored(MubTheme.GUTTER, ">");
                ImGui.sameLine();
                if (MubWidgets.termButton(win.namespaceId + "##bc_ns_" + win.windowId, SemanticColor.INK_MUTED)) {
                    win.pushBack();
                    win.columnDirs.clear();
                    win.selectedPath = null;
                    win.multiSelection.clear();
                }
            }
            for (int i = 0; i < win.columnDirs.size(); i++) {
                Path colDir = win.columnDirs.get(i);
                ImGui.sameLine();
                MubTheme.textColored(MubTheme.GUTTER, ">");
                ImGui.sameLine();
                String segName = colDir.getFileName() == null ? colDir.toString() : colDir.getFileName().toString();
                if (MubWidgets.termButton(segName + "##bc_" + win.windowId + "_" + i,
                        i == win.columnDirs.size() - 1 ? SemanticColor.PLAYER : SemanticColor.INK_MUTED)) {
                    win.pushBack();
                    while (win.columnDirs.size() > i + 1) win.columnDirs.remove(win.columnDirs.size() - 1);
                    win.selectedPath = null;
                    win.multiSelection.clear();
                }
            }
        }

        // Right-aligned Edit Path button
        ImGui.sameLine();
        float avail = ImGui.getContentRegionAvailX();
        if (avail > 52f) {
            ImGui.setCursorPosX(ImGui.getCursorPosX() + avail - 46f);
        }
        if (MubWidgets.termButton("EDIT##pe_" + win.windowId, SemanticColor.INK_MUTED)) {
            Path cur = win.viewingTrash ? fs.trashDir() : currentDirectory(win, activeRoot);
            win.pathBarBuf.set(cur.toAbsolutePath().normalize().toString());
            win.editingPathBar = true;
            win.focusPathBarNextFrame = true;
        }
        MubWidgets.tooltip("Edit / Paste Path", "Enter an absolute path inside LOCAL or a mounted Server Drive.");
    }

    private void drawFilterRow(ExplorerWindowState win, LiskovFs fs) {
        if (win.focusSearchNextFrame) {
            ImGui.setKeyboardFocusHere();
            win.focusSearchNextFrame = false;
        }
        ImGui.setNextItemWidth(175f);
        ImGui.inputTextWithHint("##search_" + win.windowId, LiskovIcons.label(LiskovIcons.SEARCH, "Filter (Ctrl+F)..."), win.search);
        MubWidgets.tooltip("Filter Files", "Type to filter visible entries by filename (Shortcut: Ctrl+F, Esc clears).");
        ImGui.sameLine();
        if (MubWidgets.termToggle("rec_" + win.windowId, "SUB", win.recursiveSearch, SemanticColor.WARN)) {
            win.recursiveSearch = !win.recursiveSearch;
        }
        MubWidgets.tooltip("Recursive Search", "When enabled, search inside subfolders below the current root.");

        for (LiskovFileType ft : fs.fileTypes().all()) {
            if (ft.primaryExtension().isEmpty() || ft == dev.liskov.core.FileTypeRegistry.CONFIG || ft == dev.liskov.core.FileTypeRegistry.LOG) continue;
            ImGui.sameLine();
            boolean active = ft.id().equals(win.filterFileTypeId);
            if (MubWidgets.termButton(ft.monogram() + "##ft_" + win.windowId + "_" + ft.id(),
                    active ? ft.colorRole() : SemanticColor.INK_MUTED)) {
                win.filterFileTypeId = active ? null : ft.id();
            }
            MubWidgets.tooltip("Filter: " + ft.displayName(),
                    "Toggle filter for " + ft.primaryExtension() + " files.");
        }
        ImGui.sameLine();
        if (MubWidgets.termButton(LiskovIcons.label(LiskovIcons.COLUMNS, "COLS") + "##v1_" + win.windowId,
                win.viewMode == ExplorerWindowState.ViewMode.COLUMNS ? SemanticColor.FOCUS : SemanticColor.INK_MUTED)) {
            setViewMode(win, ExplorerWindowState.ViewMode.COLUMNS);
        }
        MubWidgets.tooltip("Miller Columns View (Ctrl+1)", "Multi-column folder tree navigation.");
        ImGui.sameLine();
        if (MubWidgets.termButton(LiskovIcons.label(LiskovIcons.LIST, "LIST") + "##v2_" + win.windowId,
                win.viewMode == ExplorerWindowState.ViewMode.LIST ? SemanticColor.FOCUS : SemanticColor.INK_MUTED)) {
            setViewMode(win, ExplorerWindowState.ViewMode.LIST);
        }
        MubWidgets.tooltip("Details List View (Ctrl+2)", "Sortable rows with type badge, version, size, and modified timestamp.");
        ImGui.sameLine();
        if (MubWidgets.termButton(LiskovIcons.label(LiskovIcons.GRID, "GRID") + "##v3_" + win.windowId,
                win.viewMode == ExplorerWindowState.ViewMode.GRID ? SemanticColor.FOCUS : SemanticColor.INK_MUTED)) {
            setViewMode(win, ExplorerWindowState.ViewMode.GRID);
        }
        MubWidgets.tooltip("Icon Grid View (Ctrl+3)", "Large visual tiles for folders and schematics.");
    }

    private void drawVerticalSplitter(String id, float height, boolean isSidebar) {
        ImGui.invisibleButton(id, 6f, height);
        boolean hovered = ImGui.isItemHovered();
        boolean active = ImGui.isItemActive();
        if (hovered || active) {
            ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
        }
        float x0 = ImGui.getItemRectMinX();
        float y0 = ImGui.getItemRectMinY();
        float y1 = ImGui.getItemRectMaxY();
        if (hovered || active) {
            ImGui.getWindowDrawList().addRectFilled(x0 + 2f, y0, x0 + 4f, y1, MubTheme.u32(MubTheme.ACCENT, active ? 0.9f : 0.45f));
        }
        if (active) {
            float dx = ImGui.getIO().getMouseDeltaX();
            if (dx != 0f) {
                MubTheme.UiConfig cfg = MubTheme.config();
                if (isSidebar) {
                    cfg.sidebarWidth = Math.max(130f, Math.min(360f, cfg.sidebarWidth + dx));
                } else {
                    cfg.inspectorWidth = Math.max(260f, Math.min(640f, cfg.inspectorWidth - dx));
                }
            }
        }
        if (ImGui.isItemDeactivatedAfterEdit() || (hovered && ImGui.isMouseReleased(ImGuiMouseButton.Left))) {
            MubTheme.saveToDisk();
        }
    }

    private void drawDrivesSidebar(ExplorerWindowState win, LiskovFs fs) {
        MubWidgets.sectionHeader("FAVORITES");
        if (favorites.favorites.isEmpty()) {
            MubTheme.textColored(MubTheme.GUTTER, "(Star items in Inspector)");
        }
        for (int i = 0; i < favorites.favorites.size(); i++) {
            var fav = favorites.favorites.get(i);
            if (ImGui.selectable("* " + fav.label + "##favs_" + win.windowId + "_" + i, false)) {
                jumpTo(fav.driveId, fav.relativePath);
            }
            MubWidgets.tooltip("Jump to Favorite", fav.driveId + ":/" + fav.relativePath);
        }
        ImGui.spacing();

        if (ImGui.selectable((win.showRecentSection ? "v " : "> ") + "RECENT (" + Math.min(8, favorites.recent.size()) + ")##rec_hdr_" + win.windowId, false)) {
            win.showRecentSection = !win.showRecentSection;
        }
        if (win.showRecentSection) {
            int max = Math.min(8, favorites.recent.size());
            if (max == 0) {
                MubTheme.textColored(MubTheme.GUTTER, "(No recent files)");
            }
            for (int i = 0; i < max; i++) {
                var r = favorites.recent.get(i);
                if (ImGui.selectable("  " + r.label + "##rec_" + win.windowId + "_" + i, false)) {
                    jumpTo(r.driveId, r.relativePath);
                }
                MubWidgets.tooltip("Recent File", r.driveId + ":/" + r.relativePath);
            }
        }
        ImGui.spacing();

        MubWidgets.sectionHeader("DRIVE: LOCAL");
        for (LiskovNamespace ns : fs.namespaces()) {
            boolean sel = LiskovDrives.LOCAL_DRIVE_ID.equals(win.driveId) && !win.viewingTrash && ns.id().equals(win.namespaceId);
            MubWidgets.termBadge(ns.badge(), ns.accentRole());
            ImGui.sameLine();
            if (ImGui.selectable(ns.displayName() + "##ns_" + win.windowId + "_" + ns.id(), sel)) {
                win.pushBack();
                win.driveId = LiskovDrives.LOCAL_DRIVE_ID;
                win.namespaceId = ns.id();
                win.viewingTrash = false;
                win.columnDirs.clear();
                win.selectedPath = null;
                win.multiSelection.clear();
                win.selectionAnchor = null;
                persistWindowPrefs(win);
            }
            MubWidgets.tooltip(ns.displayName(), "Local workspace namespace (drop items here to copy/move).");
            acceptDropTarget(fs.drives().local(), ns.id());
        }
        if (ImGui.selectable(LiskovIcons.label(LiskovIcons.TRASH, ".trash") + "##tr_" + win.windowId, win.viewingTrash)) {
            win.pushBack();
            win.driveId = LiskovDrives.LOCAL_DRIVE_ID;
            win.viewingTrash = true;
            win.selectedPath = null;
            win.multiSelection.clear();
        }
        MubWidgets.tooltip("Recoverable Trash", "View, restore, or permanently delete soft-deleted files in .trash/.");
        ImGui.spacing();

        MubWidgets.sectionHeader("SERVER DRIVES");
        List<DriveMount> srvs = fs.drives().serverDrives();
        if (srvs.isEmpty()) {
            MubTheme.textColored(MubTheme.GUTTER, "(Join a Liskov server)");
        }
        for (DriveMount d : srvs) {
            boolean sel = d.driveId().equals(win.driveId) && !win.viewingTrash;
            boolean online = !d.isOffline();
            MubWidgets.termBadge(online ? "ON" : "OF", online ? SemanticColor.MR : SemanticColor.INK_MUTED);
            ImGui.sameLine();
            if (ImGui.selectable(d.displayName() + "##srv_" + win.windowId + "_" + d.driveId(), sel)) {
                win.pushBack();
                win.driveId = d.driveId();
                win.viewingTrash = false;
                win.columnDirs.clear();
                win.selectedPath = null;
                win.multiSelection.clear();
                win.selectionAnchor = null;
                persistWindowPrefs(win);
            }
            MubWidgets.tooltip(d.displayName(),
                    online ? "Connected server drive (drop items to copy/sync)." : "Offline cached server drive (read-only).");
            acceptDropTarget(d, "");
        }
    }

    private void drawMillerColumns(
            ExplorerWindowState win,
            LiskovFs fs,
            DriveMount drive,
            Path activeRoot,
            List<SyncWire.FolderSummary> remoteFolders,
            float colH
    ) {
        List<Path> colRoots = new ArrayList<>();
        colRoots.add(activeRoot);
        colRoots.addAll(win.columnDirs);

        for (int c = 0; c < colRoots.size(); c++) {
            Path dir = colRoots.get(c);
            boolean existsOrVirtual = Files.isDirectory(dir) || (!drive.isLocal() && !remoteFolders.isEmpty());
            if (!existsOrVirtual) continue;
            if (c > 0) ImGui.sameLine();
            if (ImGui.beginChild("##col_" + win.windowId + "_" + c, 224f, colH, true)) {
                String title = c == 0 ? (drive.isLocal() ? win.namespaceId.toUpperCase(Locale.ROOT) : drive.displayName())
                        : dir.getFileName().toString();
                MubTheme.textColored(MubTheme.DIM, title);
                ImGui.separator();

                List<DirectoryCache.CachedEntry> cached = dirCache.listDir(drive, dir, fs, vcs, remoteFolders);
                List<DirectoryCache.CachedEntry> entries = dirCache.filterAndSort(
                        cached, win.search.get(), win.filterFileTypeId, win.sortColumn, win.sortAscending);
                List<Path> orderedPaths = entries.stream().map(DirectoryCache.CachedEntry::path).toList();
                if (c == colRoots.size() - 1) {
                    win.activeDir = dir;
                    win.activeEntries = orderedPaths;
                }

                for (DirectoryCache.CachedEntry ce : entries) {
                    Path entry = ce.path();
                    boolean sel = isSelected(win, entry) || (c < win.columnDirs.size() && entry.equals(win.columnDirs.get(c)));

                    if (ce.isDir()) {
                        MubWidgets.folderIcon(ce.cloudOnly() ? MubTheme.PLAYER : MubTheme.META, 14f);
                        ImGui.sameLine();
                        String label = ce.name() + (ce.cloudOnly() ? " [CLOUD]" : "");
                        if (ImGui.selectable(label + "##d_" + c + "_" + ce.name(), sel)) {
                            ImGuiIO io = ImGui.getIO();
                            if (io.getKeyShift() || io.getKeyCtrl() || io.getKeySuper()) {
                                applySelectionClick(win, drive, ce, orderedPaths);
                            } else {
                                while (win.columnDirs.size() > c) win.columnDirs.remove(win.columnDirs.size() - 1);
                                win.columnDirs.add(entry);
                                applySelectionClick(win, drive, ce, orderedPaths);
                            }
                        }
                        float rx1 = ImGui.getItemRectMaxX();
                        float ryMid = (ImGui.getItemRectMinY() + ImGui.getItemRectMaxY()) * 0.5f;
                        MubWidgets.drawChevronRightAt(ImGui.getWindowDrawList(), rx1 - 8f, ryMid, 3.5f, MubTheme.u32(MubTheme.GUTTER));
                        MubWidgets.tooltip("Folder: " + ce.name(), "Click: Open column  |  Shift/Ctrl+Click: Multi-select  |  Right-click: Menu");
                        if (!ce.cloudOnly()) {
                            drawEntryDragAndMenu(win, drive, entry, ce.relPath(), true);
                            acceptDropTarget(drive, ce.relPath());
                        }
                    } else {
                        LiskovFileType ft = ce.fileType() != null ? ce.fileType() : FileTypeRegistryFallback.GENERIC;
                        MubWidgets.fileTypeBadge(ft, false);
                        ImGui.sameLine();
                        if (ce.cloudOnly()) {
                            MubWidgets.termBadge("CLD", SemanticColor.PLAYER);
                            ImGui.sameLine();
                        }
                        String suffix = ce.vcsVersion() > 0 ? " [v" + ce.vcsVersion() + "]" : "";
                        if (ImGui.selectable(ce.name() + suffix + "##f_" + c + "_" + ce.name(), sel)) {
                            while (win.columnDirs.size() > c) win.columnDirs.remove(win.columnDirs.size() - 1);
                            applySelectionClick(win, drive, ce, orderedPaths);
                        }
                        MubWidgets.tooltip(ce.name() + suffix,
                                (ce.cloudOnly() ? "Cloud-only file (click to download)  |  " : "")
                                        + ft.displayName() + "  |  Shift/Ctrl+Click: Multi-select");
                        if (!ce.cloudOnly()) {
                            drawEntryDragAndMenu(win, drive, entry, ce.relPath(), false);
                        }
                    }
                }
                if (!drive.isOffline() && c == colRoots.size() - 1) {
                    ImGui.separator();
                    drawNewFolderBar(win, drive, dir, c);
                }
            }
            ImGui.endChild();
            acceptDropTarget(drive, safeRel(drive, dir));
        }
    }

    private void drawDirectoryListView(
            ExplorerWindowState win,
            LiskovFs fs,
            DriveMount drive,
            Path activeRoot,
            Path dir,
            List<SyncWire.FolderSummary> remoteFolders,
            boolean recursive
    ) {
        float availW = Math.max(360f, ImGui.getContentRegionAvailX());
        List<DirectoryCache.CachedEntry> entries;
        if (recursive) {
            entries = dirCache.searchRecursive(
                    drive, activeRoot, win.search.get(), win.filterFileTypeId, fs, vcs, remoteFolders,
                    win.sortColumn, win.sortAscending);
        } else {
            List<DirectoryCache.CachedEntry> cached = dirCache.listDir(drive, dir, fs, vcs, remoteFolders);
            entries = dirCache.filterAndSort(cached, win.search.get(), win.filterFileTypeId, win.sortColumn, win.sortAscending);
        }
        List<Path> orderedPaths = entries.stream().map(DirectoryCache.CachedEntry::path).toList();
        win.activeDir = dir;
        win.activeEntries = orderedPaths;

        // Sortable column header strip
        float baseX = ImGui.getCursorScreenPosX();
        float colTypeX = baseX + availW - 220f;
        float colSizeX = baseX + availW - 155f;
        float colDateX = baseX + availW - 95f;

        drawSortHeader(win, ExplorerWindowState.SortColumn.NAME, "NAME", 0f);
        if (colTypeX > baseX + 120f) {
            ImGui.sameLine();
            ImGui.setCursorScreenPos(colTypeX, ImGui.getCursorScreenPosY());
            drawSortHeader(win, ExplorerWindowState.SortColumn.TYPE, "TYPE", 0f);
            ImGui.sameLine();
            ImGui.setCursorScreenPos(colSizeX, ImGui.getCursorScreenPosY());
            drawSortHeader(win, ExplorerWindowState.SortColumn.SIZE, "SIZE", 0f);
            ImGui.sameLine();
            ImGui.setCursorScreenPos(colDateX, ImGui.getCursorScreenPosY());
            drawSortHeader(win, ExplorerWindowState.SortColumn.MODIFIED, "MODIFIED", 0f);
        }
        ImGui.separator();

        if (!recursive && !win.columnDirs.isEmpty()) {
            if (ImGui.selectable("..  (Parent Folder)##list_up", false, 0, availW, 20f)) {
                navigateUp(win);
            }
            MubWidgets.tooltip("Go Up (Backspace)", "Return to parent directory.");
        }

        if (recursive && entries.isEmpty()) {
            MubTheme.textColored(MubTheme.GUTTER, "No matching files found in subfolders.");
        }

        ImDrawList dl = ImGui.getWindowDrawList();
        for (int i = 0; i < entries.size(); i++) {
            DirectoryCache.CachedEntry ce = entries.get(i);
            Path entry = ce.path();
            boolean sel = isSelected(win, entry);

            if (ImGui.selectable("##list_row_" + win.windowId + "_" + i, sel, 0, availW, 22f)) {
                applySelectionClick(win, drive, ce, orderedPaths);
            }
            if (ce.isDir() && ImGui.isItemHovered() && ImGui.isMouseDoubleClicked(ImGuiMouseButton.Left)) {
                enterDirectory(win, entry);
            }

            float rx0 = ImGui.getItemRectMinX();
            float ry0 = ImGui.getItemRectMinY();
            float ry1 = ImGui.getItemRectMaxY();
            float midY = (ry0 + ry1) * 0.5f;

            LiskovFileType ft = ce.fileType();
            if (ce.isDir()) {
                int col = MubTheme.u32(ce.cloudOnly() ? MubTheme.PLAYER : MubTheme.META);
                MubWidgets.drawFolderIconAt(dl, rx0 + 4f, midY - 6f, 15f, 12f,
                        MubTheme.u32(ce.cloudOnly() ? MubTheme.PLAYER : MubTheme.META, 0.22f), col);
            } else {
                int col = MubTheme.colorFor(ft.colorRole());
                dl.addRectFilled(rx0 + 3f, midY - 8f, rx0 + 24f, midY + 8f, MubTheme.u32(col, 0.16f));
                dl.addRect(rx0 + 3f, midY - 8f, rx0 + 24f, midY + 8f, MubTheme.u32(col));
                MubTheme.push(MubTheme.monoS());
                ImVec2 ts = ImGui.calcTextSize(ft.monogram());
                dl.addText(rx0 + 3f + (21f - ts.x) * 0.5f, midY - ts.y * 0.5f, MubTheme.u32(col), ft.monogram());
                ImGui.popFont();
            }

            String label = recursive ? ce.relPath() : ce.name();
            if (ce.cloudOnly()) label += " [CLOUD]";
            if (!ce.isDir() && ce.vcsVersion() > 0) label += " [v" + ce.vcsVersion() + "]";
            dl.pushClipRect(rx0 + 28f, ry0, Math.max(rx0 + 60f, colTypeX - 8f), ry1, true);
            dl.addText(rx0 + 30f, ry0 + 3f, MubTheme.u32(ce.cloudOnly() ? MubTheme.PLAYER : MubTheme.FG), label);
            dl.popClipRect();

            if (colTypeX > rx0 + 120f) {
                String typeStr = ce.isDir() ? "DIR" : ft.monogram();
                String sizeStr = (ce.isDir() || ce.cloudOnly()) ? "--" : formatSize(ce.sizeBytes());
                String dateStr = ce.cloudOnly() ? "CLOUD" : (ce.modifiedMs() > 0 ? LIST_DATE_FMT.format(Instant.ofEpochMilli(ce.modifiedMs())) : "--");
                MubTheme.push(MubTheme.small());
                dl.addText(colTypeX, ry0 + 4f, MubTheme.u32(ce.isDir() ? MubTheme.META : MubTheme.colorFor(ft.colorRole())), typeStr);
                dl.addText(colSizeX, ry0 + 4f, MubTheme.u32(MubTheme.DIM), sizeStr);
                dl.addText(colDateX, ry0 + 4f, MubTheme.u32(ce.cloudOnly() ? MubTheme.PLAYER : MubTheme.GUTTER), dateStr);
                ImGui.popFont();
            }

            MubWidgets.tooltip(label, ce.isDir()
                    ? "Double-click or Enter: Open  |  Shift/Ctrl+Click: Multi-select"
                    : (ce.cloudOnly() ? "Cloud-only (click to download)  |  " : "")
                            + ft.displayName() + "  |  " + formatSize(ce.sizeBytes()));
            if (!ce.cloudOnly()) {
                drawEntryDragAndMenu(win, drive, entry, ce.relPath(), ce.isDir());
                if (ce.isDir()) acceptDropTarget(drive, ce.relPath());
            }
        }

        if (!recursive && !drive.isOffline()) {
            ImGui.separator();
            drawNewFolderBar(win, drive, dir, 999);
        }
    }

    private void drawSortHeader(ExplorerWindowState win, ExplorerWindowState.SortColumn col, String label, float width) {
        boolean active = win.sortColumn == col;
        String text = label + (active ? (win.sortAscending ? " ^" : " v") : "");
        if (MubWidgets.termButton(text + "##sh_" + win.windowId + "_" + col.id,
                active ? SemanticColor.FOCUS : SemanticColor.INK_MUTED, width, 20f)) {
            if (active) {
                win.sortAscending = !win.sortAscending;
            } else {
                win.sortColumn = col;
                win.sortAscending = true;
            }
            persistWindowPrefs(win);
        }
    }

    private void drawDirectoryGridView(
            ExplorerWindowState win,
            LiskovFs fs,
            DriveMount drive,
            Path activeRoot,
            Path dir,
            List<SyncWire.FolderSummary> remoteFolders
    ) {
        List<DirectoryCache.CachedEntry> cached = dirCache.listDir(drive, dir, fs, vcs, remoteFolders);
        List<DirectoryCache.CachedEntry> entries = dirCache.filterAndSort(
                cached, win.search.get(), win.filterFileTypeId, win.sortColumn, win.sortAscending);
        List<Path> orderedPaths = entries.stream().map(DirectoryCache.CachedEntry::path).toList();
        win.activeDir = dir;
        win.activeEntries = orderedPaths;

        float availW = Math.max(160f, ImGui.getContentRegionAvailX());
        float tileW = 136f;
        float tileH = 104f;
        float gap = 8f;
        int cols = Math.max(1, (int) ((availW + gap) / (tileW + gap)));

        if (!win.columnDirs.isEmpty()) {
            if (MubWidgets.termButton(LiskovIcons.label(LiskovIcons.ARROW_UP, "PARENT FOLDER") + "##grid_up", SemanticColor.INK_MUTED)) {
                navigateUp(win);
            }
            MubWidgets.tooltip("Go Up (Backspace)", "Return to parent directory.");
            ImGui.separator();
        }

        ImDrawList dl = ImGui.getWindowDrawList();
        for (int i = 0; i < entries.size(); i++) {
            int colIdx = i % cols;
            if (colIdx > 0) ImGui.sameLine(0f, gap);

            DirectoryCache.CachedEntry ce = entries.get(i);
            Path entry = ce.path();
            boolean sel = isSelected(win, entry);

            ImGui.invisibleButton("##grid_tile_" + win.windowId + "_" + i, tileW, tileH);
            if (ImGui.isItemClicked(ImGuiMouseButton.Left)) {
                applySelectionClick(win, drive, ce, orderedPaths);
            }
            boolean hovered = ImGui.isItemHovered();
            if (ce.isDir() && hovered && ImGui.isMouseDoubleClicked(ImGuiMouseButton.Left)) {
                enterDirectory(win, entry);
            }

            float rx0 = ImGui.getItemRectMinX();
            float ry0 = ImGui.getItemRectMinY();
            float rx1 = ImGui.getItemRectMaxX();
            float ry1 = ImGui.getItemRectMaxY();

            int fill = MubTheme.u32(sel ? MubTheme.SEL : (hovered ? MubTheme.SURFACE : MubTheme.PANEL2));
            int border = MubTheme.u32(sel ? MubTheme.ACCENT : (hovered ? MubTheme.BORDER_HI : MubTheme.LINE));
            dl.addRectFilled(rx0, ry0, rx1, ry1, fill);
            dl.addRect(rx0, ry0, rx1, ry1, border, 0f, 0, sel ? 1.5f : 1.0f);

            LiskovFileType ft = ce.fileType();
            if (ce.isDir()) {
                float iw = 44f, ih = 34f;
                int fc = ce.cloudOnly() ? MubTheme.PLAYER : MubTheme.META;
                MubWidgets.drawFolderIconAt(dl, rx0 + (tileW - iw) * 0.5f, ry0 + 16f, iw, ih,
                        MubTheme.u32(fc, 0.20f), MubTheme.u32(fc));
                MubTheme.push(MubTheme.small());
                String tag = ce.cloudOnly() ? "CLOUD DIR" : "FOLDER";
                ImVec2 tagSz = ImGui.calcTextSize(tag);
                dl.addText(rx0 + (tileW - tagSz.x) * 0.5f, ry0 + 55f, MubTheme.u32(ce.cloudOnly() ? MubTheme.PLAYER : MubTheme.GUTTER), tag);
                ImGui.popFont();
            } else {
                int c = MubTheme.colorFor(ft.colorRole());
                float bw = 42f, bh = 36f;
                float bx = rx0 + (tileW - bw) * 0.5f;
                float by = ry0 + 14f;
                dl.addRectFilled(bx, by, bx + bw, by + bh, MubTheme.u32(c, 0.16f));
                dl.addRect(bx, by, bx + bw, by + bh, MubTheme.u32(c), 0f, 0, 1.5f);
                MubTheme.push(MubTheme.uiBold());
                ImVec2 ms = ImGui.calcTextSize(ft.monogram());
                dl.addText(bx + (bw - ms.x) * 0.5f, by + (bh - ms.y) * 0.5f, MubTheme.u32(c), ft.monogram());
                ImGui.popFont();

                if (ce.vcsVersion() > 0) {
                    String vs = "v" + ce.vcsVersion();
                    MubTheme.push(MubTheme.small());
                    ImVec2 vsz = ImGui.calcTextSize(vs);
                    dl.addText(rx1 - vsz.x - 6f, ry0 + 5f, MubTheme.u32(MubTheme.ACCENT), vs);
                    ImGui.popFont();
                }

                MubTheme.push(MubTheme.small());
                String szTxt = ce.cloudOnly() ? "CLOUD" : formatSize(ce.sizeBytes());
                ImVec2 ssz = ImGui.calcTextSize(szTxt);
                dl.addText(rx0 + (tileW - ssz.x) * 0.5f, ry0 + 55f, MubTheme.u32(ce.cloudOnly() ? MubTheme.PLAYER : MubTheme.GUTTER), szTxt);
                ImGui.popFont();
            }

            String clipName = clipText(ce.name(), tileW - 14f);
            ImVec2 nsz = ImGui.calcTextSize(clipName);
            dl.pushClipRect(rx0 + 4f, ry0 + 70f, rx1 - 4f, ry1 - 4f, true);
            dl.addText(rx0 + Math.max(6f, (tileW - nsz.x) * 0.5f), ry0 + 74f, MubTheme.u32(MubTheme.FG), clipName);
            dl.popClipRect();

            MubWidgets.tooltip(ce.name(), ce.isDir()
                    ? "Folder  |  Double-click or Enter: Open  |  Shift/Ctrl+Click: Select"
                    : ft.displayName() + "  |  " + (ce.cloudOnly() ? "Cloud-only (click to download)" : formatSize(ce.sizeBytes())));
            if (!ce.cloudOnly()) {
                drawEntryDragAndMenu(win, drive, entry, ce.relPath(), ce.isDir());
                if (ce.isDir()) acceptDropTarget(drive, ce.relPath());
            }
        }

        if (!drive.isOffline()) {
            ImGui.separator();
            drawNewFolderBar(win, drive, dir, 998);
        }
    }

    private void drawNewFolderBar(ExplorerWindowState win, DriveMount drive, Path dir, int suffix) {
        if (win.focusNewFolderNextFrame) {
            ImGui.setKeyboardFocusHere();
            win.focusNewFolderNextFrame = false;
        }
        ImGui.setNextItemWidth(138f);
        boolean submit = ImGui.inputTextWithHint("##nf_" + win.windowId + "_" + suffix, "New folder...",
                win.newFolderName, ImGuiInputTextFlags.EnterReturnsTrue);
        MubWidgets.tooltip("New Folder (Ctrl+Shift+N)", "Type a name and press Enter (or click +) to create a subfolder.");
        ImGui.sameLine();
        boolean clicked = MubWidgets.termButton("+##nfb_" + win.windowId + "_" + suffix, SemanticColor.INK_MUTED);
        if ((submit || clicked) && !win.newFolderName.get().isBlank()) {
            String safe = LiskovPaths.safeName(win.newFolderName.get());
            Path target = dir.resolve(safe);
            try {
                if (Files.exists(target)) {
                    MubWidgets.ToastHost.push("Already exists: " + safe, SemanticColor.WARN);
                } else {
                    Files.createDirectories(target);
                    win.newFolderName.set("");
                    win.selectedPath = target;
                    win.multiSelection.clear();
                    win.multiSelection.add(target);
                    win.selectionAnchor = target;
                    dirCache.invalidateDir(drive.driveId(), dir);
                    MubWidgets.ToastHost.push("Created folder " + safe, SemanticColor.MR);
                }
            } catch (IOException e) {
                MubWidgets.ToastHost.push("Create folder failed: " + e.getMessage(), SemanticColor.DANGER);
            }
        }
    }

    private void drawEntryDragAndMenu(
            ExplorerWindowState win, DriveMount drive, Path entry, String rel, boolean isDir
    ) {
        if (ImGui.beginDragDropSource(ImGuiDragDropFlags.None)) {
            List<String> dragged = new ArrayList<>();
            if (win.multiSelection.contains(entry) && win.multiSelection.size() > 1) {
                for (Path p : win.multiSelection) {
                    String pr = safeRel(drive, p);
                    if (!pr.isEmpty()) dragged.add(pr);
                }
            } else if (!rel.isEmpty()) {
                dragged.add(rel);
            }
            pendingDrag = new DragPayload(drive.driveId(), dragged);
            ImGui.setDragDropPayload(DND_PAYLOAD, rel);
            ImGui.textUnformatted(dragged.size() > 1 ? dragged.size() + " items" : entry.getFileName().toString());
            ImGui.endDragDropSource();
        }

        if (ImGui.beginPopupContextItem("##ctx_" + win.windowId + "_" + rel)) {
            if (!isSelected(win, entry)) {
                win.multiSelection.clear();
                win.multiSelection.add(entry);
                win.selectionAnchor = entry;
                win.selectedPath = entry;
            }
            if (isDir && ImGui.menuItem("Open Folder (Enter)")) {
                enterDirectory(win, entry);
            }
            if (ImGui.menuItem("Copy (Ctrl+C)")) copySelection(win, drive, false);
            if (!drive.isOffline() && ImGui.menuItem("Cut (Ctrl+X)")) copySelection(win, drive, true);
            if (!drive.isOffline() && !clipRelPaths.isEmpty() && ImGui.menuItem("Paste Here (Ctrl+V)")) {
                if (isDir) pasteIntoDir(drive, entry);
                else pasteClipboard(win, drive);
            }
            if (!drive.isOffline() && ImGui.menuItem("Rename (F2)")) {
                beginRename(win, entry);
            }
            if (ImGui.menuItem("Copy Path")) {
                LiskovFs.get().copyPathToClipboard(entry);
                MubWidgets.ToastHost.push("Copied path", SemanticColor.PLAYER);
            }
            if (!drive.isOffline() && !win.viewingTrash && ImGui.menuItem("Move to .trash (Del)")) {
                trashSelection(win, LiskovFs.get());
            }
            ImGui.endPopup();
        }
    }

    private void drawTrashView(ExplorerWindowState win) {
        MubWidgets.sectionHeader(".TRASH (RECOVERABLE)");
        List<TrashManager.TrashedItem> items = trash.list();
        if (!items.isEmpty()) {
            if (!win.confirmEmptyTrash) {
                if (MubWidgets.termButton("EMPTY TRASH (" + items.size() + ")##tr_empty", SemanticColor.DANGER)) {
                    win.confirmEmptyTrash = true;
                }
            } else {
                MubTheme.textColored(MubTheme.ERR, "Permanently delete all " + items.size() + " item(s)?");
                ImGui.sameLine();
                if (MubWidgets.termButton("CONFIRM EMPTY##tr_ec", SemanticColor.DANGER)) {
                    try {
                        trash.emptyTrash();
                        win.confirmEmptyTrash = false;
                        MubWidgets.ToastHost.push("Emptied .trash/", SemanticColor.MR);
                    } catch (IOException e) {
                        MubWidgets.ToastHost.push("Empty trash failed: " + e.getMessage(), SemanticColor.DANGER);
                    }
                }
                ImGui.sameLine();
                if (MubWidgets.termButton("CANCEL##tr_ex", SemanticColor.INK_MUTED)) {
                    win.confirmEmptyTrash = false;
                }
            }
            ImGui.separator();
        }

        if (items.isEmpty()) {
            MubTheme.textColored(MubTheme.GUTTER, "Trash is empty.");
            return;
        }
        for (TrashManager.TrashedItem item : items) {
            MubTheme.textColored(MubTheme.FG, item.fileName);
            ImGui.sameLine();
            String meta = (item.directory ? "DIR" : formatSize(item.sizeBytes))
                    + " | " + LIST_DATE_FMT.format(Instant.ofEpochMilli(item.deletedAtMs));
            MubTheme.textColored(MubTheme.GUTTER, meta);
            ImGui.sameLine();
            if (MubWidgets.termButton(LiskovIcons.label(LiskovIcons.HISTORY, "RESTORE") + "##tr_" + item.id, SemanticColor.MR)) {
                try {
                    Path restored = trash.restore(item.id);
                    dirCache.invalidateAll();
                    MubWidgets.ToastHost.push("Restored " + (restored != null ? restored.getFileName() : item.fileName), SemanticColor.MR);
                } catch (Exception e) {
                    MubWidgets.ToastHost.push("Restore failed: " + e.getMessage(), SemanticColor.DANGER);
                }
            }
            MubWidgets.tooltip("Restore", "Original path: " + item.originalPath);
            ImGui.sameLine();
            if (MubWidgets.termButton("DELETE##td_" + item.id, SemanticColor.DANGER)) {
                try {
                    trash.deletePermanently(item.id);
                    MubWidgets.ToastHost.push("Deleted permanently: " + item.fileName, SemanticColor.WARN);
                } catch (Exception e) {
                    MubWidgets.ToastHost.push("Delete failed: " + e.getMessage(), SemanticColor.DANGER);
                }
            }
            MubWidgets.tooltip("Delete Permanently", "Remove from disk permanently (cannot be undone).");
        }
    }

    private void beginRename(ExplorerWindowState win, Path target) {
        win.renamingPath = target;
        win.renameBuf.set(target.getFileName().toString());
        win.focusRenameNextFrame = true;
        win.renameSelectStemPending = !Files.isDirectory(target);
    }

    private void drawRenameModal(ExplorerWindowState win, DriveMount drive) {
        if (win.renamingPath == null) return;
        if (win.focusRenameNextFrame) {
            ImGui.openPopup("Rename Item###LiskovRename");
        }
        if (ImGui.beginPopupModal("Rename Item###LiskovRename", ImGuiWindowFlags.AlwaysAutoResize)) {
            MubTheme.textColored(MubTheme.DIM, "New name for " + win.renamingPath.getFileName() + ":");
            if (win.focusRenameNextFrame) {
                ImGui.setKeyboardFocusHere();
                win.focusRenameNextFrame = false;
            }
            ImGui.setNextItemWidth(280f);
            boolean submit = ImGui.inputText("##rename_in", win.renameBuf,
                    ImGuiInputTextFlags.EnterReturnsTrue | ImGuiInputTextFlags.CallbackAlways,
                    new ImGuiInputTextCallback() {
                        @Override
                        public void accept(imgui.ImGuiInputTextCallbackData data) {
                            if (win.renameSelectStemPending) {
                                win.renameSelectStemPending = false;
                                String text = win.renameBuf.get();
                                int dot = text.lastIndexOf('.');
                                int end = (dot > 0) ? dot : text.length();
                                data.setSelectionStart(0);
                                data.setSelectionEnd(end);
                            }
                        }
                    });
            String candidate = LiskovPaths.safeName(win.renameBuf.get());
            Path target = win.renamingPath.resolveSibling(candidate);
            boolean collision = !target.equals(win.renamingPath) && Files.exists(target);
            if (collision) {
                MubTheme.textColored(MubTheme.WARN, "A file or folder named '" + candidate + "' already exists.");
            }
            if ((submit || MubWidgets.termButton("RENAME", SemanticColor.FOCUS)) && !collision) {
                String oldRel = safeRel(drive, win.renamingPath);
                try {
                    if (!target.equals(win.renamingPath)) {
                        Files.move(win.renamingPath, target);
                        if (!drive.isLocal() && !drive.isOffline() && !oldRel.isEmpty()) {
                            LiskovSyncClient.get().requestRename(null, VcsStore.repoIdFor(oldRel), safeRel(drive, target));
                        }
                        win.selectedPath = target;
                        win.multiSelection.remove(win.renamingPath);
                        win.multiSelection.add(target);
                        dirCache.invalidateDir(drive.driveId(), win.renamingPath.getParent());
                        MubWidgets.ToastHost.push("Renamed to " + candidate, SemanticColor.MR);
                    }
                    win.renamingPath = null;
                    ImGui.closeCurrentPopup();
                } catch (Exception e) {
                    MubWidgets.ToastHost.push("Rename failed: " + e.getMessage(), SemanticColor.DANGER);
                }
            }
            ImGui.sameLine();
            if (MubWidgets.termButton("CANCEL", SemanticColor.INK_MUTED)) {
                win.renamingPath = null;
                ImGui.closeCurrentPopup();
            }
            ImGui.endPopup();
        }
    }

    private void drawShortcutsModal(ExplorerWindowState win) {
        if (!win.showShortcutsPopup) return;
        ImGui.openPopup("Liskov Shortcuts###LiskovKeys");
        if (ImGui.beginPopupModal("Liskov Shortcuts###LiskovKeys", ImGuiWindowFlags.AlwaysAutoResize)) {
            MubWidgets.sectionHeader("GLOBAL & NAVIGATION");
            MubTheme.textColored(MubTheme.FG, "F8 (rebindable)   Toggle Liskov Explorer");
            MubTheme.textColored(MubTheme.FG, "Ctrl+P            Open Command Palette");
            MubTheme.textColored(MubTheme.FG, "Alt+Left / Right  Back / Forward history");
            MubTheme.textColored(MubTheme.FG, "Up / Down         Move selection (Shift+Up/Down extends)");
            MubTheme.textColored(MubTheme.FG, "Enter / DblClick  Open folder");
            MubTheme.textColored(MubTheme.FG, "Backspace / Left  Go to parent folder");
            ImGui.spacing();
            MubWidgets.sectionHeader("FILES & WINDOWS");
            MubTheme.textColored(MubTheme.FG, "Click / Ctrl+Clk  Select single / toggle multi-select");
            MubTheme.textColored(MubTheme.FG, "Shift+Click       Range select from anchor");
            MubTheme.textColored(MubTheme.FG, "Ctrl+A            Select all in active folder");
            MubTheme.textColored(MubTheme.FG, "Ctrl+C / X / V    Copy / Cut / Paste selected items");
            MubTheme.textColored(MubTheme.FG, "F2 / Del          Rename / Move selected to .trash/");
            MubTheme.textColored(MubTheme.FG, "Ctrl+N / Ctrl+W   New Explorer window / Close window");
            MubTheme.textColored(MubTheme.FG, "Ctrl+Shift+N      Focus New Folder box");
            MubTheme.textColored(MubTheme.FG, "Ctrl+F / F5       Focus Filter / Force Reload");
            MubTheme.textColored(MubTheme.FG, "Ctrl+1 / 2 / 3    Columns / List / Grid view");
            ImGui.spacing();
            if (MubWidgets.termButton("CLOSE (Esc)", SemanticColor.FOCUS)) {
                win.showShortcutsPopup = false;
                ImGui.closeCurrentPopup();
            }
            ImGui.endPopup();
        }
    }

    private static boolean isSelected(ExplorerWindowState win, Path entry) {
        return entry.equals(win.selectedPath) || win.multiSelection.contains(entry);
    }

    private void applySelectionClick(
            ExplorerWindowState win, DriveMount drive, DirectoryCache.CachedEntry ce, List<Path> ordered
    ) {
        Path entry = ce.path();
        ImGuiIO io = ImGui.getIO();
        boolean shift = io.getKeyShift();
        boolean ctrl = io.getKeyCtrl() || io.getKeySuper();
        if (shift && win.selectionAnchor != null && ordered != null) {
            int a = ordered.indexOf(win.selectionAnchor);
            int b = ordered.indexOf(entry);
            if (a >= 0 && b >= 0) {
                int lo = Math.min(a, b);
                int hi = Math.max(a, b);
                if (!ctrl) win.multiSelection.clear();
                for (int i = lo; i <= hi; i++) win.multiSelection.add(ordered.get(i));
                win.selectedPath = entry;
            } else {
                win.multiSelection.clear();
                win.multiSelection.add(entry);
                win.selectionAnchor = entry;
                win.selectedPath = entry;
            }
        } else if (ctrl) {
            if (!win.multiSelection.add(entry)) {
                win.multiSelection.remove(entry);
            }
            win.selectionAnchor = entry;
            win.selectedPath = win.multiSelection.contains(entry)
                    ? entry
                    : (win.multiSelection.isEmpty() ? null : win.multiSelection.iterator().next());
        } else {
            win.multiSelection.clear();
            win.multiSelection.add(entry);
            win.selectionAnchor = entry;
            win.selectedPath = entry;
        }
        if (!ce.isDir() && win.selectedPath != null && win.selectedPath.equals(entry) && !shift && !ctrl) {
            onFileClicked(drive, ce);
        }
    }

    private void stepSelection(ExplorerWindowState win, DriveMount drive, int delta, boolean shift) {
        List<Path> list = win.activeEntries;
        if (list == null || list.isEmpty()) return;
        int cur = win.selectedPath != null ? list.indexOf(win.selectedPath) : -1;
        int next = cur < 0 ? (delta > 0 ? 0 : list.size() - 1) : Math.max(0, Math.min(list.size() - 1, cur + delta));
        Path target = list.get(next);
        if (shift && win.selectionAnchor != null) {
            int anchor = list.indexOf(win.selectionAnchor);
            if (anchor >= 0) {
                win.multiSelection.clear();
                for (int i = Math.min(anchor, next); i <= Math.max(anchor, next); i++) {
                    win.multiSelection.add(list.get(i));
                }
                win.selectedPath = target;
                return;
            }
        }
        win.multiSelection.clear();
        win.multiSelection.add(target);
        win.selectionAnchor = target;
        win.selectedPath = target;
        if (!Files.isDirectory(target)) {
            String rel = safeRel(drive, target);
            LiskovFileType ft = LiskovFs.get().fileTypes().detect(target);
            favorites.recordOpened(drive.driveId(), rel, target.getFileName().toString(), ft.id());
            favoritesDirty = true;
        }
    }

    private void enterDirectory(ExplorerWindowState win, Path dir) {
        win.pushBack();
        if (!win.columnDirs.contains(dir)) {
            win.columnDirs.add(dir);
        }
        win.selectedPath = null;
        win.multiSelection.clear();
        win.selectionAnchor = null;
    }

    private void navigateUp(ExplorerWindowState win) {
        if (!win.columnDirs.isEmpty()) {
            win.pushBack();
            Path removed = win.columnDirs.remove(win.columnDirs.size() - 1);
            win.selectedPath = removed;
            win.multiSelection.clear();
            win.multiSelection.add(removed);
            win.selectionAnchor = removed;
        }
    }

    private void navigateBack(ExplorerWindowState win) {
        if (win.backStack.isEmpty()) return;
        win.forwardStack.addLast(win.snapshotNav());
        win.applyNav(win.backStack.removeLast());
        persistWindowPrefs(win);
    }

    private void navigateForward(ExplorerWindowState win) {
        if (win.forwardStack.isEmpty()) return;
        win.backStack.addLast(win.snapshotNav());
        win.applyNav(win.forwardStack.removeLast());
        persistWindowPrefs(win);
    }

    private void navigateToRawPath(ExplorerWindowState win, LiskovFs fs, String raw) {
        if (raw == null || raw.isBlank()) return;
        try {
            Path target = Path.of(raw.trim()).toAbsolutePath().normalize();
            if (!Files.exists(target)) {
                MubWidgets.ToastHost.push("Path does not exist: " + target, SemanticColor.WARN);
                return;
            }
            for (DriveMount d : fs.drives().allDrives()) {
                if (target.startsWith(d.rootDir())) {
                    String rel = d.rootDir().equals(target) ? "" : d.rootDir().relativize(target).toString().replace('\\', '/');
                    jumpTo(d.driveId(), rel);
                    return;
                }
            }
            MubWidgets.ToastHost.push("Path is outside Liskov drives", SemanticColor.WARN);
        } catch (Exception e) {
            MubWidgets.ToastHost.push("Invalid path: " + e.getMessage(), SemanticColor.DANGER);
        }
    }

    private void setViewMode(ExplorerWindowState win, ExplorerWindowState.ViewMode mode) {
        win.viewMode = mode;
        persistWindowPrefs(win);
    }

    private static void persistWindowPrefs(ExplorerWindowState win) {
        MubTheme.UiConfig cfg = MubTheme.config();
        cfg.defaultViewMode = win.viewMode.id;
        cfg.sortColumn = win.sortColumn.id;
        cfg.sortAscending = win.sortAscending;
        cfg.lastDriveId = win.driveId;
        cfg.lastNamespaceId = win.namespaceId;
        MubTheme.saveToDisk();
    }

    private void forceReload() {
        dirCache.invalidateAll();
        if (watcher != null) {
            watcher.reloadNow();
        }
        MubWidgets.ToastHost.push("ReloadWatcher scan complete", SemanticColor.MR);
    }

    private void closeWindow(int windowId) {
        if (windowId == 1 && windows.size() == 1) {
            setOpen(false);
            return;
        }
        windows.removeIf(w -> w.windowId == windowId);
        if (windows.isEmpty()) {
            setOpen(false);
        } else {
            activeWindowId = windows.get(0).windowId;
        }
    }

    private void copySelection(ExplorerWindowState win, DriveMount drive, boolean cut) {
        List<Path> sel = new ArrayList<>(win.multiSelection);
        if (sel.isEmpty() && win.selectedPath != null) sel.add(win.selectedPath);
        if (sel.isEmpty()) return;
        clipDriveId = drive.driveId();
        clipRelPaths.clear();
        for (Path p : sel) {
            String rel = safeRel(drive, p);
            if (!rel.isEmpty()) clipRelPaths.add(rel);
        }
        clipCut = cut;
        MubWidgets.ToastHost.push((cut ? "Cut " : "Copied ") + clipRelPaths.size() + " item(s)", SemanticColor.PLAYER);
    }

    private void pasteClipboard(ExplorerWindowState win, DriveMount dstDrive) {
        Path activeRoot = resolveActiveRoot(LiskovFs.get(), dstDrive, win);
        Path targetDir = currentDirectory(win, activeRoot);
        pasteIntoDir(dstDrive, targetDir);
    }

    private void pasteIntoDir(DriveMount dstDrive, Path targetDir) {
        if (clipRelPaths.isEmpty() || clipDriveId == null || dstDrive.isOffline()) return;
        DriveMount srcDrive = LiskovFs.get().drives().get(clipDriveId);
        if (srcDrive == null) return;
        String dstFolderRel = safeRel(dstDrive, targetDir);
        boolean sameDrive = srcDrive.driveId().equals(dstDrive.driveId());
        boolean srcReadOnly = srcDrive.isOffline();
        int ok = 0;
        int failed = 0;
        String lastErr = null;
        for (String srcRel : List.copyOf(clipRelPaths)) {
            try {
                Path src = LiskovPaths.resolveInside(srcDrive.rootDir(), srcRel);
                if (Files.isDirectory(src) && LiskovPaths.isSameOrDescendant(targetDir, src)) {
                    throw new IllegalArgumentException("Cannot paste folder '" + src.getFileName() + "' into itself.");
                }
                if (clipCut && sameDrive) {
                    LiskovFs.get().drives().transfer(srcDrive, srcRel, dstDrive, dstFolderRel);
                } else {
                    Path dstDir = dstFolderRel.isEmpty() ? dstDrive.rootDir() : LiskovPaths.resolveInside(dstDrive.rootDir(), dstFolderRel);
                    Files.createDirectories(dstDir);
                    String unique = LiskovPaths.uniqueName(src.getFileName().toString(), n -> Files.exists(dstDir.resolve(n)));
                    Path dst = dstDir.resolve(unique);
                    if (Files.isDirectory(src)) LiskovPaths.copyDirectoryOverwrite(src, dst);
                    else Files.copy(src, dst);
                    if (!dstDrive.isLocal() && !dstDrive.isOffline()) {
                        String dstRel = safeRel(dstDrive, dst);
                        String ftId = LiskovFs.get().fileTypes().detect(dst).id();
                        LiskovSyncClient.get().publishPath(dstFolderRel, dst, dstRel, ftId,
                                playerUuid(), playerName(), "Pasted onto server drive", false);
                    }
                    // Real cross-drive Cut: only remove source after copy succeeds
                    if (clipCut && !srcReadOnly) {
                        trash.moveToTrash(src, LiskovFs.get().fileTypes().detect(src).id());
                        if (!srcDrive.isLocal()) {
                            LiskovSyncClient.get().requestDelete(null, VcsStore.repoIdFor(srcRel));
                        }
                    }
                }
                ok++;
            } catch (Exception e) {
                failed++;
                lastErr = e.getMessage();
            }
        }
        if (clipCut && srcReadOnly && ok > 0) {
            MubWidgets.ToastHost.push("Source drive is read-only: copied " + ok + " item(s) instead of moving", SemanticColor.WARN);
        } else if (failed > 0) {
            MubWidgets.ToastHost.push("Paste: " + ok + " ok, " + failed + " failed (" + lastErr + ")", SemanticColor.DANGER);
        } else if (ok > 0) {
            MubWidgets.ToastHost.push((clipCut ? "Moved " : "Pasted ") + ok + " item(s)", SemanticColor.MR);
        }
        if (clipCut && failed == 0) {
            clipRelPaths.clear();
            clipCut = false;
        }
        dirCache.invalidateAll();
    }

    private void trashSelection(ExplorerWindowState win, LiskovFs fs) {
        List<Path> sel = new ArrayList<>(win.multiSelection);
        if (sel.isEmpty() && win.selectedPath != null) sel.add(win.selectedPath);
        if (sel.isEmpty()) return;
        DriveMount drive = fs.drives().get(win.driveId);
        List<String> trashedIds = new ArrayList<>();
        int failed = 0;
        String lastErr = null;
        for (Path p : sel) {
            try {
                String rel = drive != null ? safeRel(drive, p) : "";
                TrashManager.TrashedItem ti = trash.moveToTrash(p, fs.fileTypes().detect(p).id());
                trashedIds.add(ti.id);
                if (drive != null && !drive.isLocal() && !drive.isOffline() && !rel.isEmpty()) {
                    LiskovSyncClient.get().requestDelete(null, VcsStore.repoIdFor(rel));
                }
            } catch (Exception e) {
                failed++;
                lastErr = e.getMessage();
            }
        }
        win.multiSelection.clear();
        win.selectedPath = null;
        win.selectionAnchor = null;
        dirCache.invalidateAll();
        if (failed > 0 && trashedIds.isEmpty()) {
            MubWidgets.ToastHost.push("Trash failed: " + lastErr, SemanticColor.DANGER);
        } else if (!trashedIds.isEmpty()) {
            String msg = "Moved " + trashedIds.size() + " item(s) to .trash/";
            if (failed > 0) msg += " (" + failed + " failed)";
            MubWidgets.ToastHost.push(msg, SemanticColor.DANGER, "UNDO", () -> {
                for (String id : trashedIds) {
                    try {
                        trash.restore(id);
                    } catch (Exception ignored) {
                    }
                }
                dirCache.invalidateAll();
                MubWidgets.ToastHost.push("Restored " + trashedIds.size() + " item(s)", SemanticColor.MR);
            });
        }
    }

    private void onFileClicked(DriveMount drive, DirectoryCache.CachedEntry ce) {
        String rel = ce.relPath();
        LiskovFileType ft = ce.fileType() != null ? ce.fileType() : FileTypeRegistryFallback.GENERIC;
        favorites.recordOpened(drive.driveId(), rel, ce.name(), ft.id());
        favoritesDirty = true;

        boolean needsDownload = ce.cloudOnly()
                || (!drive.isLocal() && !drive.isOffline() && drive.cacheStateOf(rel) == CacheState.CLOUD);
        if (!drive.isLocal() && !drive.isOffline() && needsDownload) {
            SyncWire.RepoEntry entry = ce.remoteEntry();
            if (entry == null) {
                String repoId = VcsStore.repoIdFor(rel);
                for (SyncWire.FolderSummary fsSum : LiskovSyncClient.get().foldersOf(drive.driveId())) {
                    for (SyncWire.RepoEntry e : fsSum.entries) {
                        if (repoId.equals(e.repoId)) {
                            entry = e;
                            break;
                        }
                    }
                }
            }
            if (entry != null) {
                LiskovSyncClient.get().requestDownload(entry, p -> dirCache.invalidateAll());
                MubWidgets.ToastHost.push("Downloading " + entry.relativePath + "...", SemanticColor.PLAYER);
            }
        }
    }

    private void acceptDropTarget(DriveMount dstDrive, String dstFolderRel) {
        if (ImGui.beginDragDropTarget()) {
            if (pendingDrag != null) {
                if (!dstDrive.isWritable()) {
                    ImGui.setTooltip("READ-ONLY (Offline Drive)");
                } else {
                    boolean sameDrive = dstDrive.driveId().equals(pendingDrag.driveId());
                    ImGui.setTooltip(sameDrive ? "MOVE to " + dstDrive.displayName() : "COPY to " + dstDrive.displayName());
                }
            }
            Object payload = ImGui.acceptDragDropPayload(DND_PAYLOAD);
            if (payload != null && pendingDrag != null) {
                DragPayload dp = pendingDrag;
                pendingDrag = null;
                DriveMount srcDrive = LiskovFs.get().drives().get(dp.driveId());
                if (srcDrive != null) {
                    int ok = 0;
                    LiskovDrives.TransferResult lastRes = null;
                    for (String rel : dp.relativePaths()) {
                        try {
                            lastRes = LiskovFs.get().drives().transfer(srcDrive, rel, dstDrive, dstFolderRel);
                            if (!dstDrive.isLocal() && !dstDrive.isOffline()) {
                                String dstRel = safeRel(dstDrive, lastRes.destination());
                                String ftId = LiskovFs.get().fileTypes().detect(lastRes.destination()).id();
                                LiskovSyncClient.get().publishPath(dstFolderRel, lastRes.destination(), dstRel, ftId,
                                        playerUuid(), playerName(), "Uploaded via drag & drop", false);
                            }
                            ok++;
                        } catch (Exception e) {
                            MubWidgets.ToastHost.push(e.getMessage(), SemanticColor.WARN);
                        }
                    }
                    dirCache.invalidateAll();
                    if (ok == 1 && lastRes != null) {
                        MubWidgets.ToastHost.push(
                                (lastRes.kind() == LiskovDrives.TransferKind.COPIED ? "COPIED " : "MOVED ")
                                        + lastRes.destination().getFileName(),
                                lastRes.kind() == LiskovDrives.TransferKind.COPIED ? SemanticColor.PLAYER : SemanticColor.MR);
                    } else if (ok > 1 && lastRes != null) {
                        MubWidgets.ToastHost.push(
                                (lastRes.kind() == LiskovDrives.TransferKind.COPIED ? "COPIED " : "MOVED ") + ok + " items",
                                lastRes.kind() == LiskovDrives.TransferKind.COPIED ? SemanticColor.PLAYER : SemanticColor.MR);
                    }
                }
            }
            ImGui.endDragDropTarget();
        }
    }

    private void flushFavoritesIfDirty(boolean force) {
        if (!favoritesDirty || favorites == null) return;
        long now = System.currentTimeMillis();
        if (!force && (now - lastFavoritesFlushMs) < FAVORITES_FLUSH_INTERVAL_MS) return;
        favoritesDirty = false;
        lastFavoritesFlushMs = now;
        try {
            favorites.save(LiskovFs.get().favoritesFile());
        } catch (Exception ignored) {
        }
    }

    private static boolean isRecursiveActive(ExplorerWindowState win) {
        return win.recursiveSearch && !win.search.get().trim().isEmpty();
    }

    private static Path resolveActiveRoot(LiskovFs fs, DriveMount drive, ExplorerWindowState win) {
        if (drive.isLocal()) {
            LiskovNamespace ns = fs.namespace(win.namespaceId);
            return ns != null ? ns.rootDir() : fs.schematicsDir();
        }
        return drive.rootDir();
    }

    private static Path currentDirectory(ExplorerWindowState win, Path activeRoot) {
        for (int i = win.columnDirs.size() - 1; i >= 0; i--) {
            Path p = win.columnDirs.get(i);
            if (p.startsWith(activeRoot)) return p;
        }
        return activeRoot;
    }

    private static String safeRel(DriveMount drive, Path p) {
        try {
            Path root = drive.rootDir();
            Path norm = p.toAbsolutePath().normalize();
            if (norm.equals(root)) return "";
            return root.relativize(norm).toString().replace('\\', '/');
        } catch (Exception e) {
            return "";
        }
    }

    static String formatSize(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static String clipText(String s, float maxWidth) {
        if (s == null || s.isEmpty()) return "";
        if (ImGui.calcTextSize(s).x <= maxWidth) return s;
        for (int len = s.length() - 1; len > 1; len--) {
            String cand = s.substring(0, len) + "...";
            if (ImGui.calcTextSize(cand).x <= maxWidth) return cand;
        }
        return "...";
    }

    private static String playerUuid() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.player != null ? mc.player.getUUID().toString() : "local";
    }

    private static String playerName() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.player != null ? mc.player.getGameProfile().name() : "Player";
    }

    private static final class FileTypeRegistryFallback {
        static final LiskovFileType GENERIC = dev.liskov.core.FileTypeRegistry.GENERIC;
    }
}
