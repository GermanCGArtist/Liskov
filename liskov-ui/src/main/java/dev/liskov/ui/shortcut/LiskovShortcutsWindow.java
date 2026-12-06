package dev.liskov.ui.shortcut;

import dev.liskov.core.SemanticColor;
import dev.liskov.core.ShortcutStore;
import dev.liskov.ui.explorer.LiskovExplorer;
import dev.liskov.ui.host.InputMap;
import dev.liskov.ui.host.LiskovUiHost;
import dev.liskov.ui.host.UiLayer;
import dev.liskov.ui.theme.MubTheme;
import dev.liskov.ui.theme.MubWidgets;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiTableColumnFlags;
import imgui.flag.ImGuiTableFlags;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImString;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Dedicated ModsUndBots terminal-styled ImGui window for inspecting and rebinding every shortcut
 * of Liskov and all installed Liskov-based mods (both combo {@link ShortcutRegistry.ShortcutSpec}s
 * and Minecraft {@code KeyMapping}s).
 */
public final class LiskovShortcutsWindow implements UiLayer {
    private static final LiskovShortcutsWindow INSTANCE = new LiskovShortcutsWindow();

    private boolean open = false;
    private String activeModFilter = ""; // empty = ALL
    private final ImString search = new ImString(64);
    private final ImBoolean conflictsOnly = new ImBoolean(false);

    private String capturingEntryId = null;
    private boolean capturingAllowMods = false;
    private boolean capturingIsVanilla = false;
    private ShortcutRegistry.EntryView capturingEntry = null;
    private Runnable onCloseCallback = null;

    private LiskovShortcutsWindow() {}

    public static LiskovShortcutsWindow get() {
        return INSTANCE;
    }

    public boolean isOpen() { return open; }

    public void open(String modFilter) {
        this.activeModFilter = modFilter == null ? "" : modFilter;
        this.capturingEntryId = null;
        this.onCloseCallback = null;
        this.open = true;
        LiskovUiHost.releaseMouseIfGrabbed();
    }

    public void openFromScreen(String modFilter, Runnable onClose) {
        this.activeModFilter = modFilter == null ? "" : modFilter;
        this.capturingEntryId = null;
        this.onCloseCallback = onClose;
        this.open = true;
        LiskovUiHost.releaseMouseIfGrabbed();
    }

    public void toggle() {
        if (open) close();
        else open("");
    }

    public void close() {
        if (!open) return;
        open = false;
        capturingEntryId = null;
        capturingEntry = null;
        Runnable cb = onCloseCallback;
        onCloseCallback = null;
        if (cb != null) {
            try { cb.run(); } catch (Throwable ignored) {}
        } else {
            LiskovUiHost.regrabMouseIfFree();
        }
    }

    public void detachScreenCallback() {
        this.onCloseCallback = null;
    }

    public boolean isCapturingKey() {
        return open && capturingEntryId != null;
    }

    /**
     * Called directly by {@link dev.liskov.ui.host.HostCore#onKey} before global shortcuts when capturing.
     */
    public boolean handleCaptureKey(int key, int scancode, int action, int mods) {
        if (!isCapturingKey()) return false;
        if (action != InputMap.GLFW_PRESS) return true;

        // Ignore lone modifier key presses so user can press Ctrl+Shift+P cleanly
        if (isModifierKey(key)) return true;

        if (key == 256 /* Esc */) {
            cancelCapture();
            return true;
        }
        if (key == 261 /* Delete */ || key == 259 /* Backspace */) {
            applyCaptured(ShortcutStore.KEY_UNBOUND, 0);
            return true;
        }
        if (key <= 0) return true;
        applyCaptured(key, capturingAllowMods ? ShortcutRegistry.normalizeMods(mods) : 0);
        return true;
    }

    private void applyCaptured(int glfwKey, int mods) {
        ShortcutRegistry reg = ShortcutRegistry.get();
        if (capturingIsVanilla && capturingEntry != null && capturingEntry.keyMapping() != null) {
            reg.setKeyMappingBinding(capturingEntry.keyMapping(), glfwKey);
        } else if (capturingEntryId != null) {
            reg.setBinding(capturingEntryId, glfwKey, mods);
        }
        cancelCapture();
    }

    private void cancelCapture() {
        capturingEntryId = null;
        capturingEntry = null;
        capturingAllowMods = false;
        capturingIsVanilla = false;
    }

    private static boolean isModifierKey(int glfwKey) {
        return glfwKey >= 340 && glfwKey <= 347;
    }

    @Override public String id() { return "liskov.shortcuts"; }
    @Override public int order() { return 115; }
    @Override public boolean visible() { return open; }
    @Override public boolean blocksMouseGrab() { return open; }
    @Override public boolean wantsKeyboard() { return open && (isCapturingKey() || LiskovUiHost.imguiWantsKeyboard()); }
    @Override public boolean wantsMouse() { return open; }

