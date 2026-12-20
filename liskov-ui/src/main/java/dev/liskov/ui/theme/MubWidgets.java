package dev.liskov.ui.theme;

import dev.liskov.core.LiskovFileType;
import dev.liskov.core.SemanticColor;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.ImVec2;
import imgui.flag.ImDrawFlags;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiHoveredFlags;
import imgui.flag.ImGuiKey;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImString;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * Shared ModsUndBots terminal UI primitives (0px sharp geometry, 1px borders, 2-letter file monograms,
 * vector icons safe in ASCII fonts, tooltips, pixel segment bars, dot-grid backdrop, ToastHost, and CommandPalette).
 */
public final class MubWidgets {
    private MubWidgets() {}

    // ------------------------------------------------------------------ Dot-Grid Backdrop

    public static void paintDotGridBackdrop(ImDrawList dl, float x0, float y0, float w, float h, float scale) {
        dl.addRectFilled(x0, y0, x0 + w, y0 + h, MubTheme.u32(MubTheme.BG));
        float step = Math.max(8f, 16f * scale);
        int dotCol = MubTheme.u32(MubTheme.DOT, 0.08f);
        for (float y = y0; y < y0 + h; y += step) {
            for (float x = x0; x < x0 + w; x += step) {
                dl.addRectFilled(x, y, x + 1.5f, y + 1.5f, dotCol);
            }
        }
    }

    // ------------------------------------------------------------------ Tooltips & Vector Icons

    public static void tooltip(String text) {
        if (text == null || text.isEmpty() || !ImGui.isItemHovered(ImGuiHoveredFlags.DelayShort)) return;
        ImGui.beginTooltip();
        ImGui.pushTextWrapPos(340f);
        MubTheme.textColored(MubTheme.FG, text);
        ImGui.popTextWrapPos();
        ImGui.endTooltip();
    }

    public static void tooltip(String title, String detail) {
        if (!ImGui.isItemHovered(ImGuiHoveredFlags.DelayShort)) return;
        ImGui.beginTooltip();
        ImGui.pushTextWrapPos(360f);
        if (title != null && !title.isEmpty()) MubTheme.textColored(MubTheme.ACCENT, title);
        if (detail != null && !detail.isEmpty()) MubTheme.textColored(MubTheme.DIM, detail);
        ImGui.popTextWrapPos();
        ImGui.endTooltip();
    }

    public static void folderIcon(int rgb, float size) {
        float px = ImGui.getCursorScreenPosX();
        float py = ImGui.getCursorScreenPosY();
        float h = Math.max(14f, size);
        LiskovIcons.draw(ImGui.getWindowDrawList(), LiskovIcons.FOLDER, "[D]", px + size * 0.5f, py + h * 0.5f + 1f, size, MubTheme.u32(rgb));
        ImGui.dummy(size, h + 2f);
    }

    /** Folder glyph (Tabler Icons) fitted into the given box; {@code fillCol} is unused and kept for call-site compatibility. */
    public static void drawFolderIconAt(ImDrawList dl, float x, float y, float w, float h, int fillCol, int strokeCol) {
        LiskovIcons.draw(dl, LiskovIcons.FOLDER, "[D]", x + w * 0.5f, y + h * 0.5f, Math.max(w, h) * 1.05f, strokeCol);
    }

    public static void drawStarAt(ImDrawList dl, float cx, float cy, float outerR, boolean filled, int col) {
        LiskovIcons.draw(dl, filled ? LiskovIcons.STAR_FILLED : LiskovIcons.STAR, filled ? "*" : "-", cx, cy, outerR * 2.4f, col);
    }

