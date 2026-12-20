package dev.liskov.extras.neurath.core;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Portable codec for sharing {@link TransitNetwork} diagrams as compact clipboard share codes
 * ({@code NEURATH1:<base64url(gzip(json))>}), raw GZIP bytes (for {@code neurath:share} packets),
 * or {@code .ntransit} JSON documents, with structural sanitization and zip-bomb protection.
 */
public final class TransitShareCodec {
    public static final String PREFIX = "NEURATH1:";
    public static final int MAX_DECOMPRESSED_BYTES = 4 * 1024 * 1024;
    public static final int MAX_ENCODED_CHARS = 2 * 1024 * 1024;

    private static final Gson COMPACT_GSON = new Gson();

    public record NetworkSummary(
            String networkName,
            int stationCount,
            int lineCount,
            int folderCount,
            int transferCount,
            List<String> dimensions
    ) {}

    private TransitShareCodec() {}

    public static String toCompactJson(TransitNetwork network) {
        TransitNetwork clean = sanitize(deepCopyRaw(network));
        return COMPACT_GSON.toJson(clean);
    }

    public static byte[] encodeGzipBytes(TransitNetwork network) throws IOException {
        byte[] jsonBytes = toCompactJson(network).getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.min(4096, jsonBytes.length));
        try (GZIPOutputStream gzip = new GZIPOutputStream(baos)) {
            gzip.write(jsonBytes);
        }
        return baos.toByteArray();
    }

    public static TransitNetwork decodeGzipBytes(byte[] gzipBytes) throws IOException {
        if (gzipBytes == null || gzipBytes.length == 0) {
            throw new IllegalArgumentException("Share payload is empty.");
        }
        byte[] buffer = new byte[8192];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int total = 0;
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(gzipBytes))) {
            int read;
            while ((read = gzip.read(buffer)) != -1) {
                total += read;
                if (total > MAX_DECOMPRESSED_BYTES) {
                    throw new IllegalArgumentException("Share payload exceeds maximum size (" + MAX_DECOMPRESSED_BYTES + " bytes).");
                }
                out.write(buffer, 0, read);
            }
        }
        String json = out.toString(StandardCharsets.UTF_8);
        return decodeJson(json);
    }

    public static String encode(TransitNetwork network) {
        try {
            byte[] gz = encodeGzipBytes(network);
            return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(gz);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to encode transit network", e);
        }
    }

    public static TransitNetwork decode(String rawInput) {
        if (rawInput == null || rawInput.isBlank()) {
            throw new IllegalArgumentException("Input is empty.");
        }
        String cleaned = stripWrappers(rawInput);
        if (cleaned.isEmpty()) {
            throw new IllegalArgumentException("Input is empty.");
        }
        if (cleaned.length() > MAX_ENCODED_CHARS) {
            throw new IllegalArgumentException("Input exceeds maximum supported length.");
        }

        if (cleaned.length() >= PREFIX.length()
                && cleaned.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            String body = cleaned.substring(PREFIX.length()).replaceAll("\\s+", "");
            if (body.isEmpty()) {
                throw new IllegalArgumentException("Share code has no payload after " + PREFIX);
            }
            byte[] gz;
            try {
                gz = Base64.getUrlDecoder().decode(body);
            } catch (IllegalArgumentException urlErr) {
                try {
                    gz = Base64.getDecoder().decode(body);
                } catch (IllegalArgumentException stdErr) {
                    throw new IllegalArgumentException("Invalid base64 in share code.", stdErr);
                }
            }
            try {
                return decodeGzipBytes(gz);
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (IOException e) {
                throw new IllegalArgumentException("Corrupted or invalid share code data.", e);
            }
        }

        if (cleaned.startsWith("{")) {
            return decodeJson(cleaned);
        }

        throw new IllegalArgumentException("Unrecognized format. Paste a NEURATH1:... share code or .ntransit JSON.");
    }

    public static TransitNetwork decodeJson(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("JSON input is empty.");
        }
        try {
            JsonElement el = JsonParser.parseString(json);
            if (el == null || !el.isJsonObject()) {
                throw new IllegalArgumentException("Expected a JSON object for transit network.");
            }
            TransitNetwork parsed = COMPACT_GSON.fromJson(el, TransitNetwork.class);
            if (parsed == null) {
                throw new IllegalArgumentException("Failed to parse transit network JSON.");
            }
            return sanitize(parsed);
        } catch (JsonSyntaxException e) {
            throw new IllegalArgumentException("Invalid JSON syntax: " + e.getMessage(), e);
        }
    }

    public static TransitNetwork sanitize(TransitNetwork input) {
        if (input == null) {
            return new TransitNetwork();
        }
        if (input.schemaVersion <= 0) {
            input.schemaVersion = 1;
        }
        if (input.networkName == null || input.networkName.isBlank()) {
            input.networkName = "Imported Transit Network";
        } else {
            input.networkName = input.networkName.trim();
        }
        input.lineThickness = input.effectiveLineThickness();

        // Sanitize folders
        List<LineFolder> cleanFolders = new ArrayList<>();
        Set<String> seenFolderIds = new LinkedHashSet<>();
        if (input.folders != null) {
            for (LineFolder f : input.folders) {
                if (f == null) continue;
                if (f.id == null || f.id.isBlank()) {
                    f.id = UUID.randomUUID().toString();
                }
                if (!seenFolderIds.add(f.id)) continue;
                f.name = (f.name == null || f.name.isBlank()) ? "System" : f.name.trim();
                f.rgbColor = f.rgbColor & 0xFFFFFF;
                cleanFolders.add(f);
            }
        }
        input.folders = cleanFolders;

        // Sanitize stations
        Map<String, Station> cleanStations = new LinkedHashMap<>();
        if (input.stations != null) {
            for (Station s : input.stations.values()) {
                if (s == null) continue;
                if (s.id == null || s.id.isBlank()) {
                    s.id = UUID.randomUUID().toString();
                }
                s.name = (s.name == null || s.name.isBlank()) ? "Station" : s.name.trim();
                s.code = Station.sanitizeCode(s.code, s.name);
                if (s.mode == null) {
                    s.mode = TransitMode.METRO;
                }
                Set<TransitMode> cleanModes = new LinkedHashSet<>();
                if (s.modes != null) {
                    for (TransitMode m : s.modes) {
                        if (m != null) cleanModes.add(m);
                    }
                }
                if (cleanModes.isEmpty()) {
                    cleanModes.add(s.mode);
                }
                s.modes = cleanModes;
                if (!s.modes.contains(s.mode)) {
                    s.mode = s.modes.iterator().next();
                }
                List<StationSign> cleanSigns = new ArrayList<>();
                if (s.signs != null) {
                    for (StationSign sign : s.signs) {
                        if (sign != null && !cleanSigns.contains(sign)) {
                            cleanSigns.add(sign);
                        }
                    }
                }
                s.signs = cleanSigns;
                if (s.dimensionId == null || s.dimensionId.isBlank()) {
                    s.dimensionId = "minecraft:overworld";
                } else {
                    s.dimensionId = s.dimensionId.trim();
                }
                if (s.notes == null) {
                    s.notes = "";
                }
                cleanStations.put(s.id, s);
            }
        }
        input.stations = cleanStations;

        // Sanitize lines
        Map<String, TransitLine> cleanLines = new LinkedHashMap<>();
        if (input.lines != null) {
            for (TransitLine l : input.lines.values()) {
                if (l == null) continue;
                if (l.id == null || l.id.isBlank()) {
                    l.id = UUID.randomUUID().toString();
                }
                l.code = (l.code == null || l.code.isBlank()) ? "L1" : l.code.trim().toUpperCase();
                l.name = (l.name == null || l.name.isBlank()) ? l.code : l.name.trim();
                if (l.mode == null) {
                    l.mode = TransitMode.METRO;
                }
                l.rgbColor = l.rgbColor & 0xFFFFFF;
                if (l.folderId == null) {
                    l.folderId = "";
                }
                List<TransitLine.LineBranch> cleanBranches = new ArrayList<>();
                if (l.branches != null) {
                    for (TransitLine.LineBranch b : l.branches) {
                        if (b == null) continue;
                        b.name = (b.name == null || b.name.isBlank()) ? "Main" : b.name.trim();
                        List<String> validStops = new ArrayList<>();
                        if (b.stationIds != null) {
                            for (String sid : b.stationIds) {
                                if (sid != null && !sid.isBlank() && cleanStations.containsKey(sid)) {
                                    validStops.add(sid);
                                }
                            }
                        }
                        b.stationIds = validStops;
                        cleanBranches.add(b);
                    }
                }
                l.branches = cleanBranches;
                cleanLines.put(l.id, l);
            }
        }
        input.lines = cleanLines;

        // Sanitize transfers
        List<TransferLink> cleanTransfers = new ArrayList<>();
        if (input.transfers != null) {
            for (TransferLink t : input.transfers) {
                if (t == null) continue;
                if (t.fromStationId == null || t.toStationId == null || t.fromStationId.equals(t.toStationId)) continue;
                if (!cleanStations.containsKey(t.fromStationId) || !cleanStations.containsKey(t.toStationId)) continue;
                boolean duplicate = false;
                for (TransferLink existing : cleanTransfers) {
                    if (existing.connects(t.fromStationId, t.toStationId)) {
                        duplicate = true;
                        break;
                    }
                }
                if (duplicate) continue;
                if (t.id == null || t.id.isBlank()) {
                    t.id = UUID.randomUUID().toString();
                }
                if (t.label == null || t.label.isBlank()) {
                    t.label = t.crossDimension ? "Portal Link" : "Transfer";
                }
                cleanTransfers.add(t);
            }
        }
        input.transfers = cleanTransfers;
        return input;
    }

    public static TransitNetwork deepCopy(TransitNetwork network) {
        return sanitize(deepCopyRaw(network));
    }

    private static TransitNetwork deepCopyRaw(TransitNetwork network) {
        if (network == null) return new TransitNetwork();
        String json = COMPACT_GSON.toJson(network);
        TransitNetwork copy = COMPACT_GSON.fromJson(json, TransitNetwork.class);
        return copy != null ? copy : new TransitNetwork();
    }

    public static NetworkSummary summarize(TransitNetwork network) {
        TransitNetwork n = network == null ? new TransitNetwork() : network;
        String name = (n.networkName == null || n.networkName.isBlank()) ? "Transit Network" : n.networkName.trim();
        int stCount = n.stations != null ? n.stations.size() : 0;
        int lnCount = n.lines != null ? n.lines.size() : 0;
        int flCount = n.folders != null ? n.folders.size() : 0;
        int trCount = n.transfers != null ? n.transfers.size() : 0;
        Set<String> dims = new LinkedHashSet<>();
        if (n.stations != null) {
            for (Station s : n.stations.values()) {
                if (s != null) {
                    dims.add(s.shortDimensionName());
                }
            }
        }
        List<String> sortedDims = new ArrayList<>(dims);
        sortedDims.sort(String::compareToIgnoreCase);
        return new NetworkSummary(name, stCount, lnCount, flCount, trCount, List.copyOf(sortedDims));
    }

    public static boolean looksLikeShareInput(String text) {
        if (text == null || text.isBlank()) return false;
        String cleaned = stripWrappers(text);
        if (cleaned.length() >= PREFIX.length()
                && cleaned.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            return true;
        }
        return cleaned.startsWith("{") && (cleaned.contains("\"stations\"") || cleaned.contains("\"lines\""));
    }

    private static String stripWrappers(String raw) {
        String s = raw.trim();
        // Strip surrounding Markdown code fences (e.g. ```text ... ``` or ``` ... ```)
        if (s.startsWith("```") && s.endsWith("```") && s.length() >= 6) {
            int firstNewline = s.indexOf('\n');
            if (firstNewline >= 0 && firstNewline < s.length() - 3) {
                s = s.substring(firstNewline + 1, s.length() - 3).trim();
            } else {
                s = s.substring(3, s.length() - 3).trim();
            }
        }
        // Strip matching surrounding quotes
        if (s.length() >= 2) {
            char first = s.charAt(0);
            char last = s.charAt(s.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                s = s.substring(1, s.length() - 1).trim();
            }
        }
        return s;
    }
}
