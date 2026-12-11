package dev.liskov.extras.printer.net;

import dev.liskov.extras.printer.core.PrinterWireConstants;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * Binary Fabric {@link CustomPacketPayload} definitions for Liskov's server-side Litematica printer.
 */
public final class PrinterPayloads {
    private PrinterPayloads() {}

    public static void registerAll() {
        PayloadTypeRegistry.clientboundPlay().register(PrinterCapsS2C.TYPE, PrinterCapsS2C.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(PrinterBatchC2S.TYPE, PrinterBatchC2S.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(PrinterAckS2C.TYPE, PrinterAckS2C.CODEC);
    }

    public record PrinterCapsS2C(
            boolean serverEnabled,
            boolean playerAllowed,
            int maxBlocksPerTick,
            double maxReach,
            boolean allowAirPlace,
            boolean allowStateFix,
            boolean allowShulkerPull,
            boolean allowToolConversions,
            boolean allowSignTextCopy
    ) implements CustomPacketPayload {
        public static final Identifier CHANNEL_ID = Identifier.fromNamespaceAndPath(
                PrinterWireConstants.CHANNEL_NAMESPACE, PrinterWireConstants.CAPS_PATH);
        public static final Type<PrinterCapsS2C> TYPE = new Type<>(CHANNEL_ID);

        public static final StreamCodec<FriendlyByteBuf, PrinterCapsS2C> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBoolean(p.serverEnabled);
                    buf.writeBoolean(p.playerAllowed);
                    buf.writeVarInt(p.maxBlocksPerTick);
                    buf.writeDouble(p.maxReach);
                    buf.writeBoolean(p.allowAirPlace);
                    buf.writeBoolean(p.allowStateFix);
                    buf.writeBoolean(p.allowShulkerPull);
                    buf.writeBoolean(p.allowToolConversions);
                    buf.writeBoolean(p.allowSignTextCopy);
                },
                buf -> new PrinterCapsS2C(
                        buf.readBoolean(),
                        buf.readBoolean(),
                        buf.readVarInt(),
                        buf.readDouble(),
                        buf.readBoolean(),
                        buf.readBoolean(),
                        buf.readBoolean(),
                        buf.readBoolean(),
                        buf.readBoolean()
                )
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SignPayload(
            List<String> frontLines,
            List<String> backLines,
            int frontColorId,
            boolean frontGlowing,
            int backColorId,
            boolean backGlowing
    ) {
        public static SignPayload read(FriendlyByteBuf buf) {
            List<String> front = new ArrayList<>(4);
            for (int i = 0; i < 4; i++) front.add(buf.readUtf(PrinterWireConstants.MAX_SIGN_LINE_LEN));
            List<String> back = new ArrayList<>(4);
            for (int i = 0; i < 4; i++) back.add(buf.readUtf(PrinterWireConstants.MAX_SIGN_LINE_LEN));
            int fCol = buf.readVarInt();
            boolean fGlow = buf.readBoolean();
            int bCol = buf.readVarInt();
            boolean bGlow = buf.readBoolean();
            return new SignPayload(List.copyOf(front), List.copyOf(back), fCol, fGlow, bCol, bGlow);
        }

        public void write(FriendlyByteBuf buf) {
            for (int i = 0; i < 4; i++) {
                String line = frontLines != null && i < frontLines.size() && frontLines.get(i) != null
                        ? frontLines.get(i) : "";
                if (line.length() > PrinterWireConstants.MAX_SIGN_LINE_LEN) {
                    line = line.substring(0, PrinterWireConstants.MAX_SIGN_LINE_LEN);
                }
                buf.writeUtf(line, PrinterWireConstants.MAX_SIGN_LINE_LEN);
            }
            for (int i = 0; i < 4; i++) {
                String line = backLines != null && i < backLines.size() && backLines.get(i) != null
                        ? backLines.get(i) : "";
                if (line.length() > PrinterWireConstants.MAX_SIGN_LINE_LEN) {
                    line = line.substring(0, PrinterWireConstants.MAX_SIGN_LINE_LEN);
                }
                buf.writeUtf(line, PrinterWireConstants.MAX_SIGN_LINE_LEN);
            }
            buf.writeVarInt(frontColorId);
            buf.writeBoolean(frontGlowing);
            buf.writeVarInt(backColorId);
            buf.writeBoolean(backGlowing);
        }
    }

    public record PlacementEntry(long packedPos, int paletteIndex, SignPayload signData) {}

    public record PrinterBatchC2S(
            int batchSeq,
            byte flags,
            List<String> statePalette,
            List<PlacementEntry> entries
    ) implements CustomPacketPayload {
        public static final Identifier CHANNEL_ID = Identifier.fromNamespaceAndPath(
                PrinterWireConstants.CHANNEL_NAMESPACE, PrinterWireConstants.BATCH_PATH);
        public static final Type<PrinterBatchC2S> TYPE = new Type<>(CHANNEL_ID);

        public static final StreamCodec<FriendlyByteBuf, PrinterBatchC2S> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeVarInt(p.batchSeq);
                    buf.writeByte(p.flags);
                    int palCount = Math.min(PrinterWireConstants.MAX_PALETTE_ENTRIES, p.statePalette.size());
                    buf.writeVarInt(palCount);
                    for (int i = 0; i < palCount; i++) {
                        buf.writeUtf(p.statePalette.get(i), PrinterWireConstants.MAX_STATE_STRING_LEN);
                    }
                    int entryCount = Math.min(PrinterWireConstants.MAX_BATCH_ENTRIES, p.entries.size());
                    buf.writeVarInt(entryCount);
                    for (int i = 0; i < entryCount; i++) {
                        PlacementEntry e = p.entries.get(i);
                        buf.writeLong(e.packedPos);
                        buf.writeVarInt(e.paletteIndex);
                        buf.writeBoolean(e.signData != null);
                        if (e.signData != null) {
                            e.signData.write(buf);
                        }
                    }
                },
                buf -> {
                    int seq = buf.readVarInt();
                    byte flags = buf.readByte();
                    int palCount = Math.max(0, Math.min(PrinterWireConstants.MAX_PALETTE_ENTRIES, buf.readVarInt()));
                    List<String> pal = new ArrayList<>(palCount);
                    for (int i = 0; i < palCount; i++) {
                        pal.add(buf.readUtf(PrinterWireConstants.MAX_STATE_STRING_LEN));
                    }
                    int entryCount = Math.max(0, Math.min(PrinterWireConstants.MAX_BATCH_ENTRIES, buf.readVarInt()));
                    List<PlacementEntry> entries = new ArrayList<>(entryCount);
                    for (int i = 0; i < entryCount; i++) {
                        long pos = buf.readLong();
                        int pIdx = buf.readVarInt();
                        SignPayload sign = buf.readBoolean() ? SignPayload.read(buf) : null;
                        entries.add(new PlacementEntry(pos, pIdx, sign));
                    }
                    return new PrinterBatchC2S(seq, flags, List.copyOf(pal), List.copyOf(entries));
                }
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record PrinterAckS2C(
            int batchSeq,
            int placedCount,
            int stateFixedCount,
            int skippedCount,
            List<Long> rejectedPositions,
            String lastMissingItemId,
            String lastRejectReason
    ) implements CustomPacketPayload {
        public static final Identifier CHANNEL_ID = Identifier.fromNamespaceAndPath(
                PrinterWireConstants.CHANNEL_NAMESPACE, PrinterWireConstants.ACK_PATH);
        public static final Type<PrinterAckS2C> TYPE = new Type<>(CHANNEL_ID);

        public static final StreamCodec<FriendlyByteBuf, PrinterAckS2C> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeVarInt(p.batchSeq);
                    buf.writeVarInt(p.placedCount);
                    buf.writeVarInt(p.stateFixedCount);
                    buf.writeVarInt(p.skippedCount);
                    int rejCount = p.rejectedPositions == null
                            ? 0 : Math.min(PrinterWireConstants.MAX_BATCH_ENTRIES, p.rejectedPositions.size());
                    buf.writeVarInt(rejCount);
                    for (int i = 0; i < rejCount; i++) {
                        buf.writeLong(p.rejectedPositions.get(i));
                    }
                    buf.writeUtf(p.lastMissingItemId == null ? "" : p.lastMissingItemId, 256);
                    buf.writeUtf(p.lastRejectReason == null ? "" : p.lastRejectReason, 256);
                },
                buf -> {
                    int seq = buf.readVarInt();
                    int placed = buf.readVarInt();
                    int fixed = buf.readVarInt();
                    int skipped = buf.readVarInt();
                    int rejCount = Math.max(0, Math.min(PrinterWireConstants.MAX_BATCH_ENTRIES, buf.readVarInt()));
                    List<Long> rej = new ArrayList<>(rejCount);
                    for (int i = 0; i < rejCount; i++) {
                        rej.add(buf.readLong());
                    }
                    String missing = buf.readUtf(256);
                    String reason = buf.isReadable() ? buf.readUtf(256) : "";
                    return new PrinterAckS2C(seq, placed, fixed, skipped, List.copyOf(rej), missing, reason);
                }
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
