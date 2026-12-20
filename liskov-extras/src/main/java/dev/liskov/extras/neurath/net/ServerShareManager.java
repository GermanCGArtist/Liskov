package dev.liskov.extras.neurath.net;

import dev.liskov.extras.neurath.core.TransitNetwork;
import dev.liskov.extras.neurath.core.TransitShareCodec;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side relay for {@code neurath:share}: discovers online players with Neurath installed,
 * reassembles chunked GZIP payloads, validates them, and forwards them to the chosen recipient(s).
 */
public final class ServerShareManager {
    private static final long TRANSFER_TTL_MS = 30_000L;
    private static final long COOLDOWN_MS = 2_000L;
    private static final int MAX_CONCURRENT_PER_SENDER = 2;
    private static final int MAX_NOTE_CHARS = 120;

    private static final class InFlightTransfer {
        final UUID senderUuid;
        final String transferId;
        final String targetUuid;
        final String note;
        final byte[][] chunks;
        final long createdAtMs;
        int receivedCount;
        int totalBytes;

        InFlightTransfer(UUID senderUuid, String transferId, String targetUuid, String note, int totalChunks, long now) {
            this.senderUuid = senderUuid;
            this.transferId = transferId;
            this.targetUuid = targetUuid;
            this.note = note;
            this.chunks = new byte[totalChunks][];
            this.createdAtMs = now;
        }

        byte[] addChunk(int index, byte[] data) {
            if (index < 0 || index >= chunks.length || data == null || data.length == 0) {
                return null;
            }
            if (chunks[index] == null) {
                if (totalBytes + data.length > TransitSharePayload.MAX_TOTAL_BYTES) {
                    return null;
                }
                chunks[index] = data;
                receivedCount++;
                totalBytes += data.length;
            }
            if (receivedCount < chunks.length) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(totalBytes);
            for (byte[] chunk : chunks) {
                if (chunk == null) return null;
                out.writeBytes(chunk);
            }
            return out.toByteArray();
        }
    }

    private final Map<String, InFlightTransfer> inflight = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastCompletedShareMs = new ConcurrentHashMap<>();

    public void onPlayerDisconnect(UUID playerId) {
        if (playerId == null) return;
        inflight.entrySet().removeIf(e -> playerId.equals(e.getValue().senderUuid));
        lastCompletedShareMs.remove(playerId);
    }

    public void handlePacket(MinecraftServer server, ServerPlayer sender, TransitSharePayload payload) {
        if (server == null || sender == null || payload == null) return;
        TransitSharePayload.Header header = payload.decodeHeader();
        if (header == null || header.action == null) return;

        long now = System.currentTimeMillis();
        pruneExpired(now);

        switch (header.action) {
            case PEERS_REQUEST -> sendPeerList(server, sender);
            case SHARE_CHUNK -> handleShareChunk(server, sender, header, payload.data(), now);
            default -> {}
        }
    }