    @Override
    public boolean wantsKey(int key, int scancode, int action, int mods) {
        if (!open) return false;
        if (isCapturingKey()) return true;
        return key != 290 && key != 292 && key != 300;
    }

    @Override
    public void onKey(int key, int scancode, int action, int mods) {
        if (!open || action != InputMap.GLFW_PRESS) return;
        if (isCapturingKey()) {
            handleCaptureKey(key, scancode, action, mods);
            return;
        }
        if (key == 256 /* Esc */ && !LiskovUiHost.imguiWantsTextInput()) {
            close();
        }
    }

    @Override
    public void draw() {
        if (!open) return;

        var vp = ImGui.getMainViewport();
        float w = Math.min(860f * LiskovUiHost.scale(), vp.getSizeX() - 40f);
        float h = Math.min(600f * LiskovUiHost.scale(), vp.getSizeY() - 52f);
        ImGui.setNextWindowPos(vp.getPosX() + (vp.getSizeX() - w) * 0.5f, vp.getPosY() + (vp.getSizeY() - h) * 0.5f, ImGuiCond.FirstUseEver);
        ImGui.setNextWindowSize(w, h, ImGuiCond.FirstUseEver);

        ImBoolean pOpen = new ImBoolean(true);
        if (ImGui.begin("Liskov Shortcuts & Mod Config###LiskovShortcutsWin", pOpen, ImGuiWindowFlags.NoCollapse)) {
            drawHeaderBar();
            ImGui.separator();
            drawModTabs();
            ImGui.separator();
            drawFilterBar();
            ImGui.spacing();
            drawShortcutsTable();
        }
        ImGui.end();
        if (!pOpen.get()) {
            close();
        }
    }

    private void drawHeaderBar() {
        MubWidgets.termBadge("UNIFIED SHORTCUTS", SemanticColor.FOCUS);
        ImGui.sameLine();
        MubTheme.textColored(MubTheme.DIM, "Liskov + all installed Liskov-based mods");

        for (LiskovExplorer.ToolbarAction act : LiskovExplorer.toolbarActions()) {
            ImGui.sameLine();
            SemanticColor role = act.colorSupplier() != null ? act.colorSupplier().get() : SemanticColor.PLAYER;
            if (MubWidgets.termButton(act.label() + "##sc_" + act.id(), role != null ? role : SemanticColor.PLAYER)) {
                act.onClick().run();
            }
            if (act.tooltipTitle() != null) {
                MubWidgets.tooltip(act.tooltipTitle(), act.tooltipDescription() != null ? act.tooltipDescription() : "");
            }
        }
        ImGui.sameLine();
        if (MubWidgets.termButton("EXPLORER", SemanticColor.MR)) {
            LiskovExplorer.get().setOpen(true);
        }
        ImGui.sameLine();
        if (MubWidgets.termButton("THEME: " + MubTheme.preset().displayName, SemanticColor.META)) {
            MubTheme.cyclePreset();
        }
        ImGui.sameLine();
        if (MubWidgets.termButton("DONE (ESC)", SemanticColor.INK_MUTED)) {
            close();
        }
    }

    private void drawModTabs() {
        List<ShortcutRegistry.ModTab> tabs = ShortcutRegistry.get().modTabs();
        int totalCount = tabs.stream().mapToInt(ShortcutRegistry.ModTab::count).sum();

        boolean allSelected = activeModFilter == null || activeModFilter.isEmpty();
        if (MubWidgets.termButton("ALL (" + totalCount + ")##tab_all",
                allSelected ? SemanticColor.FOCUS : SemanticColor.INK_MUTED)) {
            activeModFilter = "";
            cancelCapture();
        }
        for (ShortcutRegistry.ModTab tab : tabs) {
            ImGui.sameLine();
            boolean sel = tab.modId().equals(activeModFilter);
            if (MubWidgets.termButton(tab.displayName() + " (" + tab.count() + ")##tab_" + tab.modId(),
                    sel ? SemanticColor.FOCUS : SemanticColor.INK_MUTED)) {
                activeModFilter = tab.modId();
                cancelCapture();
            }
        }
    }

    private void drawFilterBar() {
        ImGui.setNextItemWidth(260f * LiskovUiHost.scale());
        ImGui.inputTextWithHint("##sc_search", "Filter shortcuts or mod...", search);
        ImGui.sameLine();
        ImGui.checkbox("Conflicts Only##sc_conf", conflictsOnly);
        ImGui.sameLine();
        String scopeLabel = activeModFilter.isEmpty() ? "RESET ALL" : "RESET TAB";
        if (MubWidgets.termButton(scopeLabel + "##sc_reset_all", SemanticColor.DANGER)) {
            ShortcutRegistry.get().resetAll(activeModFilter);
            cancelCapture();
            MubWidgets.ToastHost.push("Reset shortcuts to defaults", SemanticColor.MR);
        }
        if (isCapturingKey()) {
            ImGui.sameLine();
            MubWidgets.termBadge("PRESS KEY" + (capturingAllowMods ? " / COMBO" : "") + " (ESC cancel, DEL unbind)", SemanticColor.WARN);
        }
    }

