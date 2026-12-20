package dev.liskov.ui.explorer;

import dev.liskov.core.DriveMount;
import dev.liskov.core.LiskovDrives;
import dev.liskov.core.LiskovFileType;
import dev.liskov.core.LiskovFs;
import dev.liskov.core.LiskovPaths;
import dev.liskov.core.LitematicReader;
import dev.liskov.core.SemanticColor;
import dev.liskov.core.sync.SyncWire;
import dev.liskov.net.LiskovSyncClient;
import dev.liskov.ui.preview.SchematicPreview3D;
import dev.liskov.ui.theme.MubTheme;
import dev.liskov.ui.theme.MubWidgets;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImString;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Shared File Picker modal API ({@link #openPicker}) for Vitruvius, Manhattan, and Heavymatica.
 * Supports switching between {@code LOCAL} and mounted Server Drives, including on-demand download
 * of {@code CLOUD} items before invoking the picker callback.
 */
public final class FilePickerModal {
    public record Request(String title, Set<String> allowedTypeIds, Path initialDir) {}

    private record PickerItem(String displayRel, Path localPath, SyncWire.RepoEntry remoteEntry, boolean cloudOnly, LiskovFileType fileType) {}

    private static Request activeRequest;
    private static Consumer<Path> callback;
    private static final ImString SEARCH = new ImString(128);
    private static String activeDriveId = LiskovDrives.LOCAL_DRIVE_ID;
    private static PickerItem selected;
    private static boolean focusSearch;
    private static final SchematicPreview3D PREVIEW = new SchematicPreview3D();

    private FilePickerModal() {}

    public static void openPicker(Request request, Consumer<Path> onPick) {
        activeRequest = request;
        callback = onPick;
        SEARCH.set("");
        activeDriveId = LiskovDrives.LOCAL_DRIVE_ID;
        selected = null;
        focusSearch = true;
    }

    public static boolean isOpen() {
        return activeRequest != null;
    }

    public static void close() {
        boolean wasOpen = activeRequest != null;
        activeRequest = null;
        callback = null;
        selected = null;
        if (wasOpen) {
            dev.liskov.ui.host.LiskovUiHost.regrabMouseIfFree();
        }
    }

    public static void draw() {
        if (activeRequest == null) return;
        var vp = ImGui.getMainViewport();
        ImGui.setNextWindowPos(vp.getPosX() + (vp.getSizeX() - 780f) * 0.5f, vp.getPosY() + (vp.getSizeY() - 500f) * 0.5f);
        ImGui.setNextWindowSize(780f, 500f);
        if (ImGui.begin(activeRequest.title() + "###LiskovPicker", ImGuiWindowFlags.NoCollapse)) {
            LiskovFs fs = LiskovFs.get();
            List<DriveMount> drives = fs.drives().allDrives();
            DriveMount activeDrive = fs.drives().get(activeDriveId);
            if (activeDrive == null) {
                activeDrive = fs.drives().local();
                activeDriveId = activeDrive.driveId();
            }

            // Drive switcher bar (LOCAL + Server Drives)
            if (drives.size() > 1) {
                for (int i = 0; i < drives.size(); i++) {
                    DriveMount d = drives.get(i);
                    if (i > 0) ImGui.sameLine();
                    boolean cur = d.driveId().equals(activeDriveId);
                    String label = d.isLocal()
                            ? "LOCAL"
                            : d.displayName() + (d.isOffline() ? " (OFFLINE)" : " (ONLINE)");
                    SemanticColor tone = cur
                            ? (d.isLocal() ? SemanticColor.PLAYER : (d.isOffline() ? SemanticColor.WARN : SemanticColor.BOT))
                            : SemanticColor.INK_MUTED;
                    if (MubWidgets.termButton(label + "##drv_" + d.driveId(), tone)) {
                        activeDriveId = d.driveId();
                        activeDrive = d;
                        selected = null;
                    }
                }
                ImGui.separator();
            }

            if (focusSearch) {
                ImGui.setKeyboardFocusHere();
                focusSearch = false;
            }
            ImGui.inputTextWithHint("##pick_q", "Filter files... (Up/Down, Enter to select, Esc to cancel)", SEARCH);
            ImGui.separator();

            String query = SEARCH.get().trim().toLowerCase();
            List<PickerItem> items = listMatching(activeDrive, fs, activeRequest.allowedTypeIds(), query);

            if (!items.isEmpty()) {
                int idx = selected == null ? -1 : indexOfItem(items, selected);
                if (ImGui.isKeyPressed(imgui.flag.ImGuiKey.DownArrow)) {
                    selectItem(items.get((idx + 1) % items.size()));
                } else if (ImGui.isKeyPressed(imgui.flag.ImGuiKey.UpArrow)) {
                    selectItem(items.get((idx <= 0 ? items.size() - 1 : idx - 1)));
                }
            }

            boolean confirm = false;
            float availH = ImGui.getContentRegionAvailY() - 36f;
            if (ImGui.beginChild("##pick_list", 440f, availH, true)) {
                for (PickerItem item : items) {
                    MubWidgets.fileTypeBadge(item.fileType(), false);
                    ImGui.sameLine();
                    if (item.cloudOnly()) {
                        MubWidgets.termBadge("CLOUD", SemanticColor.PLAYER);
                        ImGui.sameLine();
                    }
                    boolean isSel = selected != null && item.displayRel().equals(selected.displayRel());
                    if (ImGui.selectable(item.displayRel() + "##p_" + item.displayRel(), isSel)) {
                        selectItem(item);
                    }
                    if (ImGui.isItemHovered() && ImGui.isMouseDoubleClicked(0)) {
                        selectItem(item);
                        confirm = true;
                    }
                }
                if (items.isEmpty()) {
                    MubTheme.textColored(MubTheme.GUTTER, "No matching files on " + activeDrive.displayName() + ".");
                }
            }
            ImGui.endChild();
            ImGui.sameLine();
            if (ImGui.beginChild("##pick_prev", 0f, availH, true)) {
                MubWidgets.sectionHeader("PREVIEW");
                if (selected != null && selected.cloudOnly()) {
                    MubTheme.textColored(MubTheme.PLAYER, selected.displayRel());
                    MubTheme.textColored(MubTheme.DIM, activeDrive.isOffline()
                            ? "Cloud-only file on an offline server drive."
                            : "Cloud-only file. Selecting it will download it automatically.");
                } else if (selected != null && selected.localPath() != null && selected.localPath().toString().endsWith(".litematic")) {
                    PREVIEW.drawInspectorPreview(ImGui.getContentRegionAvailX());
                } else if (selected != null) {
                    MubTheme.textColored(MubTheme.DIM, selected.displayRel());
                } else {
                    MubTheme.textColored(MubTheme.GUTTER, "Select a file to preview.");
                }
            }
            ImGui.endChild();

            if (selected != null && (ImGui.isKeyPressed(imgui.flag.ImGuiKey.Enter) || ImGui.isKeyPressed(imgui.flag.ImGuiKey.KeypadEnter))) {
                confirm = true;
            }

            ImGui.separator();
            if (MubWidgets.termButton("CANCEL", SemanticColor.INK_MUTED)) {
                close();
            }
            ImGui.sameLine();
            boolean canSelect = selected != null && (!selected.cloudOnly() || !activeDrive.isOffline());
            if (canSelect && (MubWidgets.termButton(selected.cloudOnly() ? "DOWNLOAD & SELECT" : "SELECT FILE", SemanticColor.CTA) || confirm)) {
                PickerItem picked = selected;
                Consumer<Path> cb = callback;
                close();
                if (picked.cloudOnly() && picked.remoteEntry() != null) {
                    MubWidgets.ToastHost.push("Downloading " + picked.displayRel() + "...", SemanticColor.PLAYER);
                    LiskovSyncClient.get().requestDownload(picked.remoteEntry(), path -> {
                        if (cb != null && path != null) cb.accept(path);
                    });
                } else if (cb != null && picked.localPath() != null) {
                    cb.accept(picked.localPath());
                }
            }
        }
        ImGui.end();
    }

    private static int indexOfItem(List<PickerItem> items, PickerItem target) {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).displayRel().equals(target.displayRel())) return i;
        }
        return -1;
    }

    private static void selectItem(PickerItem item) {
        selected = item;
        if (!item.cloudOnly() && item.localPath() != null
                && item.fileType().previewKind() == LiskovFileType.PreviewKind.SCHEMATIC_3D
                && item.localPath().toString().endsWith(".litematic")) {
            try {
                PREVIEW.setSummary(item.localPath().toString(), LitematicReader.read(item.localPath()));
            } catch (Exception ignored) {
            }
        }
    }

    private static List<PickerItem> listMatching(DriveMount drive, LiskovFs fs, Set<String> allowedIds, String query) {
        Map<String, PickerItem> byRel = new LinkedHashMap<>();
        Path root = drive.isLocal()
                ? (activeRequest.initialDir() != null ? activeRequest.initialDir() : fs.schematicsDir())
                : drive.rootDir();

        if (Files.isDirectory(root)) {
            try (Stream<Path> walk = Files.walk(root, 6)) {
                for (Path p : walk.filter(Files::isRegularFile).sorted().toList()) {
                    LiskovFileType ft = fs.fileTypes().detect(p);
                    if (allowedIds != null && !allowedIds.isEmpty() && !allowedIds.contains(ft.id())) continue;
                    String rel = root.relativize(p).toString().replace('\\', '/');
                    if (!query.isEmpty() && !rel.toLowerCase().contains(query)) continue;
                    byRel.put(rel, new PickerItem(rel, p, null, false, ft));
                }
            } catch (Exception ignored) {
            }
        }

        if (!drive.isLocal()) {
            for (SyncWire.FolderSummary folder : LiskovSyncClient.get().foldersOf(drive.driveId())) {
                if (folder.entries == null) continue;
                for (SyncWire.RepoEntry entry : folder.entries) {
                    if (entry.relativePath == null) continue;
                    String rel = entry.relativePath.replace('\\', '/');
                    if (byRel.containsKey(rel)) continue;
                    Path mirror = LiskovPaths.resolveInside(drive.rootDir(), rel);
                    LiskovFileType ft = fs.fileTypes().detect(mirror);
                    if (allowedIds != null && !allowedIds.isEmpty() && !allowedIds.contains(ft.id())) continue;
                    if (!query.isEmpty() && !rel.toLowerCase().contains(query)) continue;
                    boolean cached = Files.isRegularFile(mirror);
                    byRel.put(rel, new PickerItem(rel, mirror, entry, !cached, ft));
                }
            }
        }
        return new ArrayList<>(byRel.values());
    }
}
