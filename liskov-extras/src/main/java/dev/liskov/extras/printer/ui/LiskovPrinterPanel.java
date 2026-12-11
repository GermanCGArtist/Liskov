package dev.liskov.extras.printer.ui;

import dev.liskov.core.SemanticColor;
import dev.liskov.extras.LiskovExtrasClientMod;
import dev.liskov.extras.printer.net.LiskovPrinterClient;
import dev.liskov.extras.printer.net.PrinterSchematics;
import dev.liskov.extras.printer.net.LitematicaPrinterBridge;
import dev.liskov.extras.printer.net.PrinterPayloads.PrinterCapsS2C;
import dev.liskov.ui.host.InputMap;
import dev.liskov.ui.host.LiskovUiHost;
import dev.liskov.ui.host.UiLayer;
import dev.liskov.ui.shortcut.LiskovShortcutsWindow;
import dev.liskov.ui.theme.LiskovIcons;
import dev.liskov.ui.theme.MubTheme;
import dev.liskov.ui.theme.MubWidgets;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImFloat;
import imgui.type.ImInt;
import net.minecraft.client.Minecraft;

/**
 * Liskov Server-Side Litematica Printer settings window and compact non-interactive HUD status pill.
 */
public final class LiskovPrinterPanel implements UiLayer {
    private static final LiskovPrinterPanel INSTANCE = new LiskovPrinterPanel();

    private boolean open = false;
    private final ImInt speedBuf = new ImInt(16);
    private final ImFloat reachBuf = new ImFloat(6.0f);
    private final ImBoolean usePrinterRangeBuf = new ImBoolean(false);
    private final ImBoolean fixStatesBuf = new ImBoolean(true);
    private final ImBoolean redstoneSafeBuf = new ImBoolean(true);
    private final ImBoolean copySignBuf = new ImBoolean(true);
    private final ImBoolean showPillBuf = new ImBoolean(true);
    private final ImBoolean printingModeBuf = new ImBoolean(false);
    private final ImBoolean printInAirBuf = new ImBoolean(false);
    private final ImBoolean replaceFluidsBuf = new ImBoolean(true);
    private final ImBoolean stripLogsBuf = new ImBoolean(true);
    private final ImBoolean interactBlocksBuf = new ImBoolean(true);

    private LiskovPrinterPanel() {}

    public static LiskovPrinterPanel get() {
        return INSTANCE;
    }

    public boolean isOpen() { return open; }

    public void setOpen(boolean open) {
        if (this.open == open) return;
        this.open = open;
        if (open) {
            LiskovUiHost.releaseMouseIfGrabbed();
        } else {
            LiskovUiHost.regrabMouseIfFree();
        }
    }

    public void toggle() {
        setOpen(!open);
    }

    private boolean shouldShowHudPill() {
        if (open) return false;
        LiskovPrinterClient c = LiskovPrinterClient.get();
        if (!c.showHudPill() || !c.isEnabled()) return false;
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.level != null && mc.gui != null && mc.gui.screen() == null;
    }

    @Override public String id() { return "liskov.printer"; }
    @Override public int order() { return 110; }

    @Override
    public boolean visible() {
        return open || shouldShowHudPill();
    }

    @Override
    public boolean blocksMouseGrab() {
        return open;
    }

    @Override
    public boolean wantsKeyboard() {
        return open && LiskovUiHost.imguiWantsKeyboard();
    }

    @Override
    public boolean wantsMouse() {
        return open;
    }

    @Override
    public boolean wantsKey(int key, int scancode, int action, int mods) {
        if (!open) return false;
        return key != 290 && key != 292 && key != 300;
    }

    @Override
    public void onKey(int key, int scancode, int action, int mods) {
        if (open && action == InputMap.GLFW_PRESS && key == 256 /* Esc */) {
            setOpen(false);
        }
    }

    @Override
    public void draw() {
        if (open) {
            drawSettingsWindow();
        } else if (shouldShowHudPill()) {
            drawHudPill();
        }
    }

