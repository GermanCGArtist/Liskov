package dev.liskov.extras.neurath.net;

import com.google.gson.Gson;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.List;

/**
 * Fabric custom payload on {@code neurath:share} for peer discovery and chunked GZIP-compressed
 * transit diagram sharing between online players who have Neurath installed.
 */
public record TransitSharePayload(String json, byte[] data) implements CustomPacketPayload {
    public static final Identifier CHANNEL_ID = Identifier.fromNamespaceAndPath("neurath", "share");
    public static final Type<TransitSharePayload> TYPE = new Type<>(CHANNEL_ID);

    public static final int MAX_HEADER_BYTES = 4096;
    public static final int CHUNK_SIZE = 20_000;
    public static final int MAX_CHUNK_BYTES = 24 * 1024;
    public static final int MAX_CHUNKS = 32;
    public static final int MAX_TOTAL_BYTES = 512 * 1024;

    private static final byte[] EMPTY = new byte[0];
    private static final Gson GSON = new Gson();

    public static final StreamCodec<FriendlyByteBuf, TransitSharePayload> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeUtf(payload.json() == null ? "{}" : payload.json(), MAX_HEADER_BYTES);
                byte[] bytes = payload.data() == null ? EMPTY : payload.data();
                buf.writeVarInt(bytes.length);
                if (bytes.length > 0) {
                    buf.writeBytes(bytes);
                }
            },
            buf -> {
                String json = buf.readUtf(MAX_HEADER_BYTES);
                int len = Math.max(0, Math.min(MAX_CHUNK_BYTES, buf.readVarInt()));
                byte[] bytes = len == 0 ? EMPTY : new byte[len];
                if (len > 0) {
                    buf.readBytes(bytes);
                }
                return new TransitSharePayload(json, bytes);
            }
    );

    public enum Action {
        PEERS_REQUEST,
        PEERS_LIST,
        SHARE_CHUNK,
        SHARE_ACK,
        SHARE_ERROR
    }

    public static final class PeerEntry {
        public String uuid;
        public String name;
    }

    public static final class Header {
        public Action action;
        public String transferId;
        public int chunkIndex;
        public int totalChunks;
        public String targetUuid;
        public String senderUuid;
        public String senderName;
        public String networkName;
        public String note;
        public int stationCount;
        public int lineCount;
        public int deliveredCount;
        public String message;
        public String error;
        public List<PeerEntry> peers;
    }

    public static TransitSharePayload encode(Header header, byte[] data) {
        return new TransitSharePayload(GSON.toJson(header), data == null ? EMPTY : data);
    }

    public static TransitSharePayload encode(Header header) {
        return encode(header, EMPTY);
    }

    public Header decodeHeader() {
        try {
            return GSON.fromJson(json, Header.class);
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