    public static boolean starButton(String id, boolean filled, SemanticColor activeTone) {
        SemanticColor tone = filled ? activeTone : SemanticColor.INK_MUTED;
        boolean clicked = termButton("   ##" + id, tone, 24f, 20f);
        float x0 = ImGui.getItemRectMinX();
        float y0 = ImGui.getItemRectMinY();
        float x1 = ImGui.getItemRectMaxX();
        float y1 = ImGui.getItemRectMaxY();
        int col = MubTheme.u32(filled ? MubTheme.colorFor(activeTone) : MubTheme.DIM);
        drawStarAt(ImGui.getWindowDrawList(), (x0 + x1) * 0.5f, (y0 + y1) * 0.5f, 6f, filled, col);
        return clicked;
    }

    public static void drawChevronRightAt(ImDrawList dl, float cx, float cy, float halfSize, int col) {
        LiskovIcons.draw(dl, LiskovIcons.CHEVRON_RIGHT, ">", cx, cy, halfSize * 3.6f, col);
    }

    // ------------------------------------------------------------------ Sharp Primitives

    public static void sectionHeader(String title) {
        MubTheme.push(MubTheme.small());
        MubTheme.textColored(MubTheme.GUTTER, "-- " + title.toUpperCase(Locale.ROOT));
        ImGui.popFont();
    }

    public static boolean termButton(String label, SemanticColor tone, float width, float height) {
        int col = MubTheme.colorFor(tone);
        boolean subtle = tone == SemanticColor.INK_MUTED;
        boolean cta = tone == SemanticColor.CTA;
        int bg = cta ? MubTheme.CTA_BG : (subtle ? 0x00000000 : MubTheme.u32(col, 0.14f));
        int hoverBg = cta ? MubTheme.CTA_BG : (subtle ? MubTheme.u32(MubTheme.SURFACE) : MubTheme.u32(col, 0.92f));
        int fg = cta ? MubTheme.CTA_FG : (subtle ? MubTheme.DIM : col);

        ImGui.pushStyleColor(ImGuiCol.Button, bg == 0 ? 0 : (cta ? MubTheme.u32(bg) : bg));
        ImGui.pushStyleColor(ImGuiCol.ButtonHovered, cta ? MubTheme.u32(hoverBg, 0.88f) : hoverBg);
        ImGui.pushStyleColor(ImGuiCol.ButtonActive, cta ? MubTheme.u32(hoverBg, 0.78f) : hoverBg);
        ImGui.pushStyleColor(ImGuiCol.Border, MubTheme.u32(subtle ? MubTheme.LINE : col));
        ImGui.pushStyleColor(ImGuiCol.Text, MubTheme.u32(fg));
        boolean clicked = ImGui.button(label, width, height);
        ImGui.popStyleColor(5);
        return clicked;
    }

    public static boolean termButton(String label, SemanticColor tone) {
        return termButton(label, tone, 0f, 0f);
    }

    public static boolean termToggle(String id, String label, boolean current, SemanticColor tone) {
        String text = (current ? "[x] " : "[ ] ") + label + "##" + id;
        return termButton(text, current ? tone : SemanticColor.INK_MUTED);
    }

    public static void termBadge(String text, SemanticColor tone) {
        int col = MubTheme.colorFor(tone);
        MubTheme.push(MubTheme.monoS());
        ImVec2 sz = ImGui.calcTextSize(text);
        float px = ImGui.getCursorScreenPosX();
        float py = ImGui.getCursorScreenPosY();
        float w = sz.x + 10f;
        float h = Math.max(17f, sz.y + 4f);
        ImDrawList dl = ImGui.getWindowDrawList();
        dl.addRectFilled(px, py, px + w, py + h, MubTheme.u32(col, 0.14f));
        dl.addRect(px, py, px + w, py + h, MubTheme.u32(col));
        dl.addText(px + 5f, py + 2f, MubTheme.u32(col), text);
        ImGui.dummy(w, h);
        ImGui.popFont();
    }

