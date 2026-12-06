package dev.liskov.extras.printer.net;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Queue;

/**
 * Zero-compile-dependency reflection bridge to Litematica ({@code litematica}) and
 * Litematica Printer ({@code litematica_printer}). Safe on dedicated servers and clients without those mods.
 */
public final class LitematicaPrinterBridge {
    private static final Logger LOG = LoggerFactory.getLogger("liskov-printer-bridge");

    private static volatile boolean resolved;
    private static volatile boolean available;

    private static Method getSchematicWorldMethod;
    private static Method getRenderLayerRangeMethod;
    private static Method isPositionWithinRangeMethod;

    private static Object cfgPrintMode;
    private static Object cfgPrintingRange;
    private static Object cfgPrintInAir;
    private static Object cfgReplaceFluids;
    private static Object cfgStripLogs;
    private static Object cfgInteractBlocks;
    private static Object keybindPrint;

    private static Method getBooleanValueMethod;
    private static Method getDoubleValueMethod;
    private static Method isKeybindPressedMethod;

    private static Field printerActionHandlerField;
    private static Field actionQueueField;
    private static Field lookActionField;

    private LitematicaPrinterBridge() {}

    public static boolean isLitematicaLoaded() {
        return FabricLoader.getInstance().isModLoaded("litematica");
    }

    public static boolean isPrinterModLoaded() {
        return FabricLoader.getInstance().isModLoaded("litematica_printer");
    }

    private static synchronized void ensureResolved() {
        if (resolved) return;
        resolved = true;
        if (!isLitematicaLoaded()) return;
        try {
            Class<?> swh = Class.forName("fi.dy.masa.litematica.world.SchematicWorldHandler");
            getSchematicWorldMethod = swh.getMethod("getSchematicWorld");

            Class<?> dm = Class.forName("fi.dy.masa.litematica.data.DataManager");
            getRenderLayerRangeMethod = dm.getMethod("getRenderLayerRange");

            Class<?> lr = Class.forName("fi.dy.masa.malilib.util.position.LayerRange");
            isPositionWithinRangeMethod = lr.getMethod("isPositionWithinRange", BlockPos.class);

            Class<?> cfgBool = Class.forName("fi.dy.masa.malilib.config.options.ConfigBoolean");
            getBooleanValueMethod = cfgBool.getMethod("getBooleanValue");

            Class<?> cfgDouble = Class.forName("fi.dy.masa.malilib.config.options.ConfigDouble");
            getDoubleValueMethod = cfgDouble.getMethod("getDoubleValue");

            if (isPrinterModLoaded()) {
                Class<?> cfgs = Class.forName("me.aleksilassila.litematica.printer.config.Configs");
                cfgPrintMode = fieldVal(cfgs, "PRINT_MODE");
                cfgPrintingRange = fieldVal(cfgs, "PRINTING_RANGE");
                cfgPrintInAir = fieldVal(cfgs, "PRINT_IN_AIR");
                cfgReplaceFluids = fieldVal(cfgs, "REPLACE_FLUIDS_SOURCE_BLOCKS");
                cfgStripLogs = fieldVal(cfgs, "STRIP_LOGS");
                cfgInteractBlocks = fieldVal(cfgs, "INTERACT_BLOCKS");

                Class<?> hotkeys = Class.forName("me.aleksilassila.litematica.printer.config.Hotkeys");
                Object printHotkey = fieldVal(hotkeys, "PRINT");
                if (printHotkey != null) {
                    keybindPrint = printHotkey.getClass().getMethod("getKeybind").invoke(printHotkey);
                    Class<?> iKeybind = Class.forName("fi.dy.masa.malilib.hotkeys.IKeybind");
                    isKeybindPressedMethod = iKeybind.getMethod("isPressed");
                }
            }
            available = true;
        } catch (Throwable t) {
            LOG.warn("[Liskov] Failed to bind Litematica / Printer reflection bridge", t);
            available = false;
        }
    }

    private static Object fieldVal(Class<?> cls, String name) throws Exception {
        Field f = cls.getField(name);
        return f.get(null);
    }

    public static Level getSchematicWorld() {
        ensureResolved();
        if (!available || getSchematicWorldMethod == null) return null;
        try {
            Object w = getSchematicWorldMethod.invoke(null);
            return w instanceof Level lvl ? lvl : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean isWithinRenderLayer(BlockPos pos) {
        ensureResolved();
        if (!available || getRenderLayerRangeMethod == null || isPositionWithinRangeMethod == null) return true;
        try {
            Object range = getRenderLayerRangeMethod.invoke(null);
            if (range == null) return true;
            return Boolean.TRUE.equals(isPositionWithinRangeMethod.invoke(range, pos));
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean isPrinterHotkeysActive() {
        ensureResolved();
        if (!available || !isPrinterModLoaded()) return false;
        return readBool(cfgPrintMode, false) || readKeybindPressed();
    }

    public static double getPrinterModRange() {
        ensureResolved();
        return readDouble(cfgPrintingRange, 6.0);
    }

    public static boolean getPrinterModAirPlace() {
        ensureResolved();
        return readBool(cfgPrintInAir, false);
    }

    public static boolean getPrinterModReplaceFluids() {
        ensureResolved();
        return readBool(cfgReplaceFluids, true);
    }

    public static boolean getPrinterModStripLogs() {
        ensureResolved();
        return readBool(cfgStripLogs, true);
    }

    public static boolean getPrinterModInteractBlocks() {
        ensureResolved();
        return readBool(cfgInteractBlocks, true);
    }

    private static boolean readBool(Object cfg, boolean def) {
        if (cfg == null || getBooleanValueMethod == null) return def;
        try {
            return Boolean.TRUE.equals(getBooleanValueMethod.invoke(cfg));
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static double readDouble(Object cfg, double def) {
        if (cfg == null || getDoubleValueMethod == null) return def;
        try {
            Object v = getDoubleValueMethod.invoke(cfg);
            return v instanceof Number n ? n.doubleValue() : def;
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static boolean readKeybindPressed() {
        if (keybindPrint == null || isKeybindPressedMethod == null) return false;
        try {
            return Boolean.TRUE.equals(isKeybindPressedMethod.invoke(keybindPrint));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Clears any queued client-side {@code litematica_printer} actions so no stale right-clicks fire
     * after Liskov's server-side printer takes over.
     */
    public static void clearPendingActions(Object printerInstance) {
        if (printerInstance == null || !isPrinterModLoaded()) return;
        try {
            if (printerActionHandlerField == null) {
                printerActionHandlerField = printerInstance.getClass().getField("actionHandler");
                Class<?> ahCls = printerActionHandlerField.getType();
                Field qf = ahCls.getDeclaredField("actionQueue");
                qf.setAccessible(true);
                actionQueueField = qf;
                lookActionField = ahCls.getField("lookAction");
            }
            Object ah = printerActionHandlerField.get(printerInstance);
            if (ah == null) return;
            if (actionQueueField != null && actionQueueField.get(ah) instanceof Queue<?> q && !q.isEmpty()) {
                q.clear();
            }
            if (lookActionField != null) {
                lookActionField.set(ah, null);
            }
        } catch (Throwable ignored) {
        }
    }
}
