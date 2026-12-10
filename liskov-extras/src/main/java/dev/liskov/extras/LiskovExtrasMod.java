package dev.liskov.extras;

import dev.liskov.extras.frames.ItemFrameCommands;
import dev.liskov.extras.printer.net.LiskovPrinterServer;
import dev.liskov.extras.printer.net.PrinterPayloads;
import dev.liskov.net.LiskovNetMod;
import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Common Fabric entrypoint for Liskov Extras: registers optional non-vanilla gameplay
 * extensions (the Server-Side Litematica Printer and transparent item frames) and attaches their subcommands
 * under {@code /liskov}.
 */
public final class LiskovExtrasMod implements ModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("liskov-extras");

    @Override
    public void onInitialize() {
        PrinterPayloads.registerAll();
        LiskovPrinterServer.get().init();
        LiskovNetMod.registerSubcommand(LiskovPrinterServer.get()::registerCommands);
        LiskovNetMod.registerSubcommand(ItemFrameCommands::registerCommands);
        LOG.info("[Liskov Extras] Initialized server-side gameplay extensions.");
    }
}