    /** Adobe-style crisp 2-letter square file-type monogram badge ({@code Lm}, {@code Vp}, {@code La}, {@code Mp}, {@code Ms}, {@code Mc}, {@code Hm}). */
    public static void fileTypeBadge(LiskovFileType ft, boolean large) {
        int col = MubTheme.colorFor(ft.colorRole());
        float w = large ? 28f : 22f;
        float h = large ? 26f : 19f;
        MubTheme.push(large ? MubTheme.uiBold() : MubTheme.monoS());
        float px = ImGui.getCursorScreenPosX();
        float py = ImGui.getCursorScreenPosY();
        ImDrawList dl = ImGui.getWindowDrawList();
        dl.addRectFilled(px, py, px + w, py + h, MubTheme.u32(col, 0.16f));
        dl.addRect(px, py, px + w, py + h, MubTheme.u32(col), 0f, 0, large ? 2f : 1.5f);
        ImVec2 ts = ImGui.calcTextSize(ft.monogram());
        dl.addText(px + (w - ts.x) * 0.5f, py + (h - ts.y) * 0.5f, MubTheme.u32(col), ft.monogram());
        ImGui.dummy(w, h);
        ImGui.popFont();
    }

    public static void pixelSegments(float fraction, int segments, SemanticColor fillRole, float width, float height) {
        float clamped = Math.max(0f, Math.min(1f, fraction));
        int filled = Math.round(clamped * segments);
        float px = ImGui.getCursorScreenPosX();
        float py = ImGui.getCursorScreenPosY();
        float gap = 2f;
        float cellW = Math.max(2f, (width - gap * (segments - 1)) / segments);
        ImDrawList dl = ImGui.getWindowDrawList();
        int fillCol = MubTheme.u32(MubTheme.colorFor(fillRole));
        int emptyCol = MubTheme.u32(MubTheme.LINE);
        for (int i = 0; i < segments; i++) {
            float cx = px + i * (cellW + gap);
            dl.addRectFilled(cx, py, cx + cellW, py + height, i < filled ? fillCol : emptyCol);
        }
        ImGui.dummy(width, height);
    }

    // ------------------------------------------------------------------ ToastHost

    public static final class ToastHost {
        private static final class Toast {
            final int id;
            final String msg;
            final SemanticColor role;
            final String actionLabel;
            final Runnable onAction;
            long expiresMs;

            Toast(int id, String msg, SemanticColor role, String actionLabel, Runnable onAction, long expiresMs) {
                this.id = id;
                this.msg = msg;
                this.role = role;
                this.actionLabel = actionLabel;
                this.onAction = onAction;
                this.expiresMs = expiresMs;
            }
        }

        private static final Deque<Toast> TOASTS = new ArrayDeque<>();
        private static int nextId = 1;

        private ToastHost() {}

        public static void push(String message, SemanticColor role) {
            push(message, role, null, null);
        }

        public static void push(String message, SemanticColor role, String actionLabel, Runnable onAction) {
            if (message == null || message.isBlank()) return;
            long duration = (actionLabel != null && onAction != null) ? 6000L : 3500L;
            synchronized (TOASTS) {
                TOASTS.addLast(new Toast(
                        nextId++,
                        message,
                        role == null ? SemanticColor.FOCUS : role,
                        actionLabel,
                        onAction,
                        System.currentTimeMillis() + duration));
                while (TOASTS.size() > 5) TOASTS.removeFirst();
            }
        }

