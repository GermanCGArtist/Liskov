package dev.liskov.extras.neurath.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class NeurathServerConfigTest {
    private static final UUID ALICE = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final UUID BOB = UUID.fromString("66666666-7777-8888-9999-000000000000");

    @Test
    void writesDefaultsWhenMissing(@TempDir Path dir) throws Exception {
        NeurathServerConfig cfg = NeurathServerConfig.loadOrCreate(dir);
        assertTrue(Files.isRegularFile(dir.resolve(NeurathServerConfig.FILE_NAME)));
        assertEquals(NeurathServerConfig.Access.EVERYONE, cfg.spectate.mode());
        assertEquals(NeurathServerConfig.Access.OP, cfg.teleport.mode());
        assertEquals(2, cfg.clampedOpLevel());
        assertTrue(cfg.usePermissionNodes);
        assertTrue(cfg.spectate.grants(ALICE, "Alice"));
        assertFalse(cfg.teleport.grants(ALICE, "Alice"));

        // Reading the written file back gives the same defaults
        NeurathServerConfig again = NeurathServerConfig.loadOrCreate(dir);
        assertEquals(NeurathServerConfig.Access.EVERYONE, again.spectate.mode());
    }

    @Test
    void everyoneAndAllowlistModes() {
        NeurathServerConfig cfg = NeurathServerConfig.parse("""
                {
                  "spectate": { "access": "everyone" },
                  "teleport": { "access": "Allowlist", "allowlist": ["alice", "%s"] }
                }
                """.formatted(BOB.toString().toUpperCase()));

        assertTrue(cfg.spectate.grants(ALICE, "Alice"));
        assertTrue(cfg.spectate.grants(BOB, "Bob"));

        assertTrue(cfg.teleport.grants(ALICE, "Alice"), "names match case-insensitively");
        assertTrue(cfg.teleport.grants(BOB, "Renamed"), "UUIDs match case-insensitively");
        assertFalse(cfg.teleport.grants(UUID.randomUUID(), "Mallory"));
    }

    @Test
    void missingAndInvalidFieldsFallBackSafely() {
        NeurathServerConfig cfg = NeurathServerConfig.parse("""
                { "opLevel": 9, "spectate": { "access": "nonsense", "allowlist": null }, "teleport": null }
                """);
        assertEquals(4, cfg.clampedOpLevel());
        assertEquals(NeurathServerConfig.Access.OP, cfg.spectate.mode());
        assertNotNull(cfg.spectate.allowlist);
        assertNotNull(cfg.teleport);
        assertFalse(cfg.teleport.grants(ALICE, "Alice"));

        NeurathServerConfig empty = NeurathServerConfig.parse("{}");
        assertEquals(2, empty.clampedOpLevel());
        assertTrue(empty.usePermissionNodes);
    }
}
