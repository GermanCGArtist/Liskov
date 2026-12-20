package dev.liskov.ui.explorer;

import dev.liskov.core.DriveMount;
import dev.liskov.core.LiskovFs;
import dev.liskov.core.sync.SyncWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirectoryCacheTest {

    @TempDir
    Path tempDir;

    @Test
    void cachesListingsUntilInvalidated() throws Exception {
        LiskovFs fs = LiskovFs.init(tempDir.resolve("game"), tempDir.resolve("cfg"));
        Path dir = fs.schematicsDir();
        Files.writeString(dir.resolve("one.litematic"), "1");

        DirectoryCache cache = new DirectoryCache(60_000L);
        var first = cache.listDir(fs.drives().local(), dir, fs, null, List.of());
        assertEquals(1, first.size());

        // Add file directly on disk; cache should still return old snapshot until invalidated
        Files.writeString(dir.resolve("two.litematic"), "222");
        assertEquals(1, cache.listDir(fs.drives().local(), dir, fs, null, List.of()).size());

        cache.invalidateDir(fs.drives().local().driveId(), dir);
        assertEquals(2, cache.listDir(fs.drives().local(), dir, fs, null, List.of()).size());
    }

    @Test
    void sortsBySizeAndKeepsFoldersFirst() throws Exception {
        LiskovFs fs = LiskovFs.init(tempDir.resolve("game2"), tempDir.resolve("cfg2"));
        Path dir = fs.schematicsDir();
        Files.createDirectories(dir.resolve("z_folder"));
        Files.writeString(dir.resolve("big.litematic"), "1234567890");
        Files.writeString(dir.resolve("small.litematic"), "1");

        DirectoryCache cache = new DirectoryCache();
        var entries = cache.listDir(fs.drives().local(), dir, fs, null, List.of());
        var sortedAsc = cache.filterAndSort(entries, "", null, ExplorerWindowState.SortColumn.SIZE, true);
        assertEquals("z_folder", sortedAsc.get(0).name());
        assertEquals("small.litematic", sortedAsc.get(1).name());
        assertEquals("big.litematic", sortedAsc.get(2).name());

        var sortedDesc = cache.filterAndSort(entries, "", null, ExplorerWindowState.SortColumn.SIZE, false);
        assertEquals("z_folder", sortedDesc.get(0).name());
        assertEquals("big.litematic", sortedDesc.get(1).name());
        assertEquals("small.litematic", sortedDesc.get(2).name());
    }

    @Test
    void mergesCloudOnlyServerEntriesAndSynthesizesSubfolders() throws Exception {
        LiskovFs fs = LiskovFs.init(tempDir.resolve("game3"), tempDir.resolve("cfg3"));
        DriveMount srv = fs.drives().mountServerOnline("srv-1", "Test Server");

        SyncWire.RepoEntry rootCloud = new SyncWire.RepoEntry();
        rootCloud.relativePath = "castle.litematic";
        rootCloud.versionNum = 3;
        SyncWire.RepoEntry nestedCloud = new SyncWire.RepoEntry();
        nestedCloud.relativePath = "bases/tower.litematic";
        nestedCloud.versionNum = 2;

        SyncWire.FolderSummary folder = new SyncWire.FolderSummary();
        folder.entries = List.of(rootCloud, nestedCloud);

        DirectoryCache cache = new DirectoryCache();
        var rootEntries = cache.listDir(srv, srv.rootDir(), fs, null, List.of(folder));
        assertEquals(2, rootEntries.size());
        assertTrue(rootEntries.stream().anyMatch(e -> e.name().equals("castle.litematic") && e.cloudOnly() && !e.isDir() && e.vcsVersion() == 3));
        assertTrue(rootEntries.stream().anyMatch(e -> e.name().equals("bases") && e.cloudOnly() && e.isDir()));

        var nestedEntries = cache.listDir(srv, srv.rootDir().resolve("bases"), fs, null, List.of(folder));
        assertEquals(1, nestedEntries.size());
        assertEquals("tower.litematic", nestedEntries.get(0).name());
        assertTrue(nestedEntries.get(0).cloudOnly());
        assertFalse(nestedEntries.get(0).isDir());
    }

    @Test
    void recursiveSearchFindsNestedFiles() throws Exception {
        LiskovFs fs = LiskovFs.init(tempDir.resolve("game4"), tempDir.resolve("cfg4"));
        Path sub = fs.schematicsDir().resolve("mega/sector1");
        Files.createDirectories(sub);
        Files.writeString(sub.resolve("farm.litematic"), "abc");

        DirectoryCache cache = new DirectoryCache();
        var hits = cache.searchRecursive(
                fs.drives().local(), fs.schematicsDir(), "farm", null, fs, null, List.of(),
                ExplorerWindowState.SortColumn.NAME, true);
        assertEquals(1, hits.size());
        assertEquals("farm.litematic", hits.get(0).name());
    }
}