        public static void drawOverlay() {
            long now = System.currentTimeMillis();
            List<Toast> active;
            synchronized (TOASTS) {
                TOASTS.removeIf(t -> t.expiresMs <= now);
                if (TOASTS.isEmpty()) return;
                active = List.copyOf(TOASTS);
            }
            var vp = ImGui.getMainViewport();
            float rightX = vp.getPosX() + vp.getSizeX() - 16f;
            float bottomY = vp.getPosY() + vp.getSizeY() - 16f;
            ImDrawList dl = ImGui.getForegroundDrawList();
            float mouseX = ImGui.getMousePosX();
            float mouseY = ImGui.getMousePosY();
            boolean clicked = ImGui.isMouseClicked(0);

            MubTheme.push(MubTheme.small());
            for (int i = active.size() - 1; i >= 0; i--) {
                Toast t = active.get(i);
                boolean hasAction = t.actionLabel != null && !t.actionLabel.isBlank() && t.onAction != null;
                ImVec2 sz = ImGui.calcTextSize(t.msg);
                ImVec2 actSz = hasAction ? ImGui.calcTextSize(t.actionLabel) : new ImVec2(0f, 0f);
                float actW = hasAction ? actSz.x + 14f : 0f;
                float bw = Math.min(520f, sz.x + 26f + (hasAction ? actW + 10f : 0f));
                float bh = hasAction ? 28f : 26f;
                float bx = rightX - bw;
                float by = bottomY - bh;

                boolean hovered = mouseX >= bx && mouseX <= bx + bw && mouseY >= by && mouseY <= by + bh;
                if (hovered) {
                    synchronized (TOASTS) {
                        t.expiresMs = Math.max(t.expiresMs, now + 450L);
                    }
                }

                int accent = MubTheme.u32(MubTheme.colorFor(t.role));
                dl.addRectFilled(bx, by, bx + bw, by + bh, MubTheme.u32(MubTheme.PANEL, 0.96f));
                dl.addRect(bx, by, bx + bw, by + bh, MubTheme.u32(hovered ? MubTheme.ACCENT : MubTheme.BORDER_HI));
                dl.addRectFilled(bx, by, bx + 3f, by + bh, accent);

                float textMaxX = hasAction ? (bx + bw - actW - 14f) : (bx + bw - 8f);
                dl.pushClipRect(bx + 8f, by, textMaxX, by + bh, true);
                dl.addText(bx + 10f, by + (bh - sz.y) * 0.5f, MubTheme.u32(MubTheme.FG), t.msg);
                dl.popClipRect();

                if (hasAction) {
                    float abx0 = bx + bw - actW - 6f;
                    float aby0 = by + 4f;
                    float abx1 = bx + bw - 6f;
                    float aby1 = by + bh - 4f;
                    boolean actHover = mouseX >= abx0 && mouseX <= abx1 && mouseY >= aby0 && mouseY <= aby1;
                    dl.addRectFilled(abx0, aby0, abx1, aby1, MubTheme.u32(actHover ? MubTheme.HOVER : MubTheme.BTN));
                    dl.addRect(abx0, aby0, abx1, aby1, accent);
                    dl.addText(abx0 + 7f, aby0 + (aby1 - aby0 - actSz.y) * 0.5f, accent, t.actionLabel);
                    if (actHover && clicked) {
                        synchronized (TOASTS) {
                            TOASTS.removeIf(item -> item.id == t.id);
                        }
                        try {
                            t.onAction.run();
                        } catch (Exception ignored) {
                        }
                    }
                }
                bottomY = by - 6f;
            }
            ImGui.popFont();
        }
    }

    // ------------------------------------------------------------------ Shared Command Palette (Ctrl+P)

    public static final class CommandPalette {
        public record Entry(String id, String label, String badge, SemanticColor role, Runnable action) {}

        private static final List<Entry> ENTRIES = new ArrayList<>();
        private static final ImString QUERY = new ImString(128);
        private static boolean open = false;
        private static boolean focusInput = false;
        private static int selectedIndex = 0;

        private CommandPalette() {}

        public static synchronized void register(Entry entry) {
            if (entry == null) return;
            ENTRIES.removeIf(e -> e.id.equals(entry.id));
            ENTRIES.add(entry);
        }

        public static boolean isOpen() { return open; }

        public static void toggle() {
            open = !open;
            if (open) {
                QUERY.set("");
                focusInput = true;
                selectedIndex = 0;
            } else {
                dev.liskov.ui.host.LiskovUiHost.regrabMouseIfFree();
            }
        }

