package dev.liskov.extras.neurath.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TransitNetworkMergerTest {

    @Test
    void mergesDisjointNetworksAndReplacesEmptyPlaceholder() {
        TransitNetwork target = new TransitNetwork();
        target.addLine(new TransitLine("placeholder", "M1", "M1 Central Metro", TransitMode.METRO, 0xF45B69));

        TransitNetwork incoming = new TransitNetwork();
        incoming.networkName = "Ring Network";
        incoming.addFolder(new LineFolder("f1", "S-Bahn", 0x008D4F));
        Station a = incoming.addStation(new Station("a", "ALP", "Alpha", TransitMode.RAIL, "minecraft:overworld", 0, 64, 0));
        Station b = incoming.addStation(new Station("b", "BET", "Beta", TransitMode.RAIL, "minecraft:overworld", 100, 64, 0));
        TransitLine s1 = incoming.addLine(new TransitLine("s1", "S1", "Ring", TransitMode.RAIL, 0x008D4F));
        s1.folderId = "f1";
        s1.connectStops(a.id, b.id);
        incoming.addTransfer(a.id, b.id, "Walkway");

        TransitNetworkMerger.MergeReport report = TransitNetworkMerger.mergeInto(target, incoming);
        assertEquals(2, report.stationsAdded());
        assertEquals(0, report.stationsUpdated());
        assertEquals(1, report.linesAdded());
        assertEquals(1, report.foldersAdded());
        assertEquals(1, report.transfersAdded());

        assertEquals("Ring Network", target.networkName);
        assertFalse(target.lines.containsKey("placeholder"));
        assertTrue(target.lines.containsKey("s1"));
        assertEquals(2, target.stations.size());
        assertEquals(1, target.transfers.size());

        // Deep copy isolation: mutating incoming must not mutate target
        incoming.stations.get("a").name = "Mutated";
        assertEquals("Alpha", target.stations.get("a").name);
    }

    @Test
    void updatesMatchingIdsAndDeduplicatesTransfers() {
        TransitNetwork target = new TransitNetwork();
        target.networkName = "City A";
        target.addFolder(new LineFolder("f1", "Metro", 0x112233));
        target.addStation(new Station("a", "ALP", "Alpha", TransitMode.METRO, "minecraft:overworld", 0, 64, 0));
        target.addStation(new Station("b", "BET", "Beta", TransitMode.METRO, "minecraft:overworld", 50, 64, 0));
        TransitLine l1 = target.addLine(new TransitLine("l1", "U1", "Line 1", TransitMode.METRO, 0xAA0000));
        l1.connectStops("a", "b");
        target.addTransfer("a", "b", "Existing Link");

        TransitNetwork incoming = new TransitNetwork();
        incoming.networkName = "City B";
        incoming.addFolder(new LineFolder("f1", "Metro Renamed", 0x445566));
        incoming.addStation(new Station("a", "ALP", "Alpha Central", TransitMode.METRO, "minecraft:overworld", 0, 64, 0));
        incoming.addStation(new Station("c", "GAM", "Gamma", TransitMode.TRAM, "minecraft:overworld", 120, 64, 40));
        TransitLine l1Updated = incoming.addLine(new TransitLine("l1", "U1", "Line 1 Express", TransitMode.METRO, 0xBB0000));
        l1Updated.connectStops("a", "c");
        incoming.addTransfer("b", "a", "Duplicate reversed link");
        incoming.addTransfer("a", "c", "New transfer");

        TransitNetworkMerger.MergeReport report = TransitNetworkMerger.mergeInto(target, incoming);
        assertEquals(1, report.stationsAdded());
        assertEquals(1, report.stationsUpdated());
        assertEquals(0, report.linesAdded());
        assertEquals(1, report.linesUpdated());
        assertEquals(0, report.foldersAdded());
        assertEquals(1, report.foldersUpdated());
        assertEquals(1, report.transfersAdded());

        assertEquals("City A", target.networkName);
        assertEquals("Alpha Central", target.stations.get("a").name);
        assertEquals("Metro Renamed", target.folders.get(0).name);
        assertEquals(2, target.transfers.size());
        assertTrue(report.summaryText().contains("+1 station"));
    }
}
