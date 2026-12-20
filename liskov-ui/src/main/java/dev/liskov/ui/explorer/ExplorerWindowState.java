package dev.liskov.ui.explorer;

import dev.liskov.core.LiskovDrives;
import imgui.type.ImString;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Independent state for one Liskov Explorer window, enabling multiple open windows, Shift/Ctrl multi-select,
 * keyboard navigation, sort/history state, and cross-window drag-and-drop.
 */
public final class ExplorerWindowState {
    public enum ViewMode {
        COLUMNS("columns"),
        LIST("list"),
        GRID("grid");

        public final String id;

        ViewMode(String id) {
            this.id = id;
        }

        public static ViewMode fromId(String s) {
            if (s == null) return COLUMNS;
            return switch (s.trim().toLowerCase(Locale.ROOT)) {
                case "list" -> LIST;
                case "grid" -> GRID;
                default -> COLUMNS;
            };
        }
    }

    public enum SortColumn {
        NAME("name"),
        TYPE("type"),
        SIZE("size"),
        MODIFIED("modified");

        public final String id;

        SortColumn(String id) {
            this.id = id;
        }

        public static SortColumn fromId(String s) {
            if (s == null) return NAME;
            return switch (s.trim().toLowerCase(Locale.ROOT)) {
                case "type" -> TYPE;
                case "size" -> SIZE;
                case "modified" -> MODIFIED;
                default -> NAME;
            };
        }
    }

    public record NavEntry(String driveId, String namespaceId, List<Path> columnDirs, boolean viewingTrash) {}

    public final int windowId;
    public String driveId = LiskovDrives.LOCAL_DRIVE_ID;
    public String namespaceId = "schematics";
    public boolean viewingTrash = false;
    public final List<Path> columnDirs = new ArrayList<>();
    public Path selectedPath;
    public Path selectionAnchor;
    public final Set<Path> multiSelection = new LinkedHashSet<>();
    public Path activeDir;
    public List<Path> activeEntries = new ArrayList<>();
    public ViewMode viewMode = ViewMode.COLUMNS;
    public SortColumn sortColumn = SortColumn.NAME;
    public boolean sortAscending = true;
    public final ImString search = new ImString(128);
    public boolean recursiveSearch = false;
    public String filterFileTypeId = null;

    public boolean editingPathBar = false;
    public boolean focusPathBarNextFrame = false;
    public final ImString pathBarBuf = new ImString(512);
    public final ImString newFolderName = new ImString(64);

    public boolean focusSearchNextFrame = false;
    public boolean focusNewFolderNextFrame = false;
    public Path renamingPath = null;
    public boolean focusRenameNextFrame = false;
    public boolean renameSelectStemPending = false;
    public final ImString renameBuf = new ImString(128);
    public boolean showShortcutsPopup = false;
    public boolean showRecentSection = true;
    public boolean confirmEmptyTrash = false;

    public final Deque<NavEntry> backStack = new ArrayDeque<>();
    public final Deque<NavEntry> forwardStack = new ArrayDeque<>();

    public ExplorerWindowState(int windowId) {
        this.windowId = windowId;
    }

    public NavEntry snapshotNav() {
        return new NavEntry(driveId, namespaceId, List.copyOf(columnDirs), viewingTrash);
    }

    public void pushBack() {
        NavEntry cur = snapshotNav();
        if (!cur.equals(backStack.peekLast())) {
            backStack.addLast(cur);
            while (backStack.size() > 32) backStack.removeFirst();
        }
        forwardStack.clear();
    }

    public void applyNav(NavEntry e) {
        if (e == null) return;
        this.driveId = e.driveId();
        this.namespaceId = e.namespaceId();
        this.viewingTrash = e.viewingTrash();
        this.columnDirs.clear();
        this.columnDirs.addAll(e.columnDirs());
        this.selectedPath = null;
        this.multiSelection.clear();
        this.selectionAnchor = null;
    }
}