    private void drawShortcutsTable() {
        ShortcutRegistry reg = ShortcutRegistry.get();
        List<ShortcutRegistry.EntryView> allEntries = reg.collectEntries(null);
        Map<String, List<String>> conflicts = reg.findConflicts(allEntries);

        String q = search.get().trim().toLowerCase(Locale.ROOT);
        List<ShortcutRegistry.EntryView> filtered = allEntries.stream()
                .filter(e -> activeModFilter.isEmpty() || activeModFilter.equals(e.modId()))
                .filter(e -> !conflictsOnly.get() || conflicts.containsKey(e.id()))
                .filter(e -> q.isEmpty()
                        || e.label().toLowerCase(Locale.ROOT).contains(q)
                        || e.modName().toLowerCase(Locale.ROOT).contains(q)
                        || e.category().toLowerCase(Locale.ROOT).contains(q)
                        || e.id().toLowerCase(Locale.ROOT).contains(q))
                .toList();

        if (filtered.isEmpty()) {
            MubTheme.textColored(MubTheme.DIM, "No matching shortcuts found.");
            return;
        }

        int tableFlags = ImGuiTableFlags.BordersInnerH | ImGuiTableFlags.RowBg | ImGuiTableFlags.ScrollY | ImGuiTableFlags.SizingStretchProp;
        if (ImGui.beginTable("##ShortcutsTable", 5, tableFlags, -1f, -1f)) {
            ImGui.tableSetupScrollFreeze(0, 1);
            ImGui.tableSetupColumn("Mod", ImGuiTableColumnFlags.WidthFixed, 105f * LiskovUiHost.scale());
            ImGui.tableSetupColumn("Category", ImGuiTableColumnFlags.WidthFixed, 110f * LiskovUiHost.scale());
            ImGui.tableSetupColumn("Shortcut", ImGuiTableColumnFlags.WidthStretch);
            ImGui.tableSetupColumn("Binding", ImGuiTableColumnFlags.WidthFixed, 170f * LiskovUiHost.scale());
            ImGui.tableSetupColumn("Actions", ImGuiTableColumnFlags.WidthFixed, 95f * LiskovUiHost.scale());
            ImGui.tableHeadersRow();

            for (ShortcutRegistry.EntryView e : filtered) {
                ImGui.tableNextRow();
                ImGui.tableSetColumnIndex(0);
                MubWidgets.termBadge(e.modName(), "liskov".equals(e.modId()) ? SemanticColor.FOCUS : SemanticColor.PLAYER);

                ImGui.tableSetColumnIndex(1);
                MubTheme.textColored(MubTheme.DIM, e.category());

                ImGui.tableSetColumnIndex(2);
                MubTheme.textColored(MubTheme.FG, e.label());
                if (e.description() != null && !e.description().isBlank()) {
                    MubWidgets.tooltip(e.label(), e.description());
                }

                ImGui.tableSetColumnIndex(3);
                boolean capturingThis = e.id().equals(capturingEntryId);
                List<String> entryConflicts = conflicts.get(e.id());
                SemanticColor btnTone;
                String btnText;
                if (capturingThis) {
                    btnTone = SemanticColor.WARN;
                    btnText = "> Press keys... <##cap_" + e.id();
                } else {
                    btnText = ShortcutRegistry.formatBinding(e) + "##bind_" + e.id();
                    if (entryConflicts != null && !entryConflicts.isEmpty()) {
                        btnTone = SemanticColor.DANGER;
                    } else if (e.isUnbound()) {
                        btnTone = SemanticColor.INK_MUTED;
                    } else if (!e.isDefault()) {
                        btnTone = SemanticColor.PLAYER;
                    } else {
                        btnTone = SemanticColor.MR;
                    }
                }
                if (MubWidgets.termButton(btnText, btnTone, -1f, 0f)) {
                    capturingEntryId = e.id();
                    capturingEntry = e;
                    capturingAllowMods = e.allowModifiers();
                    capturingIsVanilla = e.isVanillaKeyMapping();
                }
                if (entryConflicts != null && !entryConflicts.isEmpty()) {
                    MubWidgets.tooltip("Shortcut Conflict!", "Also bound to:\n- " + String.join("\n- ", entryConflicts));
                }

                ImGui.tableSetColumnIndex(4);
                if (!e.isDefault()) {
                    if (MubWidgets.termButton("Reset##rst_" + e.id(), SemanticColor.INK_MUTED)) {
                        if (e.isVanillaKeyMapping() && e.keyMapping() != null) {
                            reg.resetKeyMapping(e.keyMapping());
                        } else {
                            reg.resetBinding(e.id());
                        }
                        if (capturingThis) cancelCapture();
                    }
                } else {
                    MubTheme.textColored(MubTheme.GUTTER, "default");
                }
            }
            ImGui.endTable();
        }
    }
}