    private void drawSettingsWindow() {
        LiskovPrinterClient c = LiskovPrinterClient.get();
        PrinterCapsS2C caps = c.serverCaps();
        boolean srvLoaded = caps != null;
        boolean srvAllowed = c.isServerAllowed();
        boolean printerModLoaded = LitematicaPrinterBridge.isPrinterModLoaded();

        var vp = ImGui.getMainViewport();
        float w = Math.min(470f * LiskovUiHost.scale(), vp.getSizeX() - 40f);
        ImGui.setNextWindowPos(vp.getPosX() + (vp.getSizeX() - w) * 0.5f, vp.getPosY() + 64f, ImGuiCond.FirstUseEver);
        ImGui.setNextWindowSize(w, 0f, ImGuiCond.FirstUseEver);

        ImBoolean pOpen = new ImBoolean(true);
        if (ImGui.begin("Liskov Server-Side Printer###LiskovPrinterWin", pOpen, ImGuiWindowFlags.NoCollapse)) {
            MubWidgets.sectionHeader("CONNECTION & STATUS");
            if (!srvLoaded) {
                MubWidgets.termBadge("NO LISKOV SERVER", SemanticColor.WARN);
                MubWidgets.tooltip("Server Status", "Connected server does not have Liskov installed. Standard client printer is used.");
            } else if (!caps.serverEnabled()) {
                MubWidgets.termBadge("DISABLED BY SERVER", SemanticColor.DANGER);
            } else if (!srvAllowed) {
                MubWidgets.termBadge("NO PERMISSION", SemanticColor.DANGER);
            } else {
                MubWidgets.termBadge("SERVER READY", SemanticColor.MR);
            }

            ImGui.sameLine();
            String sources = PrinterSchematics.describeSources();
            if (sources.isEmpty()) {
                MubWidgets.termBadge("NO SCHEMATIC SOURCE", SemanticColor.WARN);
                MubWidgets.tooltip("Schematic Source", "Install Litematica or Vitruvius and load a schematic to print.");
            } else {
                MubWidgets.termBadge("SCHEMATIC: " + sources, SemanticColor.PLAYER);
            }
            if (printerModLoaded) {
                ImGui.sameLine();
                MubWidgets.termBadge("LINKED: litematica_printer", SemanticColor.PLAYER);
                MubWidgets.tooltip("Litematica Printer",
                        "Optional. Its Print / printing mode hotkeys also start Liskov's printer.");
            }
            if (srvLoaded) {
                ImGui.sameLine();
                MubWidgets.termBadge(
                        caps.allowShulkerPull() ? "SHULKER PULL: ON" : "SHULKER PULL: OFF",
                        caps.allowShulkerPull() ? SemanticColor.MR : SemanticColor.WARN);
                MubWidgets.tooltip("Server Shulker Pull",
                        "Controlled on the server via /liskov printer shulker <true|false> (or printer.json).");
            }

            ImGui.spacing();
            boolean active = c.isEnabled();
            if (MubWidgets.termButton(
                    active ? "SERVER PRINTER: ON  (Click or F9 to Deactivate)"
                           : "SERVER PRINTER: OFF (Click or F9 to Activate)",
                    active ? SemanticColor.MR : SemanticColor.INK_MUTED,
                    -1f,
                    28f * LiskovUiHost.scale())) {
                c.toggle();
            }
            MubWidgets.tooltip("Per-Client Toggle",
                    "Activates/deactivates server-side placement for THIS client only. When OFF and litematica_printer is installed, its client-side printing runs.");

            ImGui.spacing();
            MubWidgets.sectionHeader("SPEED & REACH (CAPPED BY SERVER)");
            int maxSpeed = srvLoaded ? caps.maxBlocksPerTick() : 64;
            double maxReach = srvLoaded ? caps.maxReach() : 12.0;

            speedBuf.set(Math.min(c.blocksPerTick(), maxSpeed));
            if (ImGui.sliderInt("Blocks / Tick##lp_spd", speedBuf.getData(), 1, maxSpeed)) {
                c.setBlocksPerTick(speedBuf.get());
            }
            MubWidgets.tooltip("Placement Speed", "Effective: " + c.effectiveMaxBlocksPerTick() + " blocks/tick (server max: " + maxSpeed + ")");

            if (printerModLoaded) {
                usePrinterRangeBuf.set(c.usePrinterModRange());
                if (ImGui.checkbox("Use Litematica Printer's Settings##lp_pr", usePrinterRangeBuf)) {
                    c.setUsePrinterModRange(usePrinterRangeBuf.get());
                }
                MubWidgets.tooltip("Litematica Printer Settings",
                        "Take range, print in air, replace fluids, strip logs and interact blocks from Litematica Printer's config.");
            }

            ImGui.beginDisabled(c.followsPrinterMod());
            reachBuf.set((float) Math.min(c.reach(), maxReach));
            if (ImGui.sliderFloat("Reach (Blocks)##lp_rch", reachBuf.getData(), 1.0f, (float) maxReach, "%.1f")) {
                c.setReach(reachBuf.get());
            }
            ImGui.endDisabled();
            MubWidgets.tooltip("Placement Reach", "Effective: " + String.format("%.1f", c.effectiveReach()) + " blocks (server max: " + maxReach + ")");

            ImGui.spacing();
            MubWidgets.sectionHeader("PRINTING (LITEMATICA PRINTER CONTROLS)");
            printingModeBuf.set(c.printingMode());
            if (ImGui.checkbox("Printing Mode (" + LiskovExtrasClientMod.printingModeKeyName() + ")##lp_pm", printingModeBuf)) {
                c.setPrintingMode(printingModeBuf.get());
            }
            MubWidgets.tooltip("Printing Mode",
                    "Prints continuously while on. Or hold " + LiskovExtrasClientMod.printKeyName()
                    + " to print only while the key is down. Rebind both under Options > Controls > Liskov Extras.");
            ImGui.beginDisabled(c.followsPrinterMod());
            printInAirBuf.set(c.printInAir());
            if (ImGui.checkbox("Print In Air##lp_air", printInAirBuf)) {
                c.setPrintInAir(printInAirBuf.get());
            }
            MubWidgets.tooltip("Print In Air", "Place blocks with no neighbour to place against (if the server allows it).");
            replaceFluidsBuf.set(c.replaceFluids());
            if (ImGui.checkbox("Replace Fluid Source Blocks##lp_fl", replaceFluidsBuf)) {
                c.setReplaceFluids(replaceFluidsBuf.get());
            }
            stripLogsBuf.set(c.stripLogs());
            if (ImGui.checkbox("Strip Logs##lp_strip", stripLogsBuf)) {
                c.setStripLogs(stripLogsBuf.get());
            }
            MubWidgets.tooltip("Strip Logs", "Use normal logs and an axe for stripped logs and wood, and other tool conversions.");
            interactBlocksBuf.set(c.interactBlocks());
            if (ImGui.checkbox("Interact Blocks##lp_int", interactBlocksBuf)) {
                c.setInteractBlocks(interactBlocksBuf.get());
            }
            MubWidgets.tooltip("Interact Blocks", "Allow interactions after placing, such as writing the schematic's sign text.");
            ImGui.endDisabled();

            ImGui.spacing();
            MubWidgets.sectionHeader("BEHAVIOR");
            fixStatesBuf.set(c.fixWrongStates());
            if (ImGui.checkbox("Fix Wrong Block Orientations / States In-Place (Free)##lp_fix", fixStatesBuf)) {
                c.setFixWrongStates(fixStatesBuf.get());
            }
            redstoneSafeBuf.set(c.redstoneSafe());
            if (ImGui.checkbox("Redstone-Safe Mode##lp_rs", redstoneSafeBuf)) {
                c.setRedstoneSafe(redstoneSafeBuf.get());
            }
            MubWidgets.tooltip("Redstone-Safe Mode",
                    "Leaves extended, powered, lit and power states to the circuit (no double pistons), places redstone "
                    + "parts with block updates, and only after the plain blocks in reach; power sources and observers last.");
            copySignBuf.set(c.copySignText());
            if (ImGui.checkbox("Auto-Copy Schematic Sign Text (No Sign GUI)##lp_sign", copySignBuf)) {
                c.setCopySignText(copySignBuf.get());
            }
            showPillBuf.set(c.showHudPill());
            if (ImGui.checkbox("Show Compact HUD Pill In-Game##lp_pill", showPillBuf)) {
                c.setShowHudPill(showPillBuf.get());
            }

            ImGui.spacing();
            MubWidgets.sectionHeader("LIVE TELEMETRY");
            MubTheme.push(MubTheme.monoS());
            MubTheme.textColored(MubTheme.FG, String.format(
                    "Rate: %d blk/s   |   Placed: %d   |   Fixed: %d",
                    c.blocksPerSecond(), c.sessionPlaced(), c.sessionFixed()));
            if (!c.lastMissingItem().isEmpty() && c.lastMissingAgeMs() < 6000L) {
                MubTheme.textColored(MubTheme.WARN, "Missing: " + c.lastMissingItem());
            }
            if (!c.lastRejectReason().isEmpty() && c.lastRejectAgeMs() < 6000L) {
                MubTheme.textColored(MubTheme.WARN, "Server refused " + c.lastRejectCount() + ": " + c.lastRejectReason());
            }
            int cand = c.lastCandidates();
            if (cand >= 0) {
                MubTheme.textColored(MubTheme.DIM, "Placeable blocks in reach: " + cand);
            }
            ImGui.popFont();

            ImGui.spacing();
            MubTheme.textColored(MubTheme.DIM,
                    "Hold " + LiskovExtrasClientMod.printKeyName() + " to print, or toggle printing mode with "
                    + LiskovExtrasClientMod.printingModeKeyName() + ". Render layers limit what is printed.");
            ImGui.spacing();
            if (MubWidgets.termButton(LiskovIcons.label(LiskovIcons.KEYBOARD, "SHORTCUTS & KEYBINDS..."), SemanticColor.FOCUS)) {
                LiskovShortcutsWindow.get().open("liskov");
            }
            ImGui.sameLine();
            if (MubWidgets.termButton(LiskovIcons.label(LiskovIcons.CLOSE, "CLOSE (ESC)"), SemanticColor.INK_MUTED)) {
                setOpen(false);
            }
        }
        ImGui.end();
        if (!pOpen.get()) {
            setOpen(false);
        }
    }

