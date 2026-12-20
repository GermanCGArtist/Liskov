package dev.liskov.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExplorerCoreHelpersTest {

    @TempDir
    Path tempDir;

    @Test
    void isSameOrDescendantHandlesNestingAndPrefixTrap() {
        Path parent = tempDir.resolve("foo");
        Path child = parent.resolve("bar").resolve("baz.txt");
        Path siblingWithPrefix = tempDir.resolve("foobar");

        assertTrue(LiskovPaths.isSameOrDescendant(parent, parent));
        assertTrue(LiskovPaths.isSameOrDescendant(child, parent));
        assertFalse(LiskovPaths.isSameOrDescendant(siblingWithPrefix, parent));
        assertFalse(LiskovPaths.isSameOrDescendant(null, parent));
        assertFalse(LiskovPaths.isSameOrDescendant(parent, null));
    }

    @Test
    void defaultNamespaceForRoutesByFileType() throws Exception {
        LiskovFs fs = LiskovFs.init(tempDir.resolve("game"), tempDir.resolve("cfg"));
        assertEquals("schematics", fs.defaultNamespaceFor(FileTypeRegistry.LITEMATIC));
        assertEquals("schematics", fs.defaultNamespaceFor(FileTypeRegistry.VPROJ));
        assertEquals("schematics", fs.defaultNamespaceFor(FileTypeRegistry.LASM));
        assertEquals("manhattan", fs.defaultNamespaceFor(FileTypeRegistry.MPROJ));
        assertEquals("manhattan", fs.defaultNamespaceFor(FileTypeRegistry.MSCRIPT));
        assertEquals("manhattan", fs.defaultNamespaceFor(FileTypeRegistry.MCAP));
        assertEquals("heavymatica", fs.defaultNamespaceFor(FileTypeRegistry.HEAVYMATIC));
        assertEquals("schematics", fs.defaultNamespaceFor(FileTypeRegistry.GENERIC));
        assertEquals("schematics", fs.defaultNamespaceFor(null));
    }

    @Test
    void deletePermanentlyRemovesOnlyTargetItem() throws Exception {
        Path trashDir = tempDir.resolve("trash");
        TrashManager trash = new TrashManager(trashDir);

        Path a = tempDir.resolve("a.txt");
        Path b = tempDir.resolve("b.txt");
        Files.writeString(a, "alpha");
        Files.writeString(b, "beta");

        TrashManager.TrashedItem tiA = trash.moveToTrash(a, "log");
        TrashManager.TrashedItem tiB = trash.moveToTrash(b, "log");

        assertEquals(2, trash.list().size());
        assertTrue(trash.deletePermanently(tiA.id));
        assertFalse(trash.deletePermanently(tiA.id));
        assertEquals(1, trash.list().size());
        assertEquals(tiB.id, trash.list().get(0).id);
        assertFalse(Files.exists(trashDir.resolve(tiA.storedName)));
        assertTrue(Files.exists(trashDir.resolve(tiB.storedName)));
    }
}
