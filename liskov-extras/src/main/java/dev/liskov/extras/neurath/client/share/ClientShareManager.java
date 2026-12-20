package dev.liskov.extras.neurath.client.share;

import dev.liskov.core.SemanticColor;
import dev.liskov.ui.theme.MubWidgets;
import dev.liskov.extras.neurath.core.TransitNetwork;
import dev.liskov.extras.neurath.core.TransitShareCodec;
import dev.liskov.extras.neurath.net.TransitSharePayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Client-side manager for direct in-game peer discovery and chunked transit diagram sharing
 * over {@code neurath:share}, including a session inbox for incoming diagrams.
 */
public final class ClientShareManager {
    private static final Logger LOG = LoggerFactory.getLogger("neurath-share");
    private static final ClientShareManager INSTANCE = new ClientShareManager();
    private static final int MAX_INBOX_ITEMS = 12;

    public record Peer(String uuid, String name) {}

    public record IncomingShare(
            String id,
            String senderName,
            String networkName,
            String note,
            int stationCount,
            int lineCount,
            long receivedAtMs,
            TransitNetwork network
    ) {}

    private static final class ChunkAcc {
        final String senderName;
        final String note;
        final byte[][] chunks;
        int received;
        int totalBytes;

        ChunkAcc(String senderName, String note, int totalChunks) {
            this.senderName = senderName;
            this.note = note;
            this.chunks = new byte[Math.max(1, totalChunks)][];
        }

        synchronized byte[] add(int idx, byte[] data) {
            if (idx < 0 || idx >= chunks.length || data == null || data.length == 0) return null;
            if (chunks[idx] == null) {
                if (totalBytes + data.length > TransitSharePayload.MAX_TOTAL_BYTES) return null;
                chunks[idx] = data;
                received++;
                totalBytes += data.length;
            }
            if (received < chunks.length) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream(totalBytes);
            for (byte[] part : chunks) {
                if (part == null) return null;
                out.writeBytes(part);
            }
            return out.toByteArray();
        }
    }

    private boolean registered;
    private final CopyOnWriteArrayList<Peer> peers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<IncomingShare> inbox = new CopyOnWriteArrayList<>();
    private final Map<String, ChunkAcc> incomingChunks = new ConcurrentHashMap<>();

    private ClientShareManager() {}

    public static ClientShareManager get() {
        return INSTANCE;
    }

    public synchronized void initNetworking() {
        if (registered) return;
        registered = true;
        ClientPlayNetworking.registerGlobalReceiver(TransitSharePayload.TYPE, (payload, context) ->
                context.client().execute(() -> handleS2C(payload)));
    }

    public void resetOnDisconnect() {
        peers.clear();
        incomingChunks.clear();
        inbox.clear();
    }

    public boolean isServerSharingAvailable() {
        return ClientPlayNetworking.canSend(TransitSharePayload.TYPE);
    }

    public List<Peer> peers() {
        return List.copyOf(peers);
    }

    public List<IncomingShare> inbox() {
        return List.copyOf(inbox);
    }

    public int pendingCount() {
        return inbox.size();
    }

    public void removeFromInbox(String id) {
        if (id == null) return;
        inbox.removeIf(item -> id.equals(item.id()));
    }

    public void clearInbox() {
        inbox.clear();
    }

    public void requestPeers() {
        if (!isServerSharingAvailable()) return;
        TransitSharePayload.Header h = new TransitSharePayload.Header();
        h.action = TransitSharePayload.Action.PEERS_REQUEST;
        ClientPlayNetworking.send(TransitSharePayload.encode(h));
    }

