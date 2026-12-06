package dev.liskov.extras.printer.net;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.SegmentableBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.TntBlock;
import net.minecraft.world.level.block.TurtleEggBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.material.Fluids;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Shared block-state sanitization, stackable-count, and tool-conversion rules used by both
 * {@link ServerPrinterEngine} and {@link LiskovPrinterClient}.
 */
public final class PrinterBlockRules {
    private static final Set<Block> REJECTED_INTERNAL_BLOCKS = Set.of(
            Blocks.AIR,
            Blocks.CAVE_AIR,
            Blocks.VOID_AIR,
            Blocks.PISTON_HEAD,
            Blocks.MOVING_PISTON,
            Blocks.FIRE,
            Blocks.SOUL_FIRE,
            Blocks.WATER,
            Blocks.LAVA,
            Blocks.BUBBLE_COLUMN,
            Blocks.NETHER_PORTAL,
            Blocks.END_PORTAL,
            Blocks.FROSTED_ICE
    );

    private static final Set<Property<?>> SURVIVAL_RESET_INT_PROPS = Set.of(
            BlockStateProperties.AGE_1,
            BlockStateProperties.AGE_2,
            BlockStateProperties.AGE_3,
            BlockStateProperties.AGE_4,
            BlockStateProperties.AGE_5,
            BlockStateProperties.AGE_7,
            BlockStateProperties.AGE_15,
            BlockStateProperties.AGE_25,
            BlockStateProperties.MOISTURE,
            BlockStateProperties.LEVEL_HONEY,
            BlockStateProperties.RESPAWN_ANCHOR_CHARGES,
            BlockStateProperties.BITES,
            BlockStateProperties.LEVEL_COMPOSTER,
            BlockStateProperties.LEVEL_CAULDRON,
            BlockStateProperties.POWER
    );

    private static final Set<Property<Boolean>> SURVIVAL_RESET_BOOL_PROPS = Set.of(
            BlockStateProperties.HAS_BOOK,
            BlockStateProperties.HAS_RECORD,
            BlockStateProperties.EYE,
            BlockStateProperties.POWERED,
            BlockStateProperties.TRIGGERED
    );

    /**
     * States a running circuit sets by itself (a piston extends, a repeater powers, a lamp lights). In redstone-safe
     * mode they are never "fixed" to the schematic's snapshot and are left to the game when a block is placed.
     */
    private static final Set<Property<?>> LIVE_REDSTONE_PROPS = Set.of(
            BlockStateProperties.POWERED,
            BlockStateProperties.EXTENDED,
            BlockStateProperties.TRIGGERED,
            BlockStateProperties.ENABLED,
            BlockStateProperties.LOCKED,
            BlockStateProperties.POWER,
            BlockStateProperties.LIT,
            BlockStateProperties.OPEN,
            BlockStateProperties.CRAFTING,
            BlockStateProperties.SCULK_SENSOR_PHASE,
            BlockStateProperties.ATTACHED,
            BlockStateProperties.DISARMED,
            BlockStateProperties.NOTEBLOCK_INSTRUMENT,
            RedstoneWireBlock.NORTH,
            RedstoneWireBlock.EAST,
            RedstoneWireBlock.SOUTH,
            RedstoneWireBlock.WEST
    );

    /** Live properties that are reset to the block's default before placing; the game then works out the real value.
     *  OPEN and LIT are kept as in the schematic (open trapdoors and lit candles are often just decoration). */
    private static final Set<Property<?>> RESET_ON_PLACE_PROPS = Set.of(
            BlockStateProperties.POWERED,
            BlockStateProperties.EXTENDED,
            BlockStateProperties.TRIGGERED,
            BlockStateProperties.ENABLED,
            BlockStateProperties.LOCKED,
            BlockStateProperties.POWER,
            BlockStateProperties.CRAFTING,
            BlockStateProperties.SCULK_SENSOR_PHASE
    );

    /** Whether {@code state} takes part in redstone: it has a live redstone property or gives a signal. */
    public static boolean isRedstoneComponent(BlockState state) {
        if (state == null || state.isAir()) return false;
        if (state.isSignalSource()) return true;
        for (Property<?> p : state.getProperties()) {
            if (LIVE_REDSTONE_PROPS.contains(p) && p != BlockStateProperties.OPEN && p != BlockStateProperties.LIT) return true;
        }
        return state.getBlock() instanceof RedstoneWireBlock;
    }

    /** Placement order in redstone-safe mode: 0 = plain blocks, 1 = redstone parts, 2 = power sources (also observers). */
    public static int redstoneTier(BlockState state) {
        if (!isRedstoneComponent(state)) return 0;
        return state.isSignalSource() ? 2 : 1;
    }

    /** {@code current} already is {@code target} apart from properties the circuit controls. */
    public static boolean sameIgnoringLiveRedstone(BlockState current, BlockState target) {
        if (current == null || target == null || current.getBlock() != target.getBlock()) return false;
        for (Property<?> p : target.getProperties()) {
            if (LIVE_REDSTONE_PROPS.contains(p)) continue;
            if (!current.hasProperty(p) || !current.getValue(p).equals(target.getValue(p))) return false;
        }
        return true;
    }

    /** {@code state} with the circuit-driven properties at the block's defaults (unpowered, retracted, unlocked). */
    public static BlockState resetLiveRedstone(BlockState state) {
        if (state == null) return null;
        BlockState def = state.getBlock().defaultBlockState();
        BlockState s = state;
        for (Property<?> p : state.getProperties()) {
            if (RESET_ON_PLACE_PROPS.contains(p) && def.hasProperty(p)) s = copyProp(s, def, p);
        }
        return s;
    }