    private void sendPeerList(MinecraftServer server, ServerPlayer requester) {
        List<TransitSharePayload.PeerEntry> peers = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.getUUID().equals(requester.getUUID())) continue;
            if (!ServerPlayNetworking.canSend(player, TransitSharePayload.TYPE)) continue;
            TransitSharePayload.PeerEntry entry = new TransitSharePayload.PeerEntry();
            entry.uuid = player.getUUID().toString();
            entry.name = player.getGameProfile().name();
            peers.add(entry);
        }
        TransitSharePayload.Header out = new TransitSharePayload.Header();
        out.action = TransitSharePayload.Action.PEERS_LIST;
        out.peers = peers;
        ServerPlayNetworking.send(requester, TransitSharePayload.encode(out));
    }

    private void handleShareChunk(
            MinecraftServer server,
            ServerPlayer sender,
            TransitSharePayload.Header header,
            byte[] data,
            long now
    ) {
        String transferId = header.transferId != null ? header.transferId.trim() : "";
        if (transferId.isEmpty() || transferId.length() > 64) {
            sendError(sender, "Invalid transfer ID.");
            return;
        }
        if (header.totalChunks < 1 || header.totalChunks > TransitSharePayload.MAX_CHUNKS) {
            sendError(sender, "Share payload exceeds chunk limit.");
            return;
        }
        if (header.chunkIndex < 0 || header.chunkIndex >= header.totalChunks) {
            sendError(sender, "Invalid share chunk index.");
            return;
        }
        if (data == null || data.length == 0 || data.length > TransitSharePayload.MAX_CHUNK_BYTES) {
            sendError(sender, "Invalid share chunk size.");
            return;
        }

        Long lastMs = lastCompletedShareMs.get(sender.getUUID());
        if (lastMs != null && (now - lastMs) < COOLDOWN_MS) {
            sendError(sender, "Please wait a moment before sharing again.");
            return;
        }

        String key = sender.getUUID() + ":" + transferId;
        InFlightTransfer transfer = inflight.get(key);
        if (transfer == null) {
            long senderActive = inflight.values().stream()
                    .filter(t -> sender.getUUID().equals(t.senderUuid))
                    .count();
            if (senderActive >= MAX_CONCURRENT_PER_SENDER) {
                sendError(sender, "Too many concurrent share transfers.");
                return;
            }
            String cleanNote = sanitizeNote(header.note);
            String targetUuid = header.targetUuid != null ? header.targetUuid.trim() : "";
            transfer = new InFlightTransfer(sender.getUUID(), transferId, targetUuid, cleanNote, header.totalChunks, now);
            inflight.put(key, transfer);
        }

        if (transfer.totalBytes + (transfer.chunks[header.chunkIndex] == null ? data.length : 0)
                > TransitSharePayload.MAX_TOTAL_BYTES) {
            inflight.remove(key);
            sendError(sender, "Shared diagram is too large (max 512 KB compressed).");
            return;
        }

        byte[] complete = transfer.addChunk(header.chunkIndex, data);
        if (complete == null) {
            return;
        }
        inflight.remove(key);

        TransitNetwork decoded;
        try {
            decoded = TransitShareCodec.decodeGzipBytes(complete);
        } catch (Exception e) {
            sendError(sender, "Invalid transit diagram payload: " + e.getMessage());
            return;
        }

        List<ServerPlayer> recipients = resolveRecipients(server, sender, transfer.targetUuid);
        if (recipients == null) {
            return;
        }

        String senderUuid = sender.getUUID().toString();
        String senderName = sender.getGameProfile().name();
        String netName = decoded.networkName != null ? decoded.networkName : "Transit Network";
        int stationCount = decoded.stations != null ? decoded.stations.size() : 0;
        int lineCount = decoded.lines != null ? decoded.lines.size() : 0;
        String relayTransferId = UUID.randomUUID().toString();

        List<byte[]> slices = splitChunks(complete, TransitSharePayload.CHUNK_SIZE);
        for (ServerPlayer recipient : recipients) {
            for (int i = 0; i < slices.size(); i++) {
                TransitSharePayload.Header relay = new TransitSharePayload.Header();
                relay.action = TransitSharePayload.Action.SHARE_CHUNK;
                relay.transferId = relayTransferId;
                relay.chunkIndex = i;
                relay.totalChunks = slices.size();
                relay.senderUuid = senderUuid;
                relay.senderName = senderName;
                relay.networkName = netName;
                relay.note = transfer.note;
                relay.stationCount = stationCount;
                relay.lineCount = lineCount;
                ServerPlayNetworking.send(recipient, TransitSharePayload.encode(relay, slices.get(i)));
            }
        }

        lastCompletedShareMs.put(sender.getUUID(), now);

        TransitSharePayload.Header ack = new TransitSharePayload.Header();
        ack.action = TransitSharePayload.Action.SHARE_ACK;
        ack.deliveredCount = recipients.size();
        ack.networkName = netName;
        ack.message = recipients.size() == 1
                ? "Sent '" + netName + "' to " + recipients.get(0).getGameProfile().name()
                : "Sent '" + netName + "' to " + recipients.size() + " players";
        ServerPlayNetworking.send(sender, TransitSharePayload.encode(ack));
    }

    private List<ServerPlayer> resolveRecipients(MinecraftServer server, ServerPlayer sender, String targetUuid) {
        if ("*".equals(targetUuid)) {
            List<ServerPlayer> all = new ArrayList<>();
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (p.getUUID().equals(sender.getUUID())) continue;
                if (ServerPlayNetworking.canSend(p, TransitSharePayload.TYPE)) {
                    all.add(p);
                }
            }
            if (all.isEmpty()) {
                sendError(sender, "No other online players have Neurath installed.");
                return null;
            }
            return all;
        }

        UUID uuid;
        try {
            uuid = UUID.fromString(targetUuid);
        } catch (IllegalArgumentException e) {
            sendError(sender, "Invalid target player.");
            return null;
        }

        ServerPlayer target = server.getPlayerList().getPlayer(uuid);
        if (target == null) {
            sendError(sender, "Target player is offline.");
            return null;
        }
        if (!ServerPlayNetworking.canSend(target, TransitSharePayload.TYPE)) {
            sendError(sender, target.getGameProfile().name() + " does not have Neurath installed.");
            return null;
        }
        return List.of(target);
    }

    private void pruneExpired(long now) {
        Iterator<Map.Entry<String, InFlightTransfer>> it = inflight.entrySet().iterator();
        while (it.hasNext()) {
            if ((now - it.next().getValue().createdAtMs) > TRANSFER_TTL_MS) {
                it.remove();
            }
        }
    }

    private static List<byte[]> splitChunks(byte[] data, int chunkSize) {
        List<byte[]> out = new ArrayList<>();
        for (int off = 0; off < data.length; off += chunkSize) {
            int len = Math.min(chunkSize, data.length - off);
            byte[] slice = new byte[len];
            System.arraycopy(data, off, slice, 0, len);
            out.add(slice);
        }
        return out;
    }

    private static String sanitizeNote(String raw) {
        if (raw == null) return "";
        String cleaned = raw.trim().replace('\r', ' ').replace('\n', ' ');
        return cleaned.length() > MAX_NOTE_CHARS ? cleaned.substring(0, MAX_NOTE_CHARS) : cleaned;
    }

    private static void sendError(ServerPlayer player, String message) {
        TransitSharePayload.Header err = new TransitSharePayload.Header();
        err.action = TransitSharePayload.Action.SHARE_ERROR;
        err.error = message;
        ServerPlayNetworking.send(player, TransitSharePayload.encode(err));
    }
}
