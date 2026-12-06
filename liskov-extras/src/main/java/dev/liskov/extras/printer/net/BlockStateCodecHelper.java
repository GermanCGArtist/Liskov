package dev.liskov.extras.printer.net;

import dev.liskov.extras.printer.core.BlockStateSpec;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Converts Minecraft {@link BlockState} instances to/from canonical {@link BlockStateSpec} wire strings.
 */
public final class BlockStateCodecHelper {
    private static final int MAX_CACHE = 4096;
    private static final Map<String, Optional<BlockState>> DECODE_CACHE = new ConcurrentHashMap<>();

    private BlockStateCodecHelper() {}

    public static String encode(BlockState state) {
        if (state == null) return "minecraft:air";
        Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (state.getProperties().isEmpty()) {
            return id.toString();
        }
        TreeMap<String, String> props = new TreeMap<>();
        for (Property<?> prop : state.getProperties()) {
            props.put(prop.getName(), propertyValueName(state, prop));
        }
        return new BlockStateSpec(id.toString(), props).format();
    }

    public static Optional<BlockState> decode(String raw) {
        if (raw == null || raw.isBlank()) return Optional.empty();
        Optional<BlockState> cached = DECODE_CACHE.get(raw);
        if (cached != null) return cached;

        Optional<BlockState> parsed = decodeUncached(raw);
        if (DECODE_CACHE.size() > MAX_CACHE) {
            DECODE_CACHE.clear();
        }
        DECODE_CACHE.put(raw, parsed);
        return parsed;
    }

    private static Optional<BlockState> decodeUncached(String raw) {
        BlockStateSpec spec = BlockStateSpec.parse(raw);
        if (spec == null) return Optional.empty();
        Identifier id = Identifier.tryParse(spec.blockId());
        if (id == null) return Optional.empty();
        Optional<Block> blockOpt = BuiltInRegistries.BLOCK.getOptional(id);
        if (blockOpt.isEmpty()) return Optional.empty();

        Block block = blockOpt.get();
        BlockState state = block.defaultBlockState();
        StateDefinition<Block, BlockState> def = block.getStateDefinition();
        for (var entry : spec.properties().entrySet()) {
            Property<?> prop = def.getProperty(entry.getKey());
            if (prop == null) return Optional.empty();
            BlockState next = applyProperty(state, prop, entry.getValue());
            if (next == null) return Optional.empty();
            state = next;
        }
        return Optional.of(state);
    }

    private static <T extends Comparable<T>> String propertyValueName(BlockState state, Property<T> prop) {
        return prop.getName(state.getValue(prop));
    }

    private static <T extends Comparable<T>> BlockState applyProperty(BlockState state, Property<T> prop, String valueName) {
        Optional<T> val = prop.getValue(valueName);
        return val.map(v -> state.setValue(prop, v)).orElse(null);
    }
}
