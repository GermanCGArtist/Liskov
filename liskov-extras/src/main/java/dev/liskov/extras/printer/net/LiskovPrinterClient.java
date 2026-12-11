package dev.liskov.extras.printer.net;

import dev.liskov.extras.printer.core.PrinterWireConstants;
import dev.liskov.extras.printer.net.PrinterPayloads.PlacementEntry;
import dev.liskov.extras.printer.net.PrinterPayloads.PrinterAckS2C;
import dev.liskov.extras.printer.net.PrinterPayloads.PrinterBatchC2S;
import dev.liskov.extras.printer.net.PrinterPayloads.PrinterCapsS2C;
import dev.liskov.extras.printer.net.PrinterPayloads.SignPayload;
import dev.liskov.extras.printer.net.ServerInventoryHelper.Requirement;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Client-side controller and public Java API for Liskov's Server-Side Litematica Printer.
 * <p>
 * Defaults to {@code enabled = false} per client so each player/bot activates or deactivates
 * server-side printing independently (falling back cleanly to vanilla {@code litematica_printer} when OFF).
 */
public final class LiskovPrinterClient {
    private static final LiskovPrinterClient INSTANCE = new LiskovPrinterClient();
    private static final long IN_FLIGHT_TICKS = 6L;
    private static final long REJECT_COOLDOWN_TICKS = 20L;

    private boolean networkingRegistered;
    private volatile Runnable onConfigChanged;
    private volatile PrinterCapsS2C serverCaps;

    // Per-client user settings (persisted in liskov.json via onConfigChanged)
    private volatile boolean enabled = false;
    private volatile int blocksPerTick = 16;
    private volatile double reach = 6.0;
    private volatile boolean usePrinterModRange = false;
    private volatile boolean fixWrongStates = true;
    private volatile boolean redstoneSafe = true;
    private volatile boolean copySignText = true;
    private volatile boolean showHudPill = true;

    // Litematica Printer style controls (own copy, so litematica_printer is optional)
    private volatile boolean printingMode = false;
    private volatile boolean printKeyHeld = false;
    private volatile boolean printInAir = false;
    private volatile boolean replaceFluids = true;
    private volatile boolean stripLogs = true;
    private volatile boolean interactBlocks = true;

    // Runtime scanning state
    private final AtomicInteger batchSeq = new AtomicInteger(1);
    private final Map<Long, Long> inFlightUntilTick = new ConcurrentHashMap<>();
    private final Map<Long, Long> rejectedUntilTick = new ConcurrentHashMap<>();
    private long lastScannedGameTime = Long.MIN_VALUE;
    private Level lastLevel;
    private int lastInventoryTimesChanged = Integer.MIN_VALUE;
    private int lastShulkerContentHash = 0;

    // Telemetry
    private final Deque<RateSample> recentSamples = new ArrayDeque<>();
    private volatile long sessionPlaced;
    private volatile long sessionFixed;
    private volatile String lastMissingItem = "";
    private volatile long lastMissingAtMs = 0L;
    private volatile String lastRejectReason = "";
    private volatile int lastRejectCount = 0;
    private volatile long lastRejectAtMs = 0L;
    private volatile int lastCandidates = -1;
    private volatile long lastScanAtMs = 0L;

    private record RateSample(long timeMs, int count) {}

    private record Candidate(
            BlockPos pos,
            BlockPos partnerPos,
            BlockState targetState,
            boolean supportFirst,
            double distSq,
            SignPayload signData
    ) {}

    private LiskovPrinterClient() {}

    public static LiskovPrinterClient get() {
        return INSTANCE;
    }

