package dev.liskov.extras.printer.net;

import dev.liskov.extras.printer.core.PrinterConfig;
import dev.liskov.extras.printer.core.PrinterWireConstants;
import dev.liskov.extras.printer.net.PrinterPayloads.PlacementEntry;
import dev.liskov.extras.printer.net.PrinterPayloads.PrinterAckS2C;
import dev.liskov.extras.printer.net.PrinterPayloads.PrinterBatchC2S;
import dev.liskov.extras.printer.net.PrinterPayloads.SignPayload;
import dev.liskov.extras.printer.net.ServerInventoryHelper.Requirement;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.PitcherCropBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.sounds.BlockSoundSet;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Authoritative server-side schematic placement engine. Places exact {@link BlockState}s directly
 * via {@link ServerLevel#setBlock} with {@code UPDATE_CLIENTS | UPDATE_KNOWN_SHAPE}, enforcing
 * survival item consumption (inventory + Shulker Boxes), reach, protection, and anti-cheat caps.
 */
public final class ServerPrinterEngine {
    private static final int PLACE_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

    private ServerPrinterEngine() {}

    public static PrinterAckS2C processBatch(
            ServerPlayer player,
            PrinterConfig config,
            PrinterBatchC2S batch,
            int remainingBudget
    ) {
        if (player == null || config == null || batch == null || remainingBudget <= 0) {
            return new PrinterAckS2C(batch == null ? 0 : batch.batchSeq(), 0, 0, 0, List.of(), "", "");
        }
        if (player.isSpectator() || !player.mayBuild()) {
            return new PrinterAckS2C(batch.batchSeq(), 0, 0, batch.entries().size(), List.of(), "",
                    player.isSpectator() ? "spectator mode" : "you may not build here (adventure mode?)");
        }

        ServerLevel level = player.level();
        boolean creative = player.hasInfiniteMaterials();
        int flags = batch.flags() & 0xFF;

        boolean effectiveAirPlace = config.allowAirPlace && (flags & PrinterWireConstants.FLAG_AIR_PLACE) != 0;
        boolean replaceFluids = (flags & PrinterWireConstants.FLAG_REPLACE_FLUIDS) != 0;
        boolean effectiveToolConv = config.allowToolConversions && (flags & PrinterWireConstants.FLAG_TOOL_CONVERSIONS) != 0;
        boolean effectiveStateFix = config.allowStateFix && (flags & PrinterWireConstants.FLAG_STATE_FIX) != 0;
        boolean effectiveSignCopy = config.allowSignTextCopy && (flags & PrinterWireConstants.FLAG_COPY_SIGN_TEXT) != 0;
        boolean allowShulkers = config.allowShulkerPull;
        boolean redstoneSafe = (flags & PrinterWireConstants.FLAG_REDSTONE_SAFE) != 0;

        List<String> paletteRaw = batch.statePalette();
        List<BlockState> decodedPalette = new ArrayList<>(paletteRaw.size());
        for (String raw : paletteRaw) {
            decodedPalette.add(BlockStateCodecHelper.decode(raw).orElse(null));
        }

        double maxReachSq = (config.maxReach + 0.75) * (config.maxReach + 0.75);
        int placed = 0;
        int stateFixed = 0;
        int skipped = 0;
        boolean inventoryMutated = false;
        BlockPos lastSoundPos = null;
        BlockState lastSoundState = null;
        String lastMissingItemId = "";
        String lastRejectReason = "";
        List<Long> rejected = new ArrayList<>();
        Set<Long> placedPartnerPositions = new HashSet<>();

        for (PlacementEntry entry : batch.entries()) {
            if (placed + stateFixed >= remainingBudget) {
                skipped++;
                continue;
            }
            if (placedPartnerPositions.contains(entry.packedPos())) {
                skipped++;
                continue;
            }
            int palIdx = entry.paletteIndex();
            if (palIdx < 0 || palIdx >= decodedPalette.size()) {
                rejected.add(entry.packedPos());
                lastRejectReason = "bad palette entry";
                continue;
            }
            BlockState rawTarget = decodedPalette.get(palIdx);
            if (rawTarget == null) {
                rejected.add(entry.packedPos());
                lastRejectReason = "unknown block state";
                continue;
            }

            BlockPos pos = BlockPos.of(entry.packedPos());
            if (!level.isInWorldBounds(pos) || !level.isLoaded(pos)) {
                rejected.add(entry.packedPos());
                lastRejectReason = "not loaded";
                continue;
            }
            if (player.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos)) > maxReachSq) {
                rejected.add(entry.packedPos());
                lastRejectReason = "out of reach";
                continue;
            }
            if (!level.mayInteract(player, pos)) {
                rejected.add(entry.packedPos());
                lastRejectReason = "protected area (spawn protection / claim)";
                continue;
            }

            BlockState current = level.getBlockState(pos);
            BlockState sanitized = PrinterBlockRules.sanitizeTargetState(rawTarget, current, creative, level, pos);
            if (sanitized == null) {
                rejected.add(entry.packedPos());
                lastRejectReason = "block not placeable in survival";
                continue;
            }
            if (redstoneSafe) {
                // what the circuit sets (extended, powered, lit, power...) is the circuit's business
                if (PrinterBlockRules.sameIgnoringLiveRedstone(current, sanitized)) {
                    skipped++;
                    continue;
                }
                sanitized = PrinterBlockRules.resetLiveRedstone(sanitized);
            }
            if (current.equals(sanitized)) {
                if (effectiveSignCopy && entry.signData() != null) {
                    applySignText(level, pos, sanitized, entry.signData(), creative);
                }
                skipped++;
                continue;
            }

            Block targetBlock = sanitized.getBlock();

            // ------------------------------------------------------------------ Case A: Same block
            if (current.getBlock() == targetBlock) {
                Outcome sameOut = handleSameBlock(
                        player, level, pos, current, sanitized, creative, allowShulkers, effectiveStateFix);
                if (sameOut.mutatedInventory) inventoryMutated = true;
                if (sameOut.missingItemId != null) lastMissingItemId = sameOut.missingItemId;
                if (sameOut.applied) {
                    if (redstoneSafe && PrinterBlockRules.isRedstoneComponent(sanitized)) {
                        settleRedstone(level, pos);
                    }
                    if (sameOut.wasStateFix) stateFixed++;
                    else placed++;
                    if (effectiveSignCopy && entry.signData() != null) {
                        applySignText(level, pos, sanitized, entry.signData(), creative);
                    }
                    lastSoundPos = pos;
                    lastSoundState = sanitized;
                } else if (sameOut.rejected) {
                    rejected.add(entry.packedPos());
                    lastRejectReason = "state fix not possible";
                } else {
                    skipped++;
                }
                continue;
            }

            // ------------------------------------------------------------------ Case B: In-place conversion
            if (!current.isAir() && !current.canBeReplaced()) {
                Outcome convOut = handleInPlaceConversion(
                        player, level, pos, current, sanitized, creative, allowShulkers, effectiveToolConv);
                if (convOut.mutatedInventory) inventoryMutated = true;
                if (convOut.missingItemId != null) lastMissingItemId = convOut.missingItemId;
                if (convOut.applied) {
                    placed++;
                    lastSoundPos = pos;
                    lastSoundState = sanitized;
                } else if (convOut.rejected) {
                    rejected.add(entry.packedPos());
                    lastRejectReason = "conversion not possible (tool or items)";
                } else {
                    skipped++;
                }
                continue;
            }

            // ------------------------------------------------------------------ Case C: Fresh placement into air/replaceable
            if (current.getFluidState().isSource() && !replaceFluids) {
                rejected.add(entry.packedPos());
                lastRejectReason = "fluid source (Replace Fluids off)";
                continue;
            }
            if (targetBlock instanceof FallingBlock) {
                BlockState below = level.getBlockState(pos.below());
                if (below.isAir() || below.canBeReplaced()) {
                    rejected.add(entry.packedPos());
                    lastRejectReason = "falling block without support";
                    continue;
                }
            }
            if (!sanitized.canSurvive(level, pos)) {
                rejected.add(entry.packedPos());
                lastRejectReason = "block cannot survive there";
                continue;
            }
            if (!effectiveAirPlace && !PrinterBlockRules.hasAnySolidNeighbor(level, pos, null)) {
                rejected.add(entry.packedPos());
                lastRejectReason = "nothing to place against (Print In Air off)";
                continue;
            }
            if (!sanitized.getCollisionShape(level, pos).isEmpty()
                    && !level.isUnobstructed(sanitized, pos, CollisionContext.of(player))) {
                rejected.add(entry.packedPos());
                lastRejectReason = "an entity is in the way";
                continue;
            }

            // Atomic Multi-Blocks: Two-high blocks (Doors, Double Plants, Tall Seagrass, etc.) & Beds (BedBlock, StrawBedBlock)
            if (isTwoHighBlock(sanitized)) {
                if (sanitized.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) != DoubleBlockHalf.LOWER) {
                    skipped++;
                    continue;
                }
                BlockPos topPos = pos.above();
                BlockState oldTop = level.getBlockState(topPos);
                BlockState upper = sanitizePartnerWaterlogged(
                        sanitized.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER),
                        oldTop,
                        creative);
                if (player.getEyePosition().distanceToSqr(Vec3.atCenterOf(topPos)) > maxReachSq
                        || placedPartnerPositions.contains(topPos.asLong())
                        || !canReplacePartner(player, level, topPos, upper, creative)) {
                    rejected.add(entry.packedPos());
                    lastRejectReason = "out of reach";
                    continue;
                }
                Item item = targetBlock.asItem();
                List<Requirement> reqs = creative ? List.of() : List.of(new Requirement(item, 1));
                if (!creative && (item == Items.AIR
                        || !ServerInventoryHelper.hasAll(player.getInventory(), reqs, allowShulkers))) {
                    if (item != Items.AIR) lastMissingItemId = BuiltInRegistries.ITEM.getKey(item).toString();
                    rejected.add(entry.packedPos());
                    lastRejectReason = "missing items";
                    continue;
                }
                boolean ok = placeAtomicPair(level, pos, sanitized, current, topPos, upper, oldTop)
                        && level.getBlockState(pos).is(targetBlock)
                        && level.getBlockState(topPos).is(targetBlock)
                        && level.getBlockState(pos).getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER
                        && level.getBlockState(topPos).getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER;
                if (!ok || (!creative && !ServerInventoryHelper.consumeAll(player, reqs, allowShulkers))) {
                    rollbackPair(level, pos, current, topPos, oldTop);
                    if (!creative && item != Items.AIR) {
                        lastMissingItemId = BuiltInRegistries.ITEM.getKey(item).toString();
                    }
                    rejected.add(entry.packedPos());
                    lastRejectReason = "placement failed";
                    continue;
                }
                if (!creative) inventoryMutated = true;
                placedPartnerPositions.add(topPos.asLong());
                placed++;
                lastSoundPos = pos;
                lastSoundState = sanitized;
                continue;
            }

            if (isBedBlock(sanitized)) {
                if (sanitized.getValue(BlockStateProperties.BED_PART) != BedPart.FOOT
                        || !sanitized.hasProperty(HorizontalDirectionalBlock.FACING)) {
                    skipped++;
                    continue;
                }
                Direction facing = sanitized.getValue(HorizontalDirectionalBlock.FACING);
                BlockPos headPos = pos.relative(facing);
                BlockState oldHead = level.getBlockState(headPos);
                BlockState headState = sanitizePartnerWaterlogged(
                        sanitized.setValue(BlockStateProperties.BED_PART, BedPart.HEAD),
                        oldHead,
                        creative);
                if (player.getEyePosition().distanceToSqr(Vec3.atCenterOf(headPos)) > maxReachSq
                        || placedPartnerPositions.contains(headPos.asLong())
                        || !canReplacePartner(player, level, headPos, headState, creative)) {
                    rejected.add(entry.packedPos());
                    lastRejectReason = "out of reach";
                    continue;
                }
                Item item = targetBlock.asItem();
                List<Requirement> reqs = creative ? List.of() : List.of(new Requirement(item, 1));
                if (!creative && (item == Items.AIR
                        || !ServerInventoryHelper.hasAll(player.getInventory(), reqs, allowShulkers))) {
                    if (item != Items.AIR) lastMissingItemId = BuiltInRegistries.ITEM.getKey(item).toString();
                    rejected.add(entry.packedPos());
                    lastRejectReason = "missing items";
                    continue;
                }
                boolean ok = placeAtomicPair(level, pos, sanitized, current, headPos, headState, oldHead)
                        && level.getBlockState(pos).is(targetBlock)
                        && level.getBlockState(headPos).is(targetBlock)
                        && level.getBlockState(pos).getValue(BlockStateProperties.BED_PART) == BedPart.FOOT
                        && level.getBlockState(headPos).getValue(BlockStateProperties.BED_PART) == BedPart.HEAD;
                if (!ok || (!creative && !ServerInventoryHelper.consumeAll(player, reqs, allowShulkers))) {
                    rollbackPair(level, pos, current, headPos, oldHead);
                    if (!creative && item != Items.AIR) {
                        lastMissingItemId = BuiltInRegistries.ITEM.getKey(item).toString();
                    }
                    rejected.add(entry.packedPos());
                    lastRejectReason = "placement failed";
                    continue;
                }
                if (!creative) inventoryMutated = true;
                placedPartnerPositions.add(headPos.asLong());
                placed++;
                lastSoundPos = pos;
                lastSoundState = sanitized;
                continue;
            }

            // Standard / Double Slab / Potted Plant / Stackable / Tool-synthesized fresh placement
            Outcome freshOut = placeAndConsumeFresh(
                    player, level, pos, current, sanitized, creative, allowShulkers, effectiveToolConv);
            if (freshOut.mutatedInventory) inventoryMutated = true;
            if (freshOut.missingItemId != null) lastMissingItemId = freshOut.missingItemId;
            if (!freshOut.applied) {
                rejected.add(entry.packedPos());
                lastRejectReason = "missing items or placement failed";
                continue;
            }

            if (redstoneSafe && PrinterBlockRules.isRedstoneComponent(sanitized)) {
                settleRedstone(level, pos);
            }
            if (effectiveSignCopy && entry.signData() != null) {
                applySignText(level, pos, sanitized, entry.signData(), creative);
            }
            placed++;
            lastSoundPos = pos;
            lastSoundState = sanitized;
        }

        if (inventoryMutated) {
            ServerInventoryHelper.syncInventory(player);
        }
        if (lastSoundPos != null && lastSoundState != null) {
            BlockSoundSet sounds = lastSoundState.getSounds(level);
            var placeSound = sounds.placeSound().orElse(null);
            if (placeSound != null) {
                level.playSound(
                        null,
                        lastSoundPos,
                        placeSound,
                        SoundSource.BLOCKS,
                        (sounds.volume() + 1.0F) / 2.0F,
                        sounds.pitch() * 0.8F
                );
            }
        }
        return new PrinterAckS2C(batch.batchSeq(), placed, stateFixed, skipped, List.copyOf(rejected), lastMissingItemId,
                rejected.isEmpty() ? "" : lastRejectReason);
    }

    /**
     * A redstone part was set without block updates: let it and its neighbours react as if a player had placed it
     * (wire connects, a repeater or piston looks at its input, the neighbours see the new signal).
     */
    private static void settleRedstone(ServerLevel level, BlockPos pos) {
        BlockState placed = level.getBlockState(pos);
        BlockState shaped = Block.updateFromNeighbourShapes(placed, level, pos);
        if (shaped != placed) {
            level.setBlock(pos, shaped, Block.UPDATE_ALL);
            placed = level.getBlockState(pos);
        }
        placed.updateNeighbourShapes(level, pos, Block.UPDATE_ALL);
        level.updateNeighborsAt(pos, placed.getBlock(), null);
        placed.handleNeighborChanged(level, pos, placed.getBlock(), null, false);
    }

    private record Outcome(boolean applied, boolean wasStateFix, boolean rejected, boolean mutatedInventory, String missingItemId) {
        static Outcome ok(boolean wasStateFix, boolean mutatedInventory) {
            return new Outcome(true, wasStateFix, false, mutatedInventory, null);
        }

        static Outcome skip() {
            return new Outcome(false, false, false, false, null);
        }

        static Outcome reject(String missingItemId) {
            return new Outcome(false, false, true, false, missingItemId);
        }
    }

    private static Outcome handleSameBlock(
            ServerPlayer player,
            ServerLevel level,
            BlockPos pos,
            BlockState current,
            BlockState sanitized,
            boolean creative,
            boolean allowShulkers,
            boolean effectiveStateFix
    ) {
        Block block = sanitized.getBlock();

        // Slab SINGLE -> DOUBLE upgrade
        if (block instanceof SlabBlock && current.hasProperty(SlabBlock.TYPE) && sanitized.hasProperty(SlabBlock.TYPE)) {
            SlabType curT = current.getValue(SlabBlock.TYPE);
            SlabType tgtT = sanitized.getValue(SlabBlock.TYPE);
            if (curT != SlabType.DOUBLE && tgtT == SlabType.DOUBLE) {
                Item item = block.asItem();
                if (!creative && (item == Items.AIR
                        || !ServerInventoryHelper.consumeAll(player, List.of(new Requirement(item, 1)), allowShulkers))) {
                    return Outcome.reject(item == Items.AIR ? null : BuiltInRegistries.ITEM.getKey(item).toString());
                }
                level.setBlock(pos, sanitized, PLACE_FLAGS);
                return Outcome.ok(false, !creative);
            }
            if (!creative && curT == SlabType.DOUBLE && tgtT != SlabType.DOUBLE) {
                return Outcome.skip();
            }
        }

        // Stackable count upgrades (candles, snow layers, sea pickles, turtle eggs, segmentable)
        IntegerProperty countProp = PrinterBlockRules.stackCountProperty(sanitized);
        if (countProp != null && current.hasProperty(countProp)) {
            int curC = current.getValue(countProp);
            int tgtC = sanitized.getValue(countProp);
            if (!creative && tgtC < curC) {
                return Outcome.skip();
            }
            if (tgtC > curC) {
                Item item = block.asItem();
                int delta = tgtC - curC;
                if (!creative && (item == Items.AIR
                        || !ServerInventoryHelper.consumeAll(player, List.of(new Requirement(item, delta)), allowShulkers))) {
                    return Outcome.reject(item == Items.AIR ? null : BuiltInRegistries.ITEM.getKey(item).toString());
                }
                level.setBlock(pos, sanitized, PLACE_FLAGS);
                return Outcome.ok(false, !creative);
            }
        }

        // Multiface bitcount upgrades (glow lichen, sculk vein, resin clump)
        if (block instanceof MultifaceBlock) {
            int curM = PrinterBlockRules.multifaceActiveCount(current);
            int tgtM = PrinterBlockRules.multifaceActiveCount(sanitized);
            if (!creative && tgtM < curM) return Outcome.skip();
            if (tgtM > curM) {
                Item item = block.asItem();
                int delta = tgtM - curM;
                if (!creative && (item == Items.AIR
                        || !ServerInventoryHelper.consumeAll(player, List.of(new Requirement(item, delta)), allowShulkers))) {
                    return Outcome.reject(item == Items.AIR ? null : BuiltInRegistries.ITEM.getKey(item).toString());
                }
                level.setBlock(pos, sanitized, PLACE_FLAGS);
                return Outcome.ok(false, !creative);
            }
        }

        // Pure orientation/property fix (0 items)
        if (!effectiveStateFix) return Outcome.skip();
        if (isBedBlock(sanitized)) {
            return Outcome.skip(); // never rotate a single bed half in-place
        }
        if (block instanceof DoorBlock) {
            if (!current.hasProperty(DoorBlock.HALF) || !sanitized.hasProperty(DoorBlock.HALF)
                    || current.getValue(DoorBlock.HALF) != sanitized.getValue(DoorBlock.HALF)
                    || !current.getValue(DoorBlock.FACING).equals(sanitized.getValue(DoorBlock.FACING))
                    || current.getValue(DoorBlock.HINGE) != sanitized.getValue(DoorBlock.HINGE)) {
                return Outcome.skip();
            }
            DoubleBlockHalf half = current.getValue(DoorBlock.HALF);
            BlockPos partnerPos = half == DoubleBlockHalf.LOWER ? pos.above() : pos.below();
            BlockState partnerCur = level.getBlockState(partnerPos);
            if (!partnerCur.is(block) || !partnerCur.hasProperty(DoorBlock.HALF)
                    || partnerCur.getValue(DoorBlock.HALF) == half) {
                return Outcome.skip();
            }
            level.setBlock(pos, sanitized, PLACE_FLAGS);
            if (sanitized.hasProperty(DoorBlock.OPEN) && partnerCur.hasProperty(DoorBlock.OPEN)) {
                level.setBlock(partnerPos, partnerCur.setValue(DoorBlock.OPEN, sanitized.getValue(DoorBlock.OPEN)), PLACE_FLAGS);
            }
            return Outcome.ok(true, false);
        }
        if (block instanceof DoublePlantBlock || sanitized.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
            return Outcome.skip(); // never mutate half of a double plant in-place
        }
        level.setBlock(pos, sanitized, PLACE_FLAGS);
        return Outcome.ok(true, false);
    }

    private static Outcome handleInPlaceConversion(
            ServerPlayer player,
            ServerLevel level,
            BlockPos pos,
            BlockState current,
            BlockState sanitized,
            boolean creative,
            boolean allowShulkers,
            boolean effectiveToolConv
    ) {
        Block targetBlock = sanitized.getBlock();

        // Empty flower pot -> potted plant
        if (current.getBlock() == Blocks.FLOWER_POT && targetBlock instanceof FlowerPotBlock pot && pot.getPotted() != Blocks.AIR) {
            Item plantItem = pot.getPotted().asItem();
            if (!creative && (plantItem == Items.AIR
                    || !ServerInventoryHelper.consumeAll(player, List.of(new Requirement(plantItem, 1)), allowShulkers))) {
                return Outcome.reject(plantItem == Items.AIR ? null : BuiltInRegistries.ITEM.getKey(plantItem).toString());
            }
            level.setBlock(pos, sanitized, PLACE_FLAGS);
            return Outcome.ok(false, !creative);
        }

        if (!effectiveToolConv) return Outcome.skip();

        // Unstripped log/wood -> stripped log/wood
        Block rawExpected = PrinterBlockRules.strippableToRaw().get(targetBlock);
        if (rawExpected != null && rawExpected == current.getBlock()) {
            return applyToolConversion(player, level, pos, sanitized, creative, ItemTags.AXES);
        }

        // Dirt/grass -> Farmland
        if (targetBlock == Blocks.FARMLAND && PrinterBlockRules.TILLABLE_SOURCE_BLOCKS.contains(current.getBlock())) {
            return applyToolConversion(player, level, pos, sanitized, creative, ItemTags.HOES);
        }

        // Dirt/grass -> Dirt Path
        if (targetBlock == Blocks.DIRT_PATH && PrinterBlockRules.FLATTENABLE_SOURCE_BLOCKS.contains(current.getBlock())) {
            return applyToolConversion(player, level, pos, sanitized, creative, ItemTags.SHOVELS);
        }

        return Outcome.skip();
    }

    private static Outcome applyToolConversion(
            ServerPlayer player,
            ServerLevel level,
            BlockPos pos,
            BlockState sanitized,
            boolean creative,
            TagKey<Item> toolTag
    ) {
        if (!creative) {
            ItemStack tool = ServerInventoryHelper.findTool(player.getInventory(), toolTag);
            if (tool.isEmpty()) {
                return Outcome.reject("tool:" + toolTag.location().getPath());
            }
            ServerInventoryHelper.damageTool(player, level, tool);
        }
        level.setBlock(pos, sanitized, PLACE_FLAGS);
        return Outcome.ok(false, !creative);
    }

    public static boolean isBedBlock(BlockState state) {
        return state != null && (state.getBlock() instanceof AbstractBedBlock
                || state.hasProperty(BlockStateProperties.BED_PART));
    }

    public static boolean isTwoHighBlock(BlockState state) {
        if (state == null || !state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) return false;
        if (state.getBlock() instanceof PitcherCropBlock && state.hasProperty(PitcherCropBlock.AGE)
                && state.getValue(PitcherCropBlock.AGE) == 0) {
            return false;
        }
        return true;
    }

    private static BlockState sanitizePartnerWaterlogged(BlockState partnerState, BlockState partnerCurrent, boolean creative) {
        if (!creative && partnerState.hasProperty(BlockStateProperties.WATERLOGGED)) {
            boolean src = partnerCurrent != null
                    && partnerCurrent.getFluidState().is(Fluids.WATER)
                    && partnerCurrent.getFluidState().isSource();
            return partnerState.setValue(BlockStateProperties.WATERLOGGED, src);
        }
        return partnerState;
    }

    private static boolean placeAtomicPair(
            ServerLevel level,
            BlockPos primaryPos,
            BlockState primaryState,
            BlockState oldPrimary,
            BlockPos partnerPos,
            BlockState partnerState,
            BlockState oldPartner
    ) {
        if (!level.setBlock(primaryPos, primaryState, PLACE_FLAGS)) {
            return false;
        }
        if (!level.setBlock(partnerPos, partnerState, PLACE_FLAGS)) {
            level.setBlock(primaryPos, oldPrimary, PLACE_FLAGS);
            return false;
        }
        return true;
    }

    private static void rollbackPair(
            ServerLevel level,
            BlockPos primaryPos,
            BlockState oldPrimary,
            BlockPos partnerPos,
            BlockState oldPartner
    ) {
        level.setBlock(primaryPos, oldPrimary, PLACE_FLAGS);
        level.setBlock(partnerPos, oldPartner, PLACE_FLAGS);
    }

    private record FreshPlan(List<Requirement> reqs, TagKey<Item> toolTag, String missingItemId) {}

    private static Outcome placeAndConsumeFresh(
            ServerPlayer player,
            ServerLevel level,
            BlockPos pos,
            BlockState oldState,
            BlockState sanitized,
            boolean creative,
            boolean allowShulkers,
            boolean effectiveToolConv
    ) {
        if (creative) {
            if (!level.setBlock(pos, sanitized, PLACE_FLAGS) || !level.getBlockState(pos).is(sanitized.getBlock())) {
                level.setBlock(pos, oldState, PLACE_FLAGS);
                return Outcome.reject(null);
            }
            return Outcome.ok(false, false);
        }

        FreshPlan plan = resolveFreshPlan(player, sanitized, allowShulkers, effectiveToolConv);
        if (plan == null) {
            return Outcome.reject(null);
        }
        if (plan.missingItemId != null) {
            return Outcome.reject(plan.missingItemId);
        }

        ItemStack tool = plan.toolTag != null ? ServerInventoryHelper.findTool(player.getInventory(), plan.toolTag) : ItemStack.EMPTY;
        if (plan.toolTag != null && tool.isEmpty()) {
            return Outcome.reject("tool:" + plan.toolTag.location().getPath());
        }
        if (!plan.reqs.isEmpty() && !ServerInventoryHelper.hasAll(player.getInventory(), plan.reqs, allowShulkers)) {
            Item first = plan.reqs.get(0).item();
            return Outcome.reject(BuiltInRegistries.ITEM.getKey(first).toString());
        }

        if (!level.setBlock(pos, sanitized, PLACE_FLAGS) || !level.getBlockState(pos).is(sanitized.getBlock())) {
            level.setBlock(pos, oldState, PLACE_FLAGS);
            return Outcome.reject(null);
        }

        if (!plan.reqs.isEmpty() && !ServerInventoryHelper.consumeAll(player, plan.reqs, allowShulkers)) {
            level.setBlock(pos, oldState, PLACE_FLAGS);
            Item first = plan.reqs.get(0).item();
            return Outcome.reject(BuiltInRegistries.ITEM.getKey(first).toString());
        }
        if (plan.toolTag != null) {
            ServerInventoryHelper.damageTool(player, level, tool);
        }
        return Outcome.ok(false, true);
    }

    private static FreshPlan resolveFreshPlan(
            ServerPlayer player,
            BlockState sanitized,
            boolean allowShulkers,
            boolean effectiveToolConv
    ) {
        Block block = sanitized.getBlock();

        // Double slab from air -> 2 slabs
        if (block instanceof SlabBlock && sanitized.hasProperty(SlabBlock.TYPE)
                && sanitized.getValue(SlabBlock.TYPE) == SlabType.DOUBLE) {
            Item item = block.asItem();
            if (item == Items.AIR) return null;
            return new FreshPlan(List.of(new Requirement(item, 2)), null, null);
        }

        // Potted plant from air -> 1 flower pot + 1 plant
        if (block instanceof FlowerPotBlock pot && pot.getPotted() != Blocks.AIR) {
            Item plantItem = pot.getPotted().asItem();
            if (plantItem == Items.AIR) return null;
            return new FreshPlan(List.of(new Requirement(Items.FLOWER_POT, 1), new Requirement(plantItem, 1)), null, null);
        }

        // Stackable count blocks
        IntegerProperty countProp = PrinterBlockRules.stackCountProperty(sanitized);
        if (countProp != null) {
            int count = sanitized.getValue(countProp);
            Item item = block.asItem();
            if (item == Items.AIR || count <= 0) return null;
            return new FreshPlan(List.of(new Requirement(item, count)), null, null);
        }

        // Multiface blocks
        if (block instanceof MultifaceBlock) {
            int count = Math.max(1, PrinterBlockRules.multifaceActiveCount(sanitized));
            Item item = block.asItem();
            if (item == Items.AIR) return null;
            return new FreshPlan(List.of(new Requirement(item, count)), null, null);
        }

        // Direct item first
        Item direct = block.asItem();
        if (direct != Items.AIR && ServerInventoryHelper.hasAll(player.getInventory(), List.of(new Requirement(direct, 1)), allowShulkers)) {
            return new FreshPlan(List.of(new Requirement(direct, 1)), null, null);
        }

        // Fallback tool synthesis from raw material
        if (effectiveToolConv) {
            Block rawLog = PrinterBlockRules.strippableToRaw().get(block);
            if (rawLog != null) {
                Item rawItem = rawLog.asItem();
                if (rawItem != Items.AIR && !ServerInventoryHelper.findTool(player.getInventory(), ItemTags.AXES).isEmpty()
                        && ServerInventoryHelper.hasAll(player.getInventory(), List.of(new Requirement(rawItem, 1)), allowShulkers)) {
                    return new FreshPlan(List.of(new Requirement(rawItem, 1)), ItemTags.AXES, null);
                }
            }
            if (block == Blocks.FARMLAND && !ServerInventoryHelper.findTool(player.getInventory(), ItemTags.HOES).isEmpty()
                    && ServerInventoryHelper.hasAll(player.getInventory(), List.of(new Requirement(Items.DIRT, 1)), allowShulkers)) {
                return new FreshPlan(List.of(new Requirement(Items.DIRT, 1)), ItemTags.HOES, null);
            }
            if (block == Blocks.DIRT_PATH && !ServerInventoryHelper.findTool(player.getInventory(), ItemTags.SHOVELS).isEmpty()
                    && ServerInventoryHelper.hasAll(player.getInventory(), List.of(new Requirement(Items.DIRT, 1)), allowShulkers)) {
                return new FreshPlan(List.of(new Requirement(Items.DIRT, 1)), ItemTags.SHOVELS, null);
            }
        }

        return new FreshPlan(List.of(), null, direct == Items.AIR ? null : BuiltInRegistries.ITEM.getKey(direct).toString());
    }

    private static boolean canReplacePartner(
            ServerPlayer player, ServerLevel level, BlockPos partnerPos, BlockState partnerState, boolean creative
    ) {
        if (!level.isInWorldBounds(partnerPos) || !level.isLoaded(partnerPos)) return false;
        if (!level.mayInteract(player, partnerPos)) return false;
        BlockState cur = level.getBlockState(partnerPos);
        if (!cur.isAir() && !cur.canBeReplaced()) return false;
        if (!creative && cur.getFluidState().isSource()) return false;
        return partnerState.getCollisionShape(level, partnerPos).isEmpty()
                || level.isUnobstructed(partnerState, partnerPos, CollisionContext.of(player));
    }

    private static void applySignText(
            ServerLevel level, BlockPos pos, BlockState state, SignPayload signData, boolean creative
    ) {
        if (!(level.getBlockEntity(pos) instanceof SignBlockEntity signBe)) return;
        SignText front = buildSignText(signData.frontLines(), signData.frontColorId(), signData.frontGlowing(), creative);
        SignText back = buildSignText(signData.backLines(), signData.backColorId(), signData.backGlowing(), creative);
        signBe.setText(front, SignTextSlot.FRONT);
        signBe.setText(back, SignTextSlot.BACK);
        signBe.setChanged();
        level.sendBlockUpdated(pos, state, state, Block.UPDATE_CLIENTS);
    }

    private static SignText buildSignText(List<String> lines, int colorId, boolean glowing, boolean creative) {
        List<Component> comps = new ArrayList<>(4);
        for (int i = 0; i < 4; i++) {
            String s = lines != null && i < lines.size() && lines.get(i) != null ? lines.get(i) : "";
            comps.add(Component.literal(s));
        }
        DyeColor color = (creative && colorId >= 0) ? DyeColor.byId(colorId) : DyeColor.BLACK;
        boolean glow = creative && glowing;
        return new SignText(comps, comps, color, glow);
    }

    /**
     * Computes exact survival item requirements for client-side pre-filtering and per-batch stock budgeting.
     * Returns {@code null} when placement is not possible (e.g. missing required tool or non-matching block),
     * or an empty list when placement/fix is free (0 items).
     */
    public static List<Requirement> requirementsForClient(
            net.minecraft.client.player.LocalPlayer player,
            BlockState sanitized,
            BlockState current,
            boolean allowToolConv,
            java.util.Map<Item, Integer> availableCounts
    ) {
        if (player == null || player.hasInfiniteMaterials()) return List.of();
        Block block = sanitized.getBlock();
        var inv = player.getInventory();

        if (current.getBlock() == block) {
            if (block instanceof SlabBlock && current.hasProperty(SlabBlock.TYPE) && sanitized.hasProperty(SlabBlock.TYPE)
                    && current.getValue(SlabBlock.TYPE) != SlabType.DOUBLE
                    && sanitized.getValue(SlabBlock.TYPE) == SlabType.DOUBLE) {
                Item item = block.asItem();
                return item == Items.AIR ? null : List.of(new Requirement(item, 1));
            }
            IntegerProperty cp = PrinterBlockRules.stackCountProperty(sanitized);
            if (cp != null && current.hasProperty(cp)) {
                int delta = sanitized.getValue(cp) - current.getValue(cp);
                if (delta > 0) {
                    Item item = block.asItem();
                    return item == Items.AIR ? null : List.of(new Requirement(item, delta));
                }
            }
            if (block instanceof MultifaceBlock) {
                int delta = PrinterBlockRules.multifaceActiveCount(sanitized) - PrinterBlockRules.multifaceActiveCount(current);
                if (delta > 0) {
                    Item item = block.asItem();
                    return item == Items.AIR ? null : List.of(new Requirement(item, delta));
                }
            }
            return List.of(); // pure orientation/state fix is free
        }

        if (!current.isAir() && !current.canBeReplaced()) {
            if (current.getBlock() == Blocks.FLOWER_POT && block instanceof FlowerPotBlock pot && pot.getPotted() != Blocks.AIR) {
                Item plant = pot.getPotted().asItem();
                return plant == Items.AIR ? null : List.of(new Requirement(plant, 1));
            }
            if (!allowToolConv) return null;
            Block raw = PrinterBlockRules.strippableToRaw().get(block);
            if (raw != null && raw == current.getBlock()) {
                return !ServerInventoryHelper.findTool(inv, ItemTags.AXES).isEmpty() ? List.of() : null;
            }
            if (block == Blocks.FARMLAND && PrinterBlockRules.TILLABLE_SOURCE_BLOCKS.contains(current.getBlock())) {
                return !ServerInventoryHelper.findTool(inv, ItemTags.HOES).isEmpty() ? List.of() : null;
            }
            if (block == Blocks.DIRT_PATH && PrinterBlockRules.FLATTENABLE_SOURCE_BLOCKS.contains(current.getBlock())) {
                return !ServerInventoryHelper.findTool(inv, ItemTags.SHOVELS).isEmpty() ? List.of() : null;
            }
            return null;
        }

        if (block instanceof SlabBlock && sanitized.hasProperty(SlabBlock.TYPE)
                && sanitized.getValue(SlabBlock.TYPE) == SlabType.DOUBLE) {
            Item item = block.asItem();
            return item == Items.AIR ? null : List.of(new Requirement(item, 2));
        }
        if (block instanceof FlowerPotBlock pot && pot.getPotted() != Blocks.AIR) {
            Item plant = pot.getPotted().asItem();
            return plant == Items.AIR ? null : List.of(new Requirement(Items.FLOWER_POT, 1), new Requirement(plant, 1));
        }
        IntegerProperty cp = PrinterBlockRules.stackCountProperty(sanitized);
        if (cp != null) {
            Item item = block.asItem();
            int count = sanitized.getValue(cp);
            return (item == Items.AIR || count <= 0) ? null : List.of(new Requirement(item, count));
        }
        if (block instanceof MultifaceBlock) {
            Item item = block.asItem();
            int count = Math.max(1, PrinterBlockRules.multifaceActiveCount(sanitized));
            return item == Items.AIR ? null : List.of(new Requirement(item, count));
        }

        Item direct = block.asItem();
        if (direct != Items.AIR && availableCounts.getOrDefault(direct, 0) >= 1) {
            return List.of(new Requirement(direct, 1));
        }
        if (allowToolConv) {
            Block raw = PrinterBlockRules.strippableToRaw().get(block);
            if (raw != null && raw.asItem() != Items.AIR
                    && !ServerInventoryHelper.findTool(inv, ItemTags.AXES).isEmpty()
                    && availableCounts.getOrDefault(raw.asItem(), 0) >= 1) {
                return List.of(new Requirement(raw.asItem(), 1));
            }
            if (block == Blocks.FARMLAND && !ServerInventoryHelper.findTool(inv, ItemTags.HOES).isEmpty()) {
                return List.of(new Requirement(Items.DIRT, 1));
            }
            if (block == Blocks.DIRT_PATH && !ServerInventoryHelper.findTool(inv, ItemTags.SHOVELS).isEmpty()) {
                return List.of(new Requirement(Items.DIRT, 1));
            }
        }
        return direct == Items.AIR ? null : List.of(new Requirement(direct, 1));
    }

    /**
     * Checks client-side whether the player inventory holds the items/tools required for a fresh placement.
     * Used by {@link LiskovPrinterClient} to avoid sending doomed placement entries.
     */
    public static boolean clientHasMaterials(
            net.minecraft.client.player.LocalPlayer player,
            BlockState sanitized,
            BlockState current,
            boolean allowShulkers,
            boolean allowToolConv
    ) {
        if (player == null || player.hasInfiniteMaterials()) return true;
        var counts = ServerInventoryHelper.snapshotCounts(player.getInventory(), allowShulkers);
        List<Requirement> reqs = requirementsForClient(player, sanitized, current, allowToolConv, counts);
        if (reqs == null) return false;
        for (Requirement r : reqs) {
            if (counts.getOrDefault(r.item(), 0) < r.count()) return false;
        }
        return true;
    }
}