    public boolean sendToTarget(String targetUuid, String targetLabel, TransitNetwork network, String note) {
        if (!isServerSharingAvailable()) {
            MubWidgets.ToastHost.push("Direct sharing requires Neurath on the server (use Share Code instead)", SemanticColor.WARN);
            return false;
        }
        if (targetUuid == null || targetUuid.isBlank()) {
            MubWidgets.ToastHost.push("Select an online player to share with", SemanticColor.WARN);
            return false;
        }
        byte[] gz;
        try {
            gz = TransitShareCodec.encodeGzipBytes(network);
        } catch (IOException e) {
            MubWidgets.ToastHost.push("Failed to encode diagram: " + e.getMessage(), SemanticColor.DANGER);
            return false;
        }
        if (gz.length > TransitSharePayload.MAX_TOTAL_BYTES) {
            MubWidgets.ToastHost.push("Diagram too large for direct send; use .ntransit export instead", SemanticColor.DANGER);
            return false;
        }

        List<byte[]> slices = splitChunks(gz, TransitSharePayload.CHUNK_SIZE);
        if (slices.size() > TransitSharePayload.MAX_CHUNKS) {
            MubWidgets.ToastHost.push("Diagram exceeds direct transfer chunk limit", SemanticColor.DANGER);
            return false;
        }

        String transferId = UUID.randomUUID().toString();
        String cleanNote = note == null ? "" : note.trim();
        for (int i = 0; i < slices.size(); i++) {
            TransitSharePayload.Header h = new TransitSharePayload.Header();
            h.action = TransitSharePayload.Action.SHARE_CHUNK;
            h.transferId = transferId;
            h.chunkIndex = i;
            h.totalChunks = slices.size();
            h.targetUuid = targetUuid;
            h.note = cleanNote;
            ClientPlayNetworking.send(TransitSharePayload.encode(h, slices.get(i)));
        }
        return true;
    }

    private void handleS2C(TransitSharePayload payload) {
        if (payload == null) return;
        TransitSharePayload.Header h = payload.decodeHeader();
        if (h == null || h.action == null) return;

        switch (h.action) {
            case PEERS_LIST -> {
                List<Peer> next = new ArrayList<>();
                if (h.peers != null) {
                    for (TransitSharePayload.PeerEntry p : h.peers) {
                        if (p != null && p.uuid != null && p.name != null) {
                            next.add(new Peer(p.uuid, p.name));
                        }
                    }
                }
                peers.clear();
                peers.addAll(next);
            }
            case SHARE_ACK -> {
                String msg = (h.message != null && !h.message.isBlank()) ? h.message : "Transit diagram sent!";
                MubWidgets.ToastHost.push(msg, SemanticColor.MR);
            }
            case SHARE_ERROR -> {
                String err = (h.error != null && !h.error.isBlank()) ? h.error : "Share failed";
                MubWidgets.ToastHost.push("Share failed: " + err, SemanticColor.DANGER);
            }
            case SHARE_CHUNK -> handleIncomingChunk(h, payload.data());
            default -> {}
        }
    }

    private void handleIncomingChunk(TransitSharePayload.Header h, byte[] data) {
        if (h.transferId == null || h.transferId.isBlank()) return;
        String sender = (h.senderName != null && !h.senderName.isBlank()) ? h.senderName : "Player";
        ChunkAcc acc = incomingChunks.computeIfAbsent(
                h.transferId,
                k -> new ChunkAcc(sender, h.note != null ? h.note : "", h.totalChunks)
        );
        byte[] complete = acc.add(h.chunkIndex, data);
        if (complete == null) return;
        incomingChunks.remove(h.transferId);

        try {
            TransitNetwork decoded = TransitShareCodec.decodeGzipBytes(complete);
            String netName = decoded.networkName != null ? decoded.networkName : "Transit Network";
            int stCount = decoded.stations != null ? decoded.stations.size() : 0;
            int lnCount = decoded.lines != null ? decoded.lines.size() : 0;
            IncomingShare share = new IncomingShare(
                    UUID.randomUUID().toString(),
                    acc.senderName,
                    netName,
                    acc.note,
                    stCount,
                    lnCount,
                    System.currentTimeMillis(),
                    decoded
            );
            inbox.add(0, share);
            while (inbox.size() > MAX_INBOX_ITEMS) {
                inbox.remove(inbox.size() - 1);
            }
            MubWidgets.ToastHost.push(
                    acc.senderName + " shared '" + netName + "' (" + stCount + " stn, " + lnCount + " lines) — open [N] -> SHARE",
                    SemanticColor.FOCUS
            );
        } catch (Exception e) {
            LOG.warn("[Neurath] Failed decoding incoming shared diagram from {}", acc.senderName, e);
            MubWidgets.ToastHost.push("Received unreadable diagram from " + acc.senderName, SemanticColor.DANGER);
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
}