        public static void close() {
            boolean wasOpen = open;
            open = false;
            if (wasOpen) {
                dev.liskov.ui.host.LiskovUiHost.regrabMouseIfFree();
            }
        }

        public static void draw() {
            if (!open) return;
            var vp = ImGui.getMainViewport();
            ImGui.setNextWindowPos(vp.getPosX() + (vp.getSizeX() - 520f) * 0.5f, vp.getPosY() + 72f);
            ImGui.setNextWindowSize(520f, 340f);
            int flags = ImGuiWindowFlags.NoTitleBar | ImGuiWindowFlags.NoResize | ImGuiWindowFlags.NoMove;
            if (ImGui.begin("##LiskovCmdPalette", flags)) {
                if (ImGui.isKeyPressed(ImGuiKey.Escape)) {
                    close();
                }
                MubTheme.textColored(MubTheme.ACCENT, ">");
                ImGui.sameLine();
                if (focusInput) {
                    ImGui.setKeyboardFocusHere();
                    focusInput = false;
                }
                ImGui.setNextItemWidth(-44f);
                ImGui.inputTextWithHint("##cmd_q", "Search Liskov / Mod commands... (Up/Down, Enter)", QUERY);
                ImGui.sameLine();
                if (termButton("ESC", SemanticColor.INK_MUTED)) close();
                ImGui.separator();

                String q = QUERY.get().trim().toLowerCase(Locale.ROOT);
                String[] terms = q.isEmpty() ? new String[0] : q.split("\\s+");
                List<Entry> snapshot;
                synchronized (CommandPalette.class) {
                    snapshot = List.copyOf(ENTRIES);
                }
                List<Entry> filtered = new ArrayList<>();
                for (Entry e : snapshot) {
                    String hay = (e.badge + " " + e.label).toLowerCase(Locale.ROOT);
                    boolean match = true;
                    for (String t : terms) {
                        if (!t.isEmpty() && !hay.contains(t)) {
                            match = false;
                            break;
                        }
                    }
                    if (match) filtered.add(e);
                }

                if (!filtered.isEmpty()) {
                    if (ImGui.isKeyPressed(ImGuiKey.DownArrow)) {
                        selectedIndex = (selectedIndex + 1) % filtered.size();
                    }
                    if (ImGui.isKeyPressed(ImGuiKey.UpArrow)) {
                        selectedIndex = (selectedIndex - 1 + filtered.size()) % filtered.size();
                    }
                    if (selectedIndex >= filtered.size()) selectedIndex = 0;
                } else {
                    selectedIndex = 0;
                }

                boolean enterPressed = ImGui.isKeyPressed(ImGuiKey.Enter) || ImGui.isKeyPressed(ImGuiKey.KeypadEnter);
                Entry chosen = null;

                if (ImGui.beginChild("##cmd_hits", 0f, 0f, false)) {
                    for (int i = 0; i < filtered.size(); i++) {
                        Entry e = filtered.get(i);
                        boolean sel = (i == selectedIndex);
                        termBadge(e.badge, e.role);
                        ImGui.sameLine();
                        if (ImGui.selectable(e.label + "##cmd_" + e.id, sel)) {
                            chosen = e;
                        }
                        if (sel && (ImGui.isKeyPressed(ImGuiKey.DownArrow) || ImGui.isKeyPressed(ImGuiKey.UpArrow))) {
                            ImGui.setScrollHereY();
                        }
                    }
                    if (filtered.isEmpty()) {
                        MubTheme.textColored(MubTheme.GUTTER, "No matching commands.");
                    }
                }
                ImGui.endChild();

                if (chosen == null && enterPressed && !filtered.isEmpty()) {
                    chosen = filtered.get(selectedIndex);
                }
                if (chosen != null) {
                    open = false;
                    if (chosen.action != null) chosen.action.run();
                    dev.liskov.ui.host.LiskovUiHost.regrabMouseIfFree();
                }
            }
            ImGui.end();
        }
    }
}
