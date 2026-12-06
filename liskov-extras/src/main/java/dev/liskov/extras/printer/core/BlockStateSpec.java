package dev.liskov.extras.printer.core;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure-Java canonical BlockState string parser and formatter
 * ({@code namespace:block_id[prop1=val1,prop2=val2]}).
 */
public record BlockStateSpec(String blockId, Map<String, String> properties) {
    public BlockStateSpec {
        if (blockId == null || blockId.isBlank()) {
            throw new IllegalArgumentException("blockId must not be blank");
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        if (properties != null) {
            sorted.putAll(properties);
        }
        properties = Collections.unmodifiableMap(sorted);
    }

    /**
     * Parses a canonical blockstate string. Returns {@code null} on malformed input.
     */
    public static BlockStateSpec parse(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty() || s.length() > PrinterWireConstants.MAX_STATE_STRING_LEN) return null;

        int open = s.indexOf('[');
        if (open < 0) {
            if (s.indexOf(']') >= 0 || !isValidId(s)) return null;
            return new BlockStateSpec(s, Map.of());
        }

        if (!s.endsWith("]") || open == 0) return null;
        String id = s.substring(0, open).trim();
        if (!isValidId(id)) return null;

        String body = s.substring(open + 1, s.length() - 1).trim();
        if (body.isEmpty()) {
            return new BlockStateSpec(id, Map.of());
        }

        TreeMap<String, String> props = new TreeMap<>();
        String[] parts = body.split(",");
        for (String part : parts) {
            int eq = part.indexOf('=');
            if (eq <= 0 || eq >= part.length() - 1) return null;
            String k = part.substring(0, eq).trim();
            String v = part.substring(eq + 1).trim();
            if (k.isEmpty() || v.isEmpty() || k.indexOf('=') >= 0 || v.indexOf('=') >= 0) return null;
            if (k.indexOf('[') >= 0 || k.indexOf(']') >= 0 || v.indexOf('[') >= 0 || v.indexOf(']') >= 0) return null;
            props.put(k, v);
        }
        return new BlockStateSpec(id, props);
    }

    private static boolean isValidId(String id) {
        int colon = id.indexOf(':');
        if (colon <= 0 || colon >= id.length() - 1) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.' || c == '/' || c == ':';
            if (!ok) return false;
        }
        return true;
    }

    public String format() {
        if (properties.isEmpty()) return blockId;
        StringBuilder sb = new StringBuilder(blockId.length() + properties.size() * 16);
        sb.append(blockId).append('[');
        boolean first = true;
        for (var e : properties.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        sb.append(']');
        return sb.toString();
    }
}