    private void drawHudPill() {
        LiskovPrinterClient c = LiskovPrinterClient.get();
        String label;
        SemanticColor tone;
        if (!c.isServerSupported()) {
            label = "[SRV-PRINT: NO SERVER]";
            tone = SemanticColor.WARN;
        } else if (!c.isServerAllowed()) {
            label = "[SRV-PRINT: BLOCKED]";
            tone = SemanticColor.DANGER;
        } else if (!c.lastMissingItem().isEmpty() && c.lastMissingAgeMs() < 2500L) {
            String item = c.lastMissingItem().replace("minecraft:", "");
            label = "[SRV-PRINT: MISS " + item + "]";
            tone = SemanticColor.WARN;
        } else if (c.isActivelyPrintingNow() && c.blocksPerSecond() == 0
                && !c.lastRejectReason().isEmpty() && c.lastRejectAgeMs() < 2500L) {
            label = "[SRV-PRINT: REFUSED " + c.lastRejectReason() + "]";
            tone = SemanticColor.DANGER;
        } else if (c.isActivelyPrintingNow() && c.blocksPerSecond() == 0 && c.lastCandidates() == 0) {
            label = "[SRV-PRINT: NOTHING TO PLACE IN REACH]";
            tone = SemanticColor.PLAYER;
        } else if (c.isActivelyPrintingNow()) {
            label = "[SRV-PRINT: ACTIVE " + c.blocksPerSecond() + "/s]";
            tone = SemanticColor.MR;
        } else if (c.isPrintTriggered() && PrinterSchematics.current() == null) {
            label = "[SRV-PRINT: NO SCHEMATIC]";
            tone = SemanticColor.WARN;
        } else {
            label = "[SRV-PRINT: ARMED]";
            tone = SemanticColor.PLAYER;
        }

        var vp = ImGui.getMainViewport();
        ImGui.setNextWindowPos(vp.getPosX() + 14f, vp.getPosY() + 14f, ImGuiCond.Always);
        int flags = ImGuiWindowFlags.NoTitleBar | ImGuiWindowFlags.NoResize | ImGuiWindowFlags.NoMove
                | ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoInputs
                | ImGuiWindowFlags.NoFocusOnAppearing | ImGuiWindowFlags.NoNav | ImGuiWindowFlags.NoSavedSettings;
        if (ImGui.begin("##LiskovPrinterPill", flags)) {
            MubWidgets.termBadge(label, tone);
        }
        ImGui.end();
    }
}
