package dev.liskov.extras.printer.net;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * Where the printer reads the blocks it should place. Litematica's schematic world is one source; other mods
 * (Vitruvius) add theirs without a compile dependency through the Fabric entrypoint
 * {@value #ENTRYPOINT}, whose objects implement {@code java.util.function.Function<BlockPos, BlockState>}
 * and answer {@code null} (or air) where they have nothing to place or the position is hidden by their layers.
 * <p>
 * With several sources, the first one that has a block at a position wins.
 */
public final class PrinterSchematics {
    public static final String ENTRYPOINT = "liskov_printer_schematic";
    private static final Logger LOG = LoggerFactory.getLogger("liskov-printer-schematics");

    /** One view of the schematic for one printer tick. */
    public interface View {
        /** The block to print at {@code pos}, or {@code null} for nothing (air, hidden layer, outside). */
        BlockState stateAt(BlockPos pos);

        /** The schematic's sign at {@code pos} when the source carries block entities, else {@code null}. */
        default SignBlockEntity signAt(BlockPos pos) { return null; }
    }

    private static final List<Function<BlockPos, BlockState>> REGISTERED = new CopyOnWriteArrayList<>();
    private static volatile List<Function<BlockPos, BlockState>> entrypoints;

    private PrinterSchematics() {}

    /** Adds a source in code (for mods that depend on Liskov Extras directly). */
    public static void register(Function<BlockPos, BlockState> source) {
        if (source != null) REGISTERED.add(source);
    }

    /** True when any source besides Litematica is installed. */
    public static boolean hasOtherSources() {
        return !REGISTERED.isEmpty() || !entrypoints().isEmpty();
    }

    /** Names of the sources that can feed the printer right now, for the settings panel. */
    public static String describeSources() {
        List<String> names = new ArrayList<>();
        if (LitematicaPrinterBridge.getSchematicWorld() != null) names.add("Litematica");
        for (Function<BlockPos, BlockState> f : allOthers()) {
            names.add(sourceName(f));
        }
        return names.isEmpty() ? "" : String.join(" + ", names);
    }

    /** The current view, or {@code null} when no source is available. */
    public static View current() {
        Level litematica = LitematicaPrinterBridge.getSchematicWorld();
        List<Function<BlockPos, BlockState>> others = allOthers();
        if (litematica == null && others.isEmpty()) return null;
        return new View() {
            @Override
            public BlockState stateAt(BlockPos pos) {
                if (litematica != null && LitematicaPrinterBridge.isWithinRenderLayer(pos)) {
                    BlockState s = litematica.getBlockState(pos);
                    if (s != null && !s.isAir()) return s;
                }
                for (Function<BlockPos, BlockState> f : others) {
                    BlockState s;
                    try {
                        s = f.apply(pos);
                    } catch (Throwable t) {
                        continue;
                    }
                    if (s != null && !s.isAir()) return s;
                }
                return null;
            }

            @Override
            public SignBlockEntity signAt(BlockPos pos) {
                if (litematica != null && litematica.getBlockEntity(pos) instanceof SignBlockEntity sign) return sign;
                return null;
            }
        };
    }

    private static List<Function<BlockPos, BlockState>> allOthers() {
        List<Function<BlockPos, BlockState>> eps = entrypoints();
        if (REGISTERED.isEmpty()) return eps;
        List<Function<BlockPos, BlockState>> all = new ArrayList<>(REGISTERED);
        all.addAll(eps);
        return all;
    }

    @SuppressWarnings("unchecked")
    private static List<Function<BlockPos, BlockState>> entrypoints() {
        List<Function<BlockPos, BlockState>> cached = entrypoints;
        if (cached != null) return cached;
        List<Function<BlockPos, BlockState>> found = new ArrayList<>();
        try {
            for (Object o : FabricLoader.getInstance().getEntrypoints(ENTRYPOINT, Object.class)) {
                if (o instanceof Function<?, ?> f) {
                    found.add((Function<BlockPos, BlockState>) f);
                } else if (o != null) {
                    LOG.warn("[Liskov] {} entrypoint {} is not a Function<BlockPos, BlockState>", ENTRYPOINT, o.getClass().getName());
                }
            }
        } catch (Throwable t) {
            LOG.warn("[Liskov] Failed to load {} entrypoints", ENTRYPOINT, t);
        }
        entrypoints = List.copyOf(found);
        return entrypoints;
    }

    private static String sourceName(Function<BlockPos, BlockState> f) {
        String n = f.getClass().getName();
        if (n.startsWith("dev.vitruvius.")) return "Vitruvius";
        int dot = n.lastIndexOf('.');
        return dot >= 0 ? n.substring(dot + 1) : n;
    }
}
