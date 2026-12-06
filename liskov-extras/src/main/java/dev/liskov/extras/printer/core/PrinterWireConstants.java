package dev.liskov.extras.printer.core;

/**
 * Shared wire constants and hard limits for Liskov's server-side printer binary channels.
 */
public final class PrinterWireConstants {
    private PrinterWireConstants() {}

    public static final String CHANNEL_NAMESPACE = "liskov";
    public static final String CAPS_PATH = "printer_caps";
    public static final String BATCH_PATH = "printer_batch";
    public static final String ACK_PATH = "printer_ack";

    public static final int MAX_PALETTE_ENTRIES = 256;
    public static final int MAX_BATCH_ENTRIES = 256;
    public static final int MAX_STATE_STRING_LEN = 512;
    public static final int MAX_SIGN_LINE_LEN = 128;

    public static final int FLAG_AIR_PLACE = 1 << 0;
    public static final int FLAG_REPLACE_FLUIDS = 1 << 1;
    public static final int FLAG_TOOL_CONVERSIONS = 1 << 2;
    public static final int FLAG_STATE_FIX = 1 << 3;
    public static final int FLAG_COPY_SIGN_TEXT = 1 << 4;
    /** Redstone-safe: ignore states the circuit sets itself, place redstone parts with block updates. */
    public static final int FLAG_REDSTONE_SAFE = 1 << 5;
}