    public synchronized void initClientNetworking() {
        if (networkingRegistered) return;
        networkingRegistered = true;

        ClientPlayNetworking.registerGlobalReceiver(PrinterCapsS2C.TYPE, (payload, context) ->
                context.client().execute(() -> this.serverCaps = payload));

        ClientPlayNetworking.registerGlobalReceiver(PrinterAckS2C.TYPE, (payload, context) ->
                context.client().execute(() -> handleAck(payload)));

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            serverCaps = null;
            inFlightUntilTick.clear();
            rejectedUntilTick.clear();
            lastScannedGameTime = Long.MIN_VALUE;
            lastLevel = null;
            lastInventoryTimesChanged = Integer.MIN_VALUE;
            lastShulkerContentHash = 0;
            synchronized (recentSamples) {
                recentSamples.clear();
            }
            lastMissingItem = "";
            lastMissingAtMs = 0L;
        });
    }

    public void setOnConfigChanged(Runnable callback) {
        this.onConfigChanged = callback;
    }

    public void applyPersistedSettings(
            boolean enabled,
            int blocksPerTick,
            double reach,
            boolean usePrinterModRange,
            boolean fixWrongStates,
            boolean copySignText,
            boolean showHudPill,
            boolean redstoneSafe
    ) {
        this.redstoneSafe = redstoneSafe;
        this.enabled = enabled;
        this.blocksPerTick = Math.max(1, Math.min(256, blocksPerTick));
        this.reach = Math.max(1.0, Math.min(32.0, reach));
        this.usePrinterModRange = usePrinterModRange;
        this.fixWrongStates = fixWrongStates;
        this.copySignText = copySignText;
        this.showHudPill = showHudPill;
    }

    /** Restores the Litematica Printer style controls saved in printer.json. */
    public void applyPersistedControls(
            boolean printingMode,
            boolean printInAir,
            boolean replaceFluids,
            boolean stripLogs,
            boolean interactBlocks
    ) {
        this.printingMode = printingMode;
        this.printInAir = printInAir;
        this.replaceFluids = replaceFluids;
        this.stripLogs = stripLogs;
        this.interactBlocks = interactBlocks;
    }

    private void notifyChanged() {
        Runnable cb = this.onConfigChanged;
        if (cb != null) {
            try { cb.run(); } catch (Throwable ignored) {}
        }
    }

    // ------------------------------------------------------------------ Public API

    public boolean isEnabled() { return enabled; }

    public void setEnabled(boolean enabled) {
        if (this.enabled == enabled) return;
        this.enabled = enabled;
        if (!enabled) {
            inFlightUntilTick.clear();
            rejectedUntilTick.clear();
        }
        notifyChanged();
    }

    public boolean toggle() {
        setEnabled(!enabled);
        return enabled;
    }

    public int blocksPerTick() { return blocksPerTick; }

    public void setBlocksPerTick(int blocksPerTick) {
        int clamped = Math.max(1, Math.min(256, blocksPerTick));
        if (this.blocksPerTick != clamped) {
            this.blocksPerTick = clamped;
            notifyChanged();
        }
    }

    public double reach() { return reach; }

    public void setReach(double reach) {
        double clamped = Math.max(1.0, Math.min(32.0, reach));
        if (Double.compare(this.reach, clamped) != 0) {
            this.reach = clamped;
            notifyChanged();
        }
    }

    public boolean usePrinterModRange() { return usePrinterModRange; }

    public void setUsePrinterModRange(boolean v) {
        if (this.usePrinterModRange != v) {
            this.usePrinterModRange = v;
            notifyChanged();
        }
    }

    public boolean fixWrongStates() { return fixWrongStates; }

    public void setFixWrongStates(boolean v) {
        if (this.fixWrongStates != v) {
            this.fixWrongStates = v;
            notifyChanged();
        }
    }

    public boolean redstoneSafe() { return redstoneSafe; }

    public void setRedstoneSafe(boolean v) {
        if (this.redstoneSafe != v) {
            this.redstoneSafe = v;
            notifyChanged();
        }
    }

    public boolean copySignText() { return copySignText; }

    public void setCopySignText(boolean v) {
        if (this.copySignText != v) {
            this.copySignText = v;
            notifyChanged();
        }
    }

    public boolean showHudPill() { return showHudPill; }

    public void setShowHudPill(boolean v) {
        if (this.showHudPill != v) {
            this.showHudPill = v;
            notifyChanged();
        }
    }

    // ------------------------------------------------------------------ Litematica Printer style controls

    /** Printing mode: prints continuously while on (Litematica Printer's "printingMode", toggled with Caps Lock). */
    public boolean printingMode() { return printingMode; }

    public void setPrintingMode(boolean v) {
        if (this.printingMode != v) {
            this.printingMode = v;
            notifyChanged();
        }
    }

    public boolean togglePrintingMode() {
        setPrintingMode(!printingMode);
        return printingMode;
    }

    /** Set every tick from the "Print" key (hold to print, like Litematica Printer's V). */
    public void setPrintKeyHeld(boolean held) { this.printKeyHeld = held; }

    public boolean printKeyHeld() { return printKeyHeld; }

    public boolean printInAir() { return printInAir; }

    public void setPrintInAir(boolean v) {
        if (this.printInAir != v) {
            this.printInAir = v;
            notifyChanged();
        }
    }

    public boolean replaceFluids() { return replaceFluids; }

    public void setReplaceFluids(boolean v) {
        if (this.replaceFluids != v) {
            this.replaceFluids = v;
            notifyChanged();
        }
    }

    public boolean stripLogs() { return stripLogs; }

    public void setStripLogs(boolean v) {
        if (this.stripLogs != v) {
            this.stripLogs = v;
            notifyChanged();
        }
    }

    public boolean interactBlocks() { return interactBlocks; }

    public void setInteractBlocks(boolean v) {
        if (this.interactBlocks != v) {
            this.interactBlocks = v;
            notifyChanged();
        }
    }

    /** True when the settings come from an installed Litematica Printer instead of Liskov's own. */
    public boolean followsPrinterMod() {
        return usePrinterModRange && LitematicaPrinterBridge.isPrinterModLoaded();
    }

    public boolean effectivePrintInAir() {
        return followsPrinterMod() ? LitematicaPrinterBridge.getPrinterModAirPlace() : printInAir;
    }

    public boolean effectiveReplaceFluids() {
        return followsPrinterMod() ? LitematicaPrinterBridge.getPrinterModReplaceFluids() : replaceFluids;
    }

    public boolean effectiveStripLogs() {
        return followsPrinterMod() ? LitematicaPrinterBridge.getPrinterModStripLogs() : stripLogs;
    }

    public boolean effectiveInteractBlocks() {
        return followsPrinterMod() ? LitematicaPrinterBridge.getPrinterModInteractBlocks() : interactBlocks;
    }

    /**
     * Whether the player asked to print right now: Liskov's printing mode or held Print key, or
     * Litematica Printer's own printing mode / Print hotkey when that mod is installed.
     */
    public boolean isPrintTriggered() {
        return printingMode || printKeyHeld || LitematicaPrinterBridge.isPrinterHotkeysActive();
    }

    public PrinterCapsS2C serverCaps() { return serverCaps; }

    public boolean isServerSupported() { return serverCaps != null; }

    public boolean isServerAllowed() {
        PrinterCapsS2C caps = serverCaps;
        return caps != null && caps.serverEnabled() && caps.playerAllowed();
    }

    public boolean isEffectivelyActive() {
        return enabled && isServerAllowed() && ClientPlayNetworking.canSend(PrinterBatchC2S.TYPE);
    }

    public boolean isActivelyPrintingNow() {
        return isEffectivelyActive()
                && isPrintTriggered()
                && PrinterSchematics.current() != null;
    }

    public int effectiveMaxBlocksPerTick() {
        PrinterCapsS2C caps = serverCaps;
        return caps == null ? blocksPerTick : Math.min(blocksPerTick, caps.maxBlocksPerTick());
    }

    public double effectiveReach() {
        double base = followsPrinterMod() ? LitematicaPrinterBridge.getPrinterModRange() : reach;
        PrinterCapsS2C caps = serverCaps;
        return caps == null ? base : Math.min(base, caps.maxReach());
    }

    public long sessionPlaced() { return sessionPlaced; }
    public long sessionFixed() { return sessionFixed; }
    public String lastMissingItem() { return lastMissingItem; }
    /** Why the server refused blocks last (spawn protection, reach, ...), or "" if it has not. */
    public String lastRejectReason() { return lastRejectReason; }
    public int lastRejectCount() { return lastRejectCount; }
    public long lastRejectAgeMs() { return lastRejectAtMs == 0L ? Long.MAX_VALUE : (System.currentTimeMillis() - lastRejectAtMs); }

    /** Blocks in reach that differ from the schematic and could be sent at the last scan; -1 before any scan. */
    public int lastCandidates() { return System.currentTimeMillis() - lastScanAtMs > 1500L ? -1 : lastCandidates; }

    public long lastMissingAgeMs() { return lastMissingAtMs == 0L ? Long.MAX_VALUE : (System.currentTimeMillis() - lastMissingAtMs); }

    public int blocksPerSecond() {
        long cutoff = System.currentTimeMillis() - 1000L;
        synchronized (recentSamples) {
            while (!recentSamples.isEmpty() && recentSamples.peekFirst().timeMs < cutoff) {
                recentSamples.removeFirst();
            }
            int sum = 0;
            for (RateSample s : recentSamples) sum += s.count;
            return sum;
        }
    }

    // ------------------------------------------------------------------ Tick Hook

    /**
     * Runs one printer scan. Called every client tick by Liskov Extras itself, and also from
     * {@code LitematicaPrinterMixin} when {@code litematica_printer} is installed; a second call in the same
     * game tick does nothing.
     */
    public void onPrinterTickHook() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null) return;
        // Pause printing while any GUI screen (inventory, chest, shulker box, pause screen) is open
        if (mc.gui != null && mc.gui.screen() != null) return;
        LocalPlayer player = mc.player;
        if (!isEffectivelyActive()) return;
        if (!isPrintTriggered()) return;
        if (player.isSpectator() || !player.mayBuild()) return;

        PrinterSchematics.View schematic = PrinterSchematics.current();
        if (schematic == null) return;

        if (mc.level != lastLevel) {
            lastLevel = mc.level;
            lastScannedGameTime = Long.MIN_VALUE;
            inFlightUntilTick.clear();
            rejectedUntilTick.clear();
        }

        long nowTick = mc.level.getGameTime();
        if (nowTick == lastScannedGameTime) return;
        lastScannedGameTime = nowTick;

        int invVer = player.getInventory().getTimesChanged();
        int shulkerHash = ServerInventoryHelper.shulkerFingerprint(player.getInventory());
        if (invVer != lastInventoryTimesChanged || shulkerHash != lastShulkerContentHash) {
            lastInventoryTimesChanged = invVer;
            lastShulkerContentHash = shulkerHash;
            rejectedUntilTick.clear();
        }

        pruneExpired(nowTick);

        PrinterCapsS2C caps = this.serverCaps;
        if (caps == null) return;

        double effReach = Math.max(1.0, effectiveReach());
        double effReachSq = effReach * effReach;
        int effCap = Math.max(1, effectiveMaxBlocksPerTick());
        boolean creative = player.hasInfiniteMaterials();
        boolean allowShulkers = caps.allowShulkerPull();
        boolean airPlace = caps.allowAirPlace() && effectivePrintInAir();
        boolean replaceFluids = effectiveReplaceFluids();
        boolean toolConv = caps.allowToolConversions() && effectiveStripLogs();
        boolean stateFix = caps.allowStateFix() && fixWrongStates;
        boolean rsSafe = redstoneSafe;
        boolean signCopy = caps.allowSignTextCopy() && copySignText && effectiveInteractBlocks();

        Map<Item, Integer> availableCounts = creative
                ? Map.of()
                : ServerInventoryHelper.snapshotCounts(player.getInventory(), allowShulkers);

        Vec3 eyePos = player.getEyePosition();
        BlockPos center = player.blockPosition();
        int rCeil = (int) Math.ceil(effReach);

        List<Candidate> candidates = new ArrayList<>();
        Item firstMissing = null;
        BlockPos.MutableBlockPos mPos = new BlockPos.MutableBlockPos();

        for (int dy = -rCeil; dy <= rCeil; dy++) {
            int y = center.getY() + dy;
            if (!mc.level.isInWorldBounds(mPos.set(center.getX(), y, center.getZ()))) continue;
            for (int dz = -rCeil; dz <= rCeil; dz++) {
                for (int dx = -rCeil; dx <= rCeil; dx++) {
                    int x = center.getX() + dx;
                    int z = center.getZ() + dz;
                    mPos.set(x, y, z);

                    double cx = x + 0.5, cy = y + 0.5, cz = z + 0.5;
                    double distSq = eyePos.distanceToSqr(cx, cy, cz);
                    if (distSq > effReachSq) continue;

                    BlockPos pos = mPos.immutable();
                    long packed = pos.asLong();
                    if (isOnCooldown(packed, nowTick)) continue;

                    BlockState rawTarget = schematic.stateAt(pos);
                    if (rawTarget == null || rawTarget.isAir()) continue;

                    BlockState current = mc.level.getBlockState(pos);
                    if (current.equals(rawTarget)) continue;

                    BlockState sanitized = PrinterBlockRules.sanitizeTargetState(rawTarget, current, creative, mc.level, pos);
                    if (sanitized == null || current.equals(sanitized)) continue;
                    if (rsSafe) {
                        // the circuit decides extended/powered/lit...: never "fix" those, place parts unpowered
                        if (PrinterBlockRules.sameIgnoringLiveRedstone(current, sanitized)) continue;
                        sanitized = PrinterBlockRules.resetLiveRedstone(sanitized);
                    }

                    Block targetBlock = sanitized.getBlock();
                    BlockPos partnerPos = null;
                    if (ServerPrinterEngine.isTwoHighBlock(sanitized)) {
                        if (sanitized.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) != DoubleBlockHalf.LOWER) {
                            continue;
                        }
                        partnerPos = pos.above();
                        if (!mc.level.isInWorldBounds(partnerPos) || eyePos.distanceToSqr(Vec3.atCenterOf(partnerPos)) > effReachSq) {
                            continue;
                        }
                        BlockState schTop = schematic.stateAt(partnerPos);
                        if (schTop == null || !schTop.is(targetBlock) || !schTop.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                                || schTop.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) != DoubleBlockHalf.UPPER) {
                            continue;
                        }
                    } else if (ServerPrinterEngine.isBedBlock(sanitized)) {
                        if (sanitized.getValue(BlockStateProperties.BED_PART) != BedPart.FOOT
                                || !sanitized.hasProperty(HorizontalDirectionalBlock.FACING)) {
                            continue;
                        }
                        partnerPos = pos.relative(sanitized.getValue(HorizontalDirectionalBlock.FACING));
                        if (!mc.level.isInWorldBounds(partnerPos) || eyePos.distanceToSqr(Vec3.atCenterOf(partnerPos)) > effReachSq) {
                            continue;
                        }
                        BlockState schHead = schematic.stateAt(partnerPos);
                        if (schHead == null || !schHead.is(targetBlock) || !schHead.hasProperty(BlockStateProperties.BED_PART)
                                || schHead.getValue(BlockStateProperties.BED_PART) != BedPart.HEAD) {
                            continue;
                        }
                    }

                    if (!creative) {
                        List<Requirement> reqs = ServerPrinterEngine.requirementsForClient(
                                player, sanitized, current, toolConv, availableCounts);
                        if (reqs == null || !hasCounts(availableCounts, reqs)) {
                            if (firstMissing == null) firstMissing = missingItem(availableCounts, reqs, sanitized);
                            continue;
                        }
                    }

                    if (!current.isAir() && !current.canBeReplaced()) {
                        // Either same-block state fix or special conversion
                        if (current.getBlock() == targetBlock) {
                            if (ServerPrinterEngine.isBedBlock(sanitized)
                                    || targetBlock instanceof DoublePlantBlock
                                    || (sanitized.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) && !(targetBlock instanceof DoorBlock))) {
                                continue;
                            }
                            if (targetBlock instanceof DoorBlock && (!current.hasProperty(DoorBlock.HALF)
                                    || current.getValue(DoorBlock.HALF) != sanitized.getValue(DoorBlock.HALF)
                                    || !current.getValue(DoorBlock.FACING).equals(sanitized.getValue(DoorBlock.FACING))
                                    || current.getValue(DoorBlock.HINGE) != sanitized.getValue(DoorBlock.HINGE))) {
                                continue;
                            }
                            if (!stateFix && PrinterBlockRules.stackCountProperty(sanitized) == null
                                    && !(targetBlock instanceof net.minecraft.world.level.block.SlabBlock)) {
                                continue;
                            }
                        }
                    } else {
                        if (current.getFluidState().isSource() && !replaceFluids) continue;
                        if (!sanitized.getCollisionShape(mc.level, pos).isEmpty()
                                && !mc.level.isUnobstructed(sanitized, pos, CollisionContext.of(player))) {
                            continue;
                        }
                        if (partnerPos != null) {
                            if (isOnCooldown(partnerPos.asLong(), nowTick)) continue;
                            BlockState partnerCur = mc.level.getBlockState(partnerPos);
                            if ((!partnerCur.isAir() && !partnerCur.canBeReplaced())
                                    || (!creative && partnerCur.getFluidState().isSource())) {
                                continue;
                            }
                            if (!sanitized.getCollisionShape(mc.level, partnerPos).isEmpty()
                                    && !mc.level.isUnobstructed(sanitized, partnerPos, CollisionContext.of(player))) {
                                continue;
                            }
                        }
                    }

                    boolean supportFirst = current.isAir()
                            && !(targetBlock instanceof FallingBlock)
                            && partnerPos == null
                            && sanitized.isCollisionShapeFullBlock(mc.level, pos);
                    SignPayload signData = signCopy ? extractSignPayload(schematic.signAt(pos)) : null;
                    candidates.add(new Candidate(pos, partnerPos, sanitized, supportFirst, distSq, signData));
                }
            }
        }

        lastCandidates = candidates.size();
        lastScanAtMs = System.currentTimeMillis();
        if (candidates.isEmpty()) {
            // nothing placeable in reach: say which material stopped it (the server never sees these blocks)
            noteMissing(firstMissing);
            return;
        }

        if (rsSafe) {
            // careful order: plain blocks first, then redstone parts, power sources and observers last; a later
            // group waits while anything of an earlier group within reach can still be placed
            int minTier = Integer.MAX_VALUE;
            for (Candidate c : candidates) minTier = Math.min(minTier, PrinterBlockRules.redstoneTier(c.targetState()));
            final int tier = minTier;
            candidates.removeIf(c -> PrinterBlockRules.redstoneTier(c.targetState()) > tier);
        }
        candidates.sort(Comparator
                .comparingInt((Candidate c) -> rsSafe ? PrinterBlockRules.redstoneTier(c.targetState()) : 0)
                .thenComparing((Candidate c) -> !c.supportFirst())
                .thenComparingInt(c -> c.pos().getY())
                .thenComparingDouble(Candidate::distSq));

        Map<Item, Integer> simulatedStock = creative ? Map.of() : new HashMap<>(availableCounts);
        Map<String, Integer> paletteIndex = new LinkedHashMap<>();
        List<String> palette = new ArrayList<>();
        List<PlacementEntry> entries = new ArrayList<>(effCap);
        Set<Long> plannedSolids = new HashSet<>();
        Set<Long> reservedPositions = new HashSet<>();

        for (Candidate c : candidates) {
            if (entries.size() >= effCap || palette.size() >= PrinterWireConstants.MAX_PALETTE_ENTRIES) break;
            BlockPos pos = c.pos();
            long packed = pos.asLong();
            if (reservedPositions.contains(packed)) continue;
            if (c.partnerPos() != null && reservedPositions.contains(c.partnerPos().asLong())) continue;

            BlockState current = mc.level.getBlockState(pos);
            List<Requirement> reqs = List.of();
            if (!creative) {
                reqs = ServerPrinterEngine.requirementsForClient(
                        player, c.targetState(), current, toolConv, simulatedStock);
                if (reqs == null || !hasCounts(simulatedStock, reqs)) {
                    continue;
                }
            }
            if (current.isAir() || current.canBeReplaced()) {
                if (!airPlace && !PrinterBlockRules.hasAnySolidNeighbor(mc.level, pos, plannedSolids)) {
                    continue;
                }
                if (c.targetState().getBlock() instanceof FallingBlock) {
                    BlockPos belowPos = pos.below();
                    BlockState below = mc.level.getBlockState(belowPos);
                    if ((below.isAir() || below.canBeReplaced()) && !plannedSolids.contains(belowPos.asLong())) {
                        continue;
                    }
                }
                if (!c.targetState().canSurvive(mc.level, pos)) {
                    // Check if below was planned solid in this batch (for simple bottom-supported blocks)
                    BlockPos belowPos = pos.below();
                    if (!plannedSolids.contains(belowPos.asLong())) {
                        continue;
                    }
                }
            }

            String encoded = BlockStateCodecHelper.encode(c.targetState());
            Integer idx = paletteIndex.get(encoded);
            if (idx == null) {
                if (palette.size() >= PrinterWireConstants.MAX_PALETTE_ENTRIES) continue;
                idx = palette.size();
                palette.add(encoded);
                paletteIndex.put(encoded, idx);
            }

            if (!creative && !reqs.isEmpty()) {
                deductCounts(simulatedStock, reqs);
            }
            entries.add(new PlacementEntry(packed, idx, c.signData()));
            inFlightUntilTick.put(packed, nowTick + IN_FLIGHT_TICKS);
            reservedPositions.add(packed);
            if (c.partnerPos() != null) {
                long partnerPacked = c.partnerPos().asLong();
                inFlightUntilTick.put(partnerPacked, nowTick + IN_FLIGHT_TICKS);
                reservedPositions.add(partnerPacked);
            }
            if (c.supportFirst()) {
                plannedSolids.add(packed);
            }
        }

        if (entries.isEmpty()) return;

        byte flags = 0;
        if (airPlace) flags |= PrinterWireConstants.FLAG_AIR_PLACE;
        if (replaceFluids) flags |= PrinterWireConstants.FLAG_REPLACE_FLUIDS;
        if (toolConv) flags |= PrinterWireConstants.FLAG_TOOL_CONVERSIONS;
        if (stateFix) flags |= PrinterWireConstants.FLAG_STATE_FIX;
        if (signCopy) flags |= PrinterWireConstants.FLAG_COPY_SIGN_TEXT;
        if (rsSafe) flags |= PrinterWireConstants.FLAG_REDSTONE_SAFE;

        ClientPlayNetworking.send(new PrinterBatchC2S(batchSeq.getAndIncrement(), flags, List.copyOf(palette), List.copyOf(entries)));
    }

    private static boolean hasCounts(Map<Item, Integer> stock, List<Requirement> reqs) {
        if (reqs.isEmpty()) return true;
        Map<Item, Integer> needed = new HashMap<>();
        for (Requirement r : reqs) {
            needed.merge(r.item(), r.count(), Integer::sum);
        }
        for (var e : needed.entrySet()) {
            if (stock.getOrDefault(e.getKey(), 0) < e.getValue()) return false;
        }
        return true;
    }

    private static void deductCounts(Map<Item, Integer> stock, List<Requirement> reqs) {
        for (Requirement r : reqs) {
            stock.computeIfPresent(r.item(), (k, v) -> Math.max(0, v - r.count()));
        }
    }

    private void noteMissing(Item item) {
        if (item == null || item == Items.AIR) return;
        lastMissingItem = BuiltInRegistries.ITEM.getKey(item).toString();
        lastMissingAtMs = System.currentTimeMillis();
    }

    private static Item missingItem(Map<Item, Integer> stock, List<Requirement> reqs, BlockState target) {
        if (reqs != null) {
            Map<Item, Integer> needed = new HashMap<>();
            for (Requirement r : reqs) needed.merge(r.item(), r.count(), Integer::sum);
            for (var e : needed.entrySet()) {
                if (stock.getOrDefault(e.getKey(), 0) < e.getValue()) return e.getKey();
            }
        }
        return target.getBlock().asItem();
    }

    private SignPayload extractSignPayload(SignBlockEntity signBe) {
        if (signBe == null) return null;
        SignText front = signBe.getText(SignTextSlot.FRONT);
        SignText back = signBe.getText(SignTextSlot.BACK);
        List<String> frontLines = extractLines(front);
        List<String> backLines = extractLines(back);
        boolean anyText = frontLines.stream().anyMatch(s -> !s.isEmpty())
                || backLines.stream().anyMatch(s -> !s.isEmpty());
        if (!anyText) return null;
        return new SignPayload(
                frontLines,
                backLines,
                front.getColor().getId(),
                front.hasGlowingText(),
                back.getColor().getId(),
                back.hasGlowingText()
        );
    }

    private static List<String> extractLines(SignText text) {
        List<Component> msgs = text.getMessages(false);
        List<String> out = new ArrayList<>(4);
        for (int i = 0; i < 4; i++) {
            String s = i < msgs.size() ? msgs.get(i).getString() : "";
            if (s.length() > PrinterWireConstants.MAX_SIGN_LINE_LEN) {
                s = s.substring(0, PrinterWireConstants.MAX_SIGN_LINE_LEN);
            }
            out.add(s);
        }
        return out;
    }

    private boolean isOnCooldown(long packedPos, long nowTick) {
        Long f = inFlightUntilTick.get(packedPos);
        if (f != null && nowTick < f) return true;
        Long r = rejectedUntilTick.get(packedPos);
        return r != null && nowTick < r;
    }

    private void pruneExpired(long nowTick) {
        if (inFlightUntilTick.size() > 512) {
            inFlightUntilTick.entrySet().removeIf(e -> nowTick >= e.getValue());
        }
        if (rejectedUntilTick.size() > 512) {
            rejectedUntilTick.entrySet().removeIf(e -> nowTick >= e.getValue());
        }
    }

    private void handleAck(PrinterAckS2C ack) {
        int total = ack.placedCount() + ack.stateFixedCount();
        if (ack.placedCount() > 0) sessionPlaced += ack.placedCount();
        if (ack.stateFixedCount() > 0) sessionFixed += ack.stateFixedCount();
        if (total > 0) {
            long nowMs = System.currentTimeMillis();
            synchronized (recentSamples) {
                recentSamples.addLast(new RateSample(nowMs, total));
            }
        }
        if (ack.lastMissingItemId() != null && !ack.lastMissingItemId().isEmpty()) {
            lastMissingItem = ack.lastMissingItemId();
            lastMissingAtMs = System.currentTimeMillis();
        }
        Minecraft mc = Minecraft.getInstance();
        long nowTick = mc != null && mc.level != null ? mc.level.getGameTime() : 0L;
        if (ack.lastRejectReason() != null && !ack.lastRejectReason().isEmpty()) {
            lastRejectReason = ack.lastRejectReason();
            lastRejectCount = ack.rejectedPositions() == null || ack.rejectedPositions().isEmpty()
                    ? ack.skippedCount() : ack.rejectedPositions().size();
            lastRejectAtMs = System.currentTimeMillis();
        }
        if (ack.rejectedPositions() != null && !ack.rejectedPositions().isEmpty()) {
            for (Long pos : ack.rejectedPositions()) {
                inFlightUntilTick.remove(pos);
                rejectedUntilTick.put(pos, nowTick + REJECT_COOLDOWN_TICKS);
            }
        }
    }
}
