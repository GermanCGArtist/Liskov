package dev.liskov.ui.compat;

import dev.liskov.ui.shortcut.LiskovShortcutsWindow;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Lightweight Minecraft {@link Screen} bridge opened from Mod Menu, hosting Liskov's ImGui
 * Shortcuts & Configuration window above a dark backdrop and returning cleanly to {@code parent}.
 */
public final class LiskovModMenuScreen extends Screen {
    private final Screen parent;
    private final String initialModFilter;

    public LiskovModMenuScreen(Screen parent, String initialModFilter) {
        super(Component.literal("Liskov Shortcuts & Settings"));
        this.parent = parent;
        this.initialModFilter = initialModFilter;
    }

    @Override
    protected void init() {
        LiskovShortcutsWindow.get().openFromScreen(initialModFilter, () -> {
            if (minecraft != null && minecraft.gui != null && minecraft.gui.screen() == this) {
                minecraft.gui.setScreen(parent);
            }
        });
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(0, 0, this.width, this.height, 0xCC0C0E14);
        if (!LiskovShortcutsWindow.get().isOpen()) {
            graphics.centeredText(this.font, "Liskov Shortcuts — Press ESC to return", this.width / 2, this.height / 2, 0xFFEDF1F8);
        }
    }

    @Override
    public void onClose() {
        LiskovShortcutsWindow win = LiskovShortcutsWindow.get();
        if (win.isCapturingKey()) return;
        win.detachScreenCallback();
        win.close();
        if (minecraft != null && minecraft.gui != null) {
            minecraft.gui.setScreen(parent);
        }
    }
}
