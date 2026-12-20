package dev.liskov.extras.neurath.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;

/**
 * Non-destructive merger for combining an incoming {@link TransitNetwork} into an active target
 * network without clobbering unrelated stations, lines, folders, or transfer links.
 */
public final class TransitNetworkMerger {
    public record MergeReport(
            int stationsAdded,
            int stationsUpdated,
            int linesAdded,
            int linesUpdated,
            int foldersAdded,
            int foldersUpdated,
            int transfersAdded
    ) {
        public String summaryText() {
            StringBuilder sb = new StringBuilder();
            appendPart(sb, stationsAdded, stationsUpdated, "station");
            appendPart(sb, linesAdded, linesUpdated, "line");
            if (foldersAdded > 0 || foldersUpdated > 0) {
                appendPart(sb, foldersAdded, foldersUpdated, "folder");
            }
            if (transfersAdded > 0) {
                if (!sb.isEmpty()) sb.append(", ");
                sb.append('+').append(transfersAdded).append(transfersAdded == 1 ? " transfer" : " transfers");
            }
            return sb.isEmpty() ? "No changes (already up to date)" : sb.toString();
        }

        private static void appendPart(StringBuilder sb, int added, int updated, String noun) {
            if (added == 0 && updated == 0) return;
            if (!sb.isEmpty()) sb.append(", ");
            if (added > 0) {
                sb.append('+').append(added).append(' ').append(added == 1 ? noun : noun + "s");
                if (updated > 0) {
                    sb.append(" (").append(updated).append(" updated)");
                }
            } else {
                sb.append(updated).append(' ').append(updated == 1 ? noun : noun + "s").append(" updated");
            }
        }
    }

    private TransitNetworkMerger() {}

    public static MergeReport mergeInto(TransitNetwork target, TransitNetwork incoming) {
        if (target == null) {
            throw new IllegalArgumentException("Target transit network must not be null.");
        }
        if (target.stations == null) target.stations = new LinkedHashMap<>();
        if (target.lines == null) target.lines = new LinkedHashMap<>();
        if (target.folders == null) target.folders = new ArrayList<>();
        if (target.transfers == null) target.transfers = new ArrayList<>();

        TransitNetwork copy = TransitShareCodec.deepCopy(incoming);

        // Remove auto-created empty placeholder line (e.g. M1 with 0 stops) when merging into an empty network
        if (target.stations.isEmpty() && target.lines.size() == 1 && !copy.lines.isEmpty()) {
            TransitLine sole = target.lines.values().iterator().next();
            if (sole != null && sole.uniqueStopCount() == 0) {
                target.lines.clear();
            }
        }

        if ((target.networkName == null || target.networkName.isBlank()
                || "Default Transit Network".equals(target.networkName))
                && copy.networkName != null && !copy.networkName.isBlank()
                && !"Default Transit Network".equals(copy.networkName)
                && !"Imported Transit Network".equals(copy.networkName)) {
            target.networkName = copy.networkName;
        }

        int foldersAdded = 0;
        int foldersUpdated = 0;
        for (LineFolder incomingFolder : copy.folders) {
            LineFolder existing = target.findFolder(incomingFolder.id);
            if (existing != null) {
                existing.name = incomingFolder.name;
                existing.rgbColor = incomingFolder.rgbColor;
                existing.visible = incomingFolder.visible;
                existing.collapsed = incomingFolder.collapsed;
                foldersUpdated++;
            } else {
                target.folders.add(incomingFolder);
                foldersAdded++;
            }
        }

        int stationsAdded = 0;
        int stationsUpdated = 0;
        for (Station s : copy.stations.values()) {
            if (target.stations.containsKey(s.id)) {
                stationsUpdated++;
            } else {
                stationsAdded++;
            }
            target.stations.put(s.id, s);
        }

        int linesAdded = 0;
        int linesUpdated = 0;
        for (TransitLine l : copy.lines.values()) {
            if (target.lines.containsKey(l.id)) {
                linesUpdated++;
            } else {
                linesAdded++;
            }
            target.lines.put(l.id, l);
        }

        int transfersAdded = 0;
        for (TransferLink t : copy.transfers) {
            if (!target.stations.containsKey(t.fromStationId) || !target.stations.containsKey(t.toStationId)) {
                continue;
            }
            boolean exists = false;
            for (TransferLink cur : target.transfers) {
                if (cur != null && cur.connects(t.fromStationId, t.toStationId)) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                target.transfers.add(t);
                transfersAdded++;
            }
        }

        return new MergeReport(
                stationsAdded,
                stationsUpdated,
                linesAdded,
                linesUpdated,
                foldersAdded,
                foldersUpdated,
                transfersAdded
        );
    }
}
