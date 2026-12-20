package dev.liskov.extras.neurath.core;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class TransitShareCodecTest {

    private static TransitNetwork sampleNetwork() {
        TransitNetwork net = new TransitNetwork();
        net.networkName = "Berlin Metro";
        net.lineThickness = 5.5f;

        LineFolder ubahn = net.addFolder(new LineFolder("f-ubahn", "U-Bahn", 0x0052A5));
        ubahn.collapsed = true;

        Station alex = new Station("st-alex", "ALEX", "Alexanderplatz", TransitMode.METRO, "minecraft:overworld", 100, 64, -50);
        alex.toggleMode(TransitMode.RAIL);
        alex.toggleSign(StationSign.SBAHN);
        alex.pinAt(120f, 80f);
        alex.notes = "Main interchange";
        net.addStation(alex);

        Station zoo = new Station("st-zoo", "ZOO", "Zoologischer Garten", TransitMode.METRO, "minecraft:overworld", -240, 64, 110);
        zoo.extension = true;
        net.addStation(zoo);

        Station nether = new Station("st-neth", "NETH", "Nether Hub", TransitMode.NETHER, "minecraft:the_nether", 12, 120, -6);
        net.addStation(nether);

        TransitLine u2 = new TransitLine("ln-u2", "U2", "Ruhleben - Pankow", TransitMode.METRO, 0xDA421E);
        u2.folderId = ubahn.id;
        u2.connectStops(alex.id, zoo.id);
        u2.branches.add(new TransitLine.LineBranch("Spur", List.of(alex.id, nether.id)));
        u2.branches.get(1).extension = true;
        net.addLine(u2);

        net.addTransfer(alex.id, nether.id, "Portal Link");
        return net;
    }

    @Test
    void roundTripsShareCodePreservingFullStructure() {
        TransitNetwork original = sampleNetwork();
        String code = TransitShareCodec.encode(original);

        assertTrue(code.startsWith(TransitShareCodec.PREFIX));
        assertFalse(code.chars().anyMatch(Character::isWhitespace));
        assertTrue(code.length() < TransitStorage.toJson(original).length());

        TransitNetwork decoded = TransitShareCodec.decode(code);
        assertEquals("Berlin Metro", decoded.networkName);
        assertEquals(5.5f, decoded.lineThickness, 0.01f);
        assertEquals(1, decoded.folders.size());
        assertTrue(decoded.folders.get(0).collapsed);
        assertEquals(3, decoded.stations.size());

        Station alex = decoded.stations.get("st-alex");
        assertNotNull(alex);
        assertTrue(alex.diagramPinned);
        assertEquals(120f, alex.diagramX, 0.01f);
        assertEquals("Main interchange", alex.notes);
        assertTrue(alex.modes.contains(TransitMode.RAIL));
        assertTrue(alex.signs.contains(StationSign.SBAHN));

        Station zoo = decoded.stations.get("st-zoo");
        assertTrue(zoo.extension);

        TransitLine u2 = decoded.lines.get("ln-u2");
        assertNotNull(u2);
        assertEquals("f-ubahn", u2.folderId);
        assertEquals(2, u2.branches.size());
        assertTrue(u2.branches.get(1).extension);
        assertEquals(1, decoded.transfers.size());
        assertTrue(decoded.transfers.get(0).crossDimension);
    }

    @Test
    void decodesLineWrappedMarkdownFencedAndRawJsonInputs() {
        TransitNetwork original = sampleNetwork();
        String code = TransitShareCodec.encode(original);

        String wrapped = "```\n  " + code.substring(0, 20) + "\n  " + code.substring(20) + "\n```";
        TransitNetwork fromWrapped = TransitShareCodec.decode(wrapped);
        assertEquals("Berlin Metro", fromWrapped.networkName);
        assertEquals(3, fromWrapped.stations.size());

        String lowerPrefix = "\"neurath1:" + code.substring(TransitShareCodec.PREFIX.length()) + "\"";
        TransitNetwork fromQuoted = TransitShareCodec.decode(lowerPrefix);
        assertEquals(1, fromQuoted.lines.size());

        String rawJson = TransitStorage.toJson(original);
        TransitNetwork fromJson = TransitShareCodec.decode(rawJson);
        assertEquals(3, fromJson.stations.size());
        assertTrue(TransitShareCodec.looksLikeShareInput(code));
        assertTrue(TransitShareCodec.looksLikeShareInput(rawJson));
        assertFalse(TransitShareCodec.looksLikeShareInput("hello world"));
    }

    @Test
    void rejectsMalformedInputsAndZipBombs() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> TransitShareCodec.decode(null));
        assertThrows(IllegalArgumentException.class, () -> TransitShareCodec.decode("   "));
        assertThrows(IllegalArgumentException.class, () -> TransitShareCodec.decode("not-a-code"));
        assertThrows(IllegalArgumentException.class, () -> TransitShareCodec.decode("NEURATH1:"));
        assertThrows(IllegalArgumentException.class, () -> TransitShareCodec.decode("NEURATH1:!!!invalid!!!"));
        assertThrows(IllegalArgumentException.class, () -> TransitShareCodec.decode("[1, 2, 3]"));

        // Construct a > 4 MiB gzip payload to verify zip-bomb guard
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(baos)) {
            byte[] zeros = new byte[64 * 1024];
            for (int i = 0; i < 80; i++) { // 5 MiB
                gz.write(zeros);
            }
        }
        byte[] bomb = baos.toByteArray();
        assertThrows(IllegalArgumentException.class, () -> TransitShareCodec.decodeGzipBytes(bomb));
    }

    @Test
    void sanitizesPartialJsonAndDropsDanglingReferences() {
        String partialJson = """
                {
                  "stations": {
                    "s1": { "id": "s1", "name": "Central" }
                  },
                  "lines": {
                    "l1": {
                      "id": "l1",
                      "branches": [
                        { "stationIds": ["s1", "missing-station"] }
                      ]
                    }
                  },
                  "transfers": [
                    { "fromStationId": "s1", "toStationId": "missing-station" },
                    { "fromStationId": "s1", "toStationId": "s1" }
                  ]
                }
                """;
        TransitNetwork clean = TransitShareCodec.decode(partialJson);
        assertNotNull(clean.networkName);
        assertEquals("CENT", clean.stations.get("s1").code);
        assertEquals(List.of("s1"), clean.lines.get("l1").branches.get(0).stationIds);
        assertTrue(clean.transfers.isEmpty());
        assertEquals("Default Transit Network", TransitShareCodec.decodeJson("{}").networkName);
        assertEquals("Imported Transit Network", TransitShareCodec.decodeJson("{\"networkName\":\"  \"}").networkName);

        byte[] empty = "".getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> TransitShareCodec.decodeGzipBytes(empty));
    }
}
