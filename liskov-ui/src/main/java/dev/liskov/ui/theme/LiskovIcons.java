package dev.liskov.ui.theme;

import imgui.ImDrawList;
import imgui.ImFont;
import imgui.ImGui;
import imgui.ImVec2;

/**
 * Tabler Icons (MIT, https://github.com/tabler/tabler-icons) glyph constants, merged into the ImGui font atlas by
 * {@link MubTheme#loadFonts}. Icons are plain text glyphs, so they take the current text colour and scale with the font.
 * If the icon font could not be loaded, {@link #g(String, String)} falls back to an ASCII label.
 */
public final class LiskovIcons {
    private LiskovIcons() {}

    // Outline font (TablerIcons.ttf)
    public static final String FOLDER = "";
    public static final String FOLDER_OPEN = "﫷";
    public static final String FOLDER_PLUS = "";
    public static final String STAR = "";
    public static final String CHEVRON_RIGHT = "";
    public static final String CHEVRON_DOWN = "";
    public static final String COLUMNS = "";
    public static final String LIST = "";
    public static final String GRID = "";
    public static final String TRASH = "";
    public static final String REFRESH = "";
    public static final String SEARCH = "";
    public static final String LOCK = "";
    public static final String LOCK_OPEN = "";
    public static final String GIT_BRANCH = "";
    public static final String SERVER = "";
    public static final String SETTINGS = "";
    public static final String KEYBOARD = "";
    public static final String PRINTER = "";
    public static final String COMMAND = "";
    public static final String CLOSE = "";
    public static final String FILE = "";
    public static final String CUBE = "流";
    public static final String HISTORY = "";
    public static final String ARROW_UP = "";
    public static final String HOME = "";
    // Filled font (TablerIconsFilled.ttf)
    public static final String STAR_FILLED = "";
    public static final String FOLDER_FILLED = "";

    /** Merge ranges covering every glyph above (used for both font files). */
    static final short[] RANGES = {(short) 0xEA00, (short) 0xEFFF, (short) 0xF600, (short) 0xFAFF, 0};

    private static boolean available;
    private static ImFont large;

    static void setAvailable(boolean ok, ImFont largeFont) {
        available = ok;
        large = largeFont;
    }

    public static boolean available() { return available; }

    /** The glyph if the icon font loaded, otherwise {@code fallback}. */
    public static String g(String glyph, String fallback) {
        return available ? glyph : fallback;
    }

    /** Glyph followed by a space and a label, e.g. {@code label(TRASH, "TRASH")}. Falls back to the plain label. */
    public static String label(String glyph, String text) {
        return available ? glyph + " " + text : text;
    }

    /** Draws a glyph centred on (cx, cy). Sizes above ~20px use the dedicated large icon font for crisp edges. */
    public static void draw(ImDrawList dl, String glyph, String fallback, float cx, float cy, float size, int col) {
        ImFont f = (size > 20f && large != null) ? large : ImGui.getFont();
        String s = available ? glyph : fallback;
        ImGui.pushFont(f);
        float base = ImGui.getFontSize();
        ImVec2 ts = ImGui.calcTextSize(s);
        float k = available ? size / base : 1f;
        ImGui.popFont();
        dl.addText(f, Math.round(available ? size : base), cx - ts.x * k * 0.5f, cy - ts.y * k * 0.5f, col, s);
    }
}
