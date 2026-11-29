package dev.liskov.net.printer;

import dev.liskov.core.printer.PrinterConfig;
import dev.liskov.core.printer.PrinterWireConstants;
import dev.liskov.net.printer.PrinterPayloads.PlacementEntry;
import dev.liskov.net.printer.PrinterPayloads.PrinterAckS2C;
import dev.liskov.net.printer.PrinterPayloads.PrinterBatchC2S;
import dev.liskov.net.printer.PrinterPayloads.SignPayload;
import dev.liskov.net.printer.ServerInventoryHelper.Requirement;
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
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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
            return new PrinterAckS2C(batch == null ? 0 : batch.batchSeq(), 0, 0, 0, List.of(), "");
        }
        if (player.isSpectator() || !player.mayBuild()) {
            return new PrinterAckS2C(batch.batchSeq(), 0, 0, batch.entries().size(), List.of(), "");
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
        List<Long> rejected = new ArrayList<>();

        for (PlacementEntry entry : batch.entries()) {
            if (placed + stateFixed >= remainingBudget) {
                skipped++;
                continue;
            }
            int palIdx = entry.paletteIndex();
            if (palIdx < 0 || palIdx >= decodedPalette.size()) {
                rejected.add(entry.packedPos());
                continue;
            }
            BlockState rawTarget = decodedPalette.get(palIdx);
            if (rawTarget == null) {
                rejected.add(entry.packedPos());
                continue;
            }

            BlockPos pos = BlockPos.of(entry.packedPos());
            if (!level.isInWorldBounds(pos) || !level.isLoaded(pos)) {
                rejected.add(entry.packedPos());
                continue;
            }
            if (player.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos)) > maxReachSq) {
                rejected.add(entry.packedPos());
                continue;
            }
            if (!level.mayInteract(player, pos)) {
                rejected.add(entry.packedPos());
                continue;
            }

            BlockState current = level.getBlockState(pos);
            BlockState sanitized = PrinterBlockRules.sanitizeTargetState(rawTarget, current, creative, level, pos);
            if (sanitized == null) {
                rejected.add(entry.packedPos());
                continue;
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
                    if (sameOut.wasStateFix) stateFixed++;
                    else placed++;
                    if (effectiveSignCopy && entry.signData() != null) {
                        applySignText(level, pos, sanitized, entry.signData(), creative);
                    }
                    lastSoundPos = pos;
                    lastSoundState = sanitized;
                } else if (sameOut.rejected) {
                    rejected.add(entry.packedPos());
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
                } else {
                    skipped++;
                }
                continue;
            }

            // ------------------------------------------------------------------ Case C: Fresh placement into air/replaceable
            if (current.getFluidState().isSource() && !replaceFluids) {
                rejected.add(entry.packedPos());
                continue;
            }
            if (targetBlock instanceof FallingBlock) {
                BlockState below = level.getBlockState(pos.below());
                if (below.isAir() || below.canBeReplaced()) {
                    rejected.add(entry.packedPos());
                    continue;
                }
            }
            if (!sanitized.canSurvive(level, pos)) {
                rejected.add(entry.packedPos());
                continue;
            }
            if (!effectiveAirPlace && !PrinterBlockRules.hasAnySolidNeighbor(level, pos, null)) {
                rejected.add(entry.packedPos());
                continue;
            }
            if (!sanitized.getCollisionShape(level, pos).isEmpty()
                    && !level.isUnobstructed(sanitized, pos, CollisionContext.of(player))) {
                rejected.add(entry.packedPos());
                continue;
            }

            // Atomic Multi-Blocks: Doors, Double Plants, Beds
            if (targetBlock instanceof DoorBlock || targetBlock instanceof DoublePlantBlock) {
                if (sanitized.hasProperty(DoorBlock.HALF) && sanitized.getValue(DoorBlock.HALF) != DoubleBlockHalf.LOWER) {
                    skipped++;
                    continue;
                }
                BlockPos topPos = pos.above();
                if (!canReplacePartner(player, level, topPos, sanitized, creative)) {
                    rejected.add(entry.packedPos());
                    continue;
                }
                Item item = targetBlock.asItem();
                if (!creative && (item == Items.AIR
                        || !ServerInventoryHelper.consumeAll(player, List.of(new Requirement(item, 1)), allowShulkers))) {
                    if (item != Items.AIR) lastMissingItemId = BuiltInRegistries.ITEM.getKey(item).toString();
                    rejected.add(entry.packedPos());
                    continue;
                }
                if (!creative) inventoryMutated = true;
                BlockState upper = sanitized.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
                level.setBlock(pos, sanitized, PLACE_FLAGS);
                level.setBlock(topPos, upper, PLACE_FLAGS);
                placed++;
                lastSoundPos = pos;
                lastSoundState = sanitized;
                continue;
            }

            if (targetBlock instanceof BedBlock) {
                if (sanitized.hasProperty(BedBlock.PART) && sanitized.getValue(BedBlock.PART) != BedPart.FOOT) {
                    skipped++;
                    continue;
                }
                Direction facing = sanitized.getValue(BedBlock.FACING);
                BlockPos headPos = pos.relative(facing);
                BlockState headState = sanitized.setValue(BedBlock.PART, BedPart.HEAD);
                if (!canReplacePartner(player, level, headPos, headState, creative)) {
                    rejected.add(entry.packedPos());
                    continue;
                }
                Item item = targetBlock.asItem();
                if (!creative && (item == Items.AIR
                        || !ServerInventoryHelper.consumeAll(player, List.of(new Requirement(item, 1)), allowShulkers))) {
                    if (item != Items.AIR) lastMissingItemId = BuiltInRegistries.ITEM.getKey(item).toString();
                    rejected.add(entry.packedPos());
                    continue;
                }
                if (!creative) inventoryMutated = true;
                level.setBlock(pos, sanitized, PLACE_FLAGS);
                level.setBlock(headPos, headState, PLACE_FLAGS);
                placed++;
                lastSoundPos = pos;
                lastSoundState = sanitized;
                continue;
            }

            // Standard / Double Slab / Potted Plant / Stackable / Tool-synthesized fresh placement
            Outcome freshOut = consumeForFreshPlacement(player, level, sanitized, creative, allowShulkers, effectiveToolConv);
            if (freshOut.mutatedInventory) inventoryMutated = true;
            if (freshOut.missingItemId != null) lastMissingItemId = freshOut.missingItemId;
            if (!freshOut.applied) {
                rejected.add(entry.packedPos());
                continue;
            }

            level.setBlock(pos, sanitized, PLACE_FLAGS);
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
            SoundType st = lastSoundState.getSoundType();
            level.playSound(
                    null,
                    lastSoundPos,
                    st.getPlaceSound(),
                    SoundSource.BLOCKS,
                    (st.getVolume() + 1.0F) / 2.0F,
                    st.getPitch() * 0.8F
            );
        }
        return new PrinterAckS2C(batch.batchSeq(), placed, stateFixed, skipped, List.copyOf(rejected), lastMissingItemId);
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
        if (block instanceof DoorBlock || block instanceof DoublePlantBlock) {
            if (current.hasProperty(DoorBlock.HALF) && sanitized.hasProperty(DoorBlock.HALF)
                    && current.getValue(DoorBlock.HALF) != sanitized.getValue(DoorBlock.HALF)) {
                return Outcome.skip();
            }
        }
        if (block instanceof BedBlock) {
            if (current.hasProperty(BedBlock.PART) && sanitized.hasProperty(BedBlock.PART)
                    && current.getValue(BedBlock.PART) != sanitized.getValue(BedBlock.PART)) {
                return Outcome.skip();
            }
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

    private static Outcome consumeForFreshPlacement(
            ServerPlayer player,
            ServerLevel level,
            BlockState sanitized,
            boolean creative,
            boolean allowShulkers,
            boolean effectiveToolConv
    ) {
        if (creative) return Outcome.ok(false, false);
        Block block = sanitized.getBlock();

        // Double slab from air -> 2 slabs
        if (block instanceof SlabBlock && sanitized.hasProperty(SlabBlock.TYPE)
                && sanitized.getValue(SlabBlock.TYPE) == SlabType.DOUBLE) {
            Item item = block.asItem();
            if (item != Items.AIR && ServerInventoryHelper.consumeAll(player, List.of(new Requirement(item, 2)), allowShulkers)) {
                return Outcome.ok(false, true);
            }
            return Outcome.reject(item == Items.AIR ? null : BuiltInRegistries.ITEM.getKey(item).toString());
        }

        // Potted plant from air -> 1 flower pot + 1 plant
        if (block instanceof FlowerPotBlock pot && pot.getPotted() != Blocks.AIR) {
            Item plantItem = pot.getPotted().asItem();
            if (plantItem != Items.AIR) {
                List<Requirement> reqs = List.of(new Requirement(Items.FLOWER_POT, 1), new Requirement(plantItem, 1));
                if (ServerInventoryHelper.consumeAll(player, reqs, allowShulkers)) {
                    return Outcome.ok(false, true);
                }
                return Outcome.reject(BuiltInRegistries.ITEM.getKey(plantItem).toString());
            }
        }

        // Stackable count blocks
        IntegerProperty countProp = PrinterBlockRules.stackCountProperty(sanitized);
        if (countProp != null) {
            int count = sanitized.getValue(countProp);
            Item item = block.asItem();
            if (item != Items.AIR && count > 0
                    && ServerInventoryHelper.consumeAll(player, List.of(new Requirement(item, count)), allowShulkers)) {
                return Outcome.ok(false, true);
            }
            return Outcome.reject(item == Items.AIR ? null : BuiltInRegistries.ITEM.getKey(item).toString());
        }

        // Multiface blocks
        if (block instanceof MultifaceBlock) {
            int count = Math.max(1, PrinterBlockRules.multifaceActiveCount(sanitized));
            Item item = block.asItem();
            if (item != Items.AIR
                    && ServerInventoryHelper.consumeAll(player, List.of(new Requirement(item, count)), allowShulkers)) {
                return Outcome.ok(false, true);
            }
            return Outcome.reject(item == Items.AIR ? null : BuiltInRegistries.ITEM.getKey(item).toString());
        }

        // Direct item first
        Item direct = block.asItem();
        if (direct != Items.AIR
                && ServerInventoryHelper.consumeAll(player, List.of(new Requirement(direct, 1)), allowShulkers)) {
            return Outcome.ok(false, true);
        }

        // Fallback tool synthesis from raw material
        if (effectiveToolConv) {
            Block rawLog = PrinterBlockRules.strippableToRaw().get(block);
            if (rawLog != null) {
                Item rawItem = rawLog.asItem();
                ItemStack axe = ServerInventoryHelper.findTool(player.getInventory(), ItemTags.AXES);
                if (rawItem != Items.AIR && !axe.isEmpty()
                        && ServerInventoryHelper.consumeAll(player, List.of(new Requirement(rawItem, 1)), allowShulkers)) {
                    ServerInventoryHelper.damageTool(player, level, axe);
                    return Outcome.ok(false, true);
                }
            }
            if (block == Blocks.FARMLAND) {
                ItemStack hoe = ServerInventoryHelper.findTool(player.getInventory(), ItemTags.HOES);
                if (!hoe.isEmpty()
                        && ServerInventoryHelper.consumeAll(player, List.of(new Requirement(Items.DIRT, 1)), allowShulkers)) {
                    ServerInventoryHelper.damageTool(player, level, hoe);
                    return Outcome.ok(false, true);
                }
            }
            if (block == Blocks.DIRT_PATH) {
                ItemStack shovel = ServerInventoryHelper.findTool(player.getInventory(), ItemTags.SHOVELS);
                if (!shovel.isEmpty()
                        && ServerInventoryHelper.consumeAll(player, List.of(new Requirement(Items.DIRT, 1)), allowShulkers)) {
                    ServerInventoryHelper.damageTool(player, level, shovel);
                    return Outcome.ok(false, true);
                }
            }
        }

        return Outcome.reject(direct == Items.AIR ? null : BuiltInRegistries.ITEM.getKey(direct).toString());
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
        Block block = sanitized.getBlock();
        var inv = player.getInventory();

        if (current.getBlock() == block) {
            if (block instanceof SlabBlock && current.hasProperty(SlabBlock.TYPE) && sanitized.hasProperty(SlabBlock.TYPE)
                    && current.getValue(SlabBlock.TYPE) != SlabType.DOUBLE
                    && sanitized.getValue(SlabBlock.TYPE) == SlabType.DOUBLE) {
                Item item = block.asItem();
                return item != Items.AIR && ServerInventoryHelper.hasAll(inv, List.of(new Requirement(item, 1)), allowShulkers);
            }
            IntegerProperty cp = PrinterBlockRules.stackCountProperty(sanitized);
            if (cp != null && current.hasProperty(cp)) {
                int delta = sanitized.getValue(cp) - current.getValue(cp);
                if (delta > 0) {
                    Item item = block.asItem();
                    return item != Items.AIR && ServerInventoryHelper.hasAll(inv, List.of(new Requirement(item, delta)), allowShulkers);
                }
            }
            if (block instanceof MultifaceBlock) {
                int delta = PrinterBlockRules.multifaceActiveCount(sanitized) - PrinterBlockRules.multifaceActiveCount(current);
                if (delta > 0) {
                    Item item = block.asItem();
                    return item != Items.AIR && ServerInventoryHelper.hasAll(inv, List.of(new Requirement(item, delta)), allowShulkers);
                }
            }
            return true; // pure orientation/state fix is free
        }

        if (!current.isAir() && !current.canBeReplaced()) {
            if (current.getBlock() == Blocks.FLOWER_POT && block instanceof FlowerPotBlock pot && pot.getPotted() != Blocks.AIR) {
                Item plant = pot.getPotted().asItem();
                return plant != Items.AIR && ServerInventoryHelper.hasAll(inv, List.of(new Requirement(plant, 1)), allowShulkers);
            }
            if (!allowToolConv) return false;
            Block raw = PrinterBlockRules.strippableToRaw().get(block);
            if (raw != null && raw == current.getBlock()) {
                return !ServerInventoryHelper.findTool(inv, ItemTags.AXES).isEmpty();
            }
            if (block == Blocks.FARMLAND && PrinterBlockRules.TILLABLE_SOURCE_BLOCKS.contains(current.getBlock())) {
                return !ServerInventoryHelper.findTool(inv, ItemTags.HOES).isEmpty();
            }
            if (block == Blocks.DIRT_PATH && PrinterBlockRules.FLATTENABLE_SOURCE_BLOCKS.contains(current.getBlock())) {
                return !ServerInventoryHelper.findTool(inv, ItemTags.SHOVELS).isEmpty();
            }
            return false;
        }

        if (block instanceof SlabBlock && sanitized.hasProperty(SlabBlock.TYPE)
                && sanitized.getValue(SlabBlock.TYPE) == SlabType.DOUBLE) {
            Item item = block.asItem();
            return item != Items.AIR && ServerInventoryHelper.hasAll(inv, List.of(new Requirement(item, 2)), allowShulkers);
        }
        if (block instanceof FlowerPotBlock pot && pot.getPotted() != Blocks.AIR) {
            Item plant = pot.getPotted().asItem();
            return plant != Items.AIR && ServerInventoryHelper.hasAll(
                    inv, List.of(new Requirement(Items.FLOWER_POT, 1), new Requirement(plant, 1)), allowShulkers);
        }
        IntegerProperty cp = PrinterBlockRules.stackCountProperty(sanitized);
        if (cp != null) {
            Item item = block.asItem();
            return item != Items.AIR && ServerInventoryHelper.hasAll(
                    inv, List.of(new Requirement(item, sanitized.getValue(cp))), allowShulkers);
        }
        if (block instanceof MultifaceBlock) {
            Item item = block.asItem();
            int count = Math.max(1, PrinterBlockRules.multifaceActiveCount(sanitized));
            return item != Items.AIR && ServerInventoryHelper.hasAll(inv, List.of(new Requirement(item, count)), allowShulkers);
        }

        Item direct = block.asItem();
        if (direct != Items.AIR && ServerInventoryHelper.hasAll(inv, List.of(new Requirement(direct, 1)), allowShulkers)) {
            return true;
        }
        if (allowToolConv) {
            Block raw = PrinterBlockRules.strippableToRaw().get(block);
            if (raw != null && raw.asItem() != Items.AIR
                    && !ServerInventoryHelper.findTool(inv, ItemTags.AXES).isEmpty()
                    && ServerInventoryHelper.hasAll(inv, List.of(new Requirement(raw.asItem(), 1)), allowShulkers)) {
                return true;
            }
            if (block == Blocks.FARMLAND && !ServerInventoryHelper.findTool(inv, ItemTags.HOES).isEmpty()) {
                return ServerInventoryHelper.hasAll(inv, List.of(new Requirement(Items.DIRT, 1)), allowShulkers);
            }
            if (block == Blocks.DIRT_PATH && !ServerInventoryHelper.findTool(inv, ItemTags.SHOVELS).isEmpty()) {
                return ServerInventoryHelper.hasAll(inv, List.of(new Requirement(Items.DIRT, 1)), allowShulkers);
            }
        }
        return false;
    }
}