    private static <T extends Comparable<T>> BlockState copyProp(BlockState into, BlockState from, Property<T> p) {
        return into.setValue(p, from.getValue(p));
    }

    public static final Set<Block> TILLABLE_SOURCE_BLOCKS = Set.of(
            Blocks.DIRT,
            Blocks.GRASS_BLOCK,
            Blocks.DIRT_PATH,
            Blocks.COARSE_DIRT,
            Blocks.ROOTED_DIRT
    );

    public static final Set<Block> FLATTENABLE_SOURCE_BLOCKS = Set.of(
            Blocks.DIRT,
            Blocks.GRASS_BLOCK,
            Blocks.PODZOL,
            Blocks.COARSE_DIRT,
            Blocks.MYCELIUM,
            Blocks.ROOTED_DIRT
    );

    private static volatile Map<Block, Block> strippableToRawCache;

    private PrinterBlockRules() {}

    public static Map<Block, Block> strippableToRaw() {
        Map<Block, Block> cached = strippableToRawCache;
        if (cached != null) return cached;

        Map<Block, Block> map = new HashMap<>();
        for (Block block : BuiltInRegistries.BLOCK) {
            Identifier key = BuiltInRegistries.BLOCK.getKey(block);
            String path = key.getPath();
            if (!path.startsWith("stripped_")) continue;
            Identifier rawId = Identifier.fromNamespaceAndPath(key.getNamespace(), path.substring("stripped_".length()));
            BuiltInRegistries.BLOCK.getOptional(rawId).ifPresent(rawBlock -> map.put(block, rawBlock));
        }
        strippableToRawCache = Map.copyOf(map);
        return strippableToRawCache;
    }

    /**
     * Normalizes a schematic target state into a survival/world-safe state.
     * Returns {@code null} when the block cannot legitimately be placed by a player.
     */
    public static BlockState sanitizeTargetState(
            BlockState target,
            BlockState current,
            boolean creative,
            BlockGetter level,
            BlockPos pos
    ) {
        if (target == null) return null;
        Block block = target.getBlock();
        if (REJECTED_INTERNAL_BLOCKS.contains(block) || target.isAir()) return null;

        if (!creative && target.getDestroySpeed(level, pos) < 0f) {
            return null;
        }

        BlockState s = target;
        if (!creative && s.hasProperty(BlockStateProperties.WATERLOGGED)) {
            boolean alreadyWaterSource = current != null
                    && current.getFluidState().is(Fluids.WATER)
                    && current.getFluidState().isSource();
            s = s.setValue(BlockStateProperties.WATERLOGGED, alreadyWaterSource);
        }
        if (s.hasProperty(LeavesBlock.PERSISTENT)) {
            s = s.setValue(LeavesBlock.PERSISTENT, true);
        }
        if (s.hasProperty(PistonBaseBlock.EXTENDED)) {
            s = s.setValue(PistonBaseBlock.EXTENDED, false);
        }
        if (s.hasProperty(BedBlock.OCCUPIED)) {
            s = s.setValue(BedBlock.OCCUPIED, false);
        }
        if (s.hasProperty(TntBlock.UNSTABLE)) {
            s = s.setValue(TntBlock.UNSTABLE, false);
        }
        if (!creative) {
            for (Property<?> prop : s.getProperties()) {
                if (prop instanceof IntegerProperty ip && SURVIVAL_RESET_INT_PROPS.contains(ip)) {
                    int min = ip.getPossibleValues().stream().mapToInt(Integer::intValue).min().orElse(0);
                    s = s.setValue(ip, min);
                } else if (prop instanceof BooleanProperty bp) {
                    if (SURVIVAL_RESET_BOOL_PROPS.contains(bp)
                            || (bp.getName().startsWith("slot_") && bp.getName().endsWith("_occupied"))) {
                        s = s.setValue(bp, false);
                    }
                }
            }
        }
        return s;
    }

    public static IntegerProperty stackCountProperty(BlockState state) {
        Block block = state.getBlock();
        if (block instanceof CandleBlock && state.hasProperty(CandleBlock.CANDLES)) return CandleBlock.CANDLES;
        if (block instanceof SnowLayerBlock && state.hasProperty(SnowLayerBlock.LAYERS)) return SnowLayerBlock.LAYERS;
        if (block instanceof SeaPickleBlock && state.hasProperty(SeaPickleBlock.PICKLES)) return SeaPickleBlock.PICKLES;
        if (block instanceof TurtleEggBlock && state.hasProperty(TurtleEggBlock.EGGS)) return TurtleEggBlock.EGGS;
        if (block instanceof SegmentableBlock seg) {
            IntegerProperty p = seg.getSegmentAmountProperty();
            if (state.hasProperty(p)) return p;
        }
        return null;
    }

    public static int multifaceActiveCount(BlockState state) {
        if (!(state.getBlock() instanceof MultifaceBlock)) return -1;
        int count = 0;
        for (Direction dir : Direction.values()) {
            if (MultifaceBlock.hasFace(state, dir)) count++;
        }
        return count;
    }

    public static boolean hasAnySolidNeighbor(BlockGetter level, BlockPos pos, Set<Long> extraPlannedSolids) {
        for (Direction dir : Direction.values()) {
            BlockPos np = pos.relative(dir);
            if (extraPlannedSolids != null && extraPlannedSolids.contains(np.asLong())) {
                return true;
            }
            BlockState ns = level.getBlockState(np);
            if (!ns.isAir() && !ns.canBeReplaced()) {
                return true;
            }
        }
        return false;
    }
}
