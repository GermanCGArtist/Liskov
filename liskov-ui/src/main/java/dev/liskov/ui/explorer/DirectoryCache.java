package dev.liskov.ui.explorer;

import dev.liskov.core.DriveMount;
import dev.liskov.core.LiskovFileType;
import dev.liskov.core.LiskovFs;
import dev.liskov.core.LiskovPaths;
import dev.liskov.core.sync.SyncWire;
import dev.liskov.core.vcs.VcsHead;
import dev.liskov.core.vcs.VcsStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * In-memory cache of directory listings, file metadata (size, mtime, type), and {@link VcsHead}
 * versions so the ImGui render loop never hits the disk every frame.
 * Also merges uncached {@code CLOUD} entries from server drives into directory listings.
 */
final class DirectoryCache {
    static final long DEFAULT_TTL_MS = 2_000L;
    private static final int RECURSIVE_MAX_DEPTH = 8;
    private static final int RECURSIVE_MAX_RESULTS = 200;

    record CachedEntry(
            Path path,
            String name,
            String relPath,
            boolean isDir,
            boolean cloudOnly,
            SyncWire.RepoEntry remoteEntry,
            long sizeBytes,
            long modifiedMs,
            LiskovFileType fileType,
            int vcsVersion
    ) {}

    private record CacheKey(String driveId, Path dir) {}
    private record CacheBucket(long loadedAtMs, List<CachedEntry> entries) {}

    private final Map<CacheKey, CacheBucket> cache = new ConcurrentHashMap<>();
    private final long ttlMs;

    DirectoryCache() {
        this(DEFAULT_TTL_MS);
    }

    DirectoryCache(long ttlMs) {
        this.ttlMs = ttlMs;
    }

    void invalidateAll() {
        cache.clear();
    }

    void invalidateDir(String driveId, Path dir) {
        if (dir == null) {
            cache.keySet().removeIf(k -> k.driveId.equals(driveId));
            return;
        }
        cache.remove(new CacheKey(driveId, dir.toAbsolutePath().normalize()));
    }

    List<CachedEntry> listDir(
            DriveMount drive,
            Path dir,
            LiskovFs fs,
            VcsStore vcs,
            List<SyncWire.FolderSummary> remoteFolders
    ) {
        if (drive == null || dir == null) return List.of();
        Path normDir = dir.toAbsolutePath().normalize();
        CacheKey key = new CacheKey(drive.driveId(), normDir);
        long now = System.currentTimeMillis();
        CacheBucket bucket = cache.get(key);
        if (bucket != null && (now - bucket.loadedAtMs) < ttlMs) {
            return bucket.entries;
        }
        List<CachedEntry> loaded = loadDirEntries(drive, normDir, fs, vcs, remoteFolders);
        cache.put(key, new CacheBucket(now, loaded));
        return loaded;
    }

    List<CachedEntry> filterAndSort(
            List<CachedEntry> source,
            String queryLower,
            String typeFilterId,
            ExplorerWindowState.SortColumn sortColumn,
            boolean ascending
    ) {
        List<CachedEntry> out = new ArrayList<>(source.size());
        String q = queryLower == null ? "" : queryLower.trim().toLowerCase(Locale.ROOT);
        for (CachedEntry e : source) {
            if (!q.isEmpty()
                    && !e.name.toLowerCase(Locale.ROOT).contains(q)
                    && !e.relPath.toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            if (!e.isDir && typeFilterId != null && (e.fileType == null || !typeFilterId.equals(e.fileType.id()))) {
                continue;
            }
            out.add(e);
        }
        out.sort(comparatorFor(sortColumn, ascending));
        return out;
    }

    List<CachedEntry> searchRecursive(
            DriveMount drive,
            Path rootDir,
            String queryLower,
            String typeFilterId,
            LiskovFs fs,
            VcsStore vcs,
            List<SyncWire.FolderSummary> remoteFolders,
            ExplorerWindowState.SortColumn sortColumn,
            boolean ascending
    ) {
        String q = queryLower == null ? "" : queryLower.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            return filterAndSort(listDir(drive, rootDir, fs, vcs, remoteFolders), "", typeFilterId, sortColumn, ascending);
        }
        Map<String, CachedEntry> byRel = new LinkedHashMap<>();
        Path normRoot = rootDir.toAbsolutePath().normalize();
        if (Files.isDirectory(normRoot)) {
            try (Stream<Path> walk = Files.walk(normRoot, RECURSIVE_MAX_DEPTH)) {
                for (Path p : walk.toList()) {
                    if (byRel.size() >= RECURSIVE_MAX_RESULTS) break;
                    if (p.equals(normRoot)) continue;
                    String name = p.getFileName().toString();
                    if (isHiddenMeta(name)) continue;
                    String relFromRoot = normRoot.relativize(p).toString().replace('\\', '/');
                    if (relFromRoot.contains("/.")) continue;
                    boolean isDir = Files.isDirectory(p);
                    if (!name.toLowerCase(Locale.ROOT).contains(q) && !relFromRoot.toLowerCase(Locale.ROOT).contains(q)) {
                        continue;
                    }
                    LiskovFileType ft = isDir ? null : fs.fileTypes().detect(p);
                    if (!isDir && typeFilterId != null && !typeFilterId.equals(ft.id())) continue;
                    String driveRel = safeRel(drive, p);
                    long size = isDir ? 0L : safeSize(p);
                    long mtime = safeMtime(p);
                    int ver = (!isDir && vcs != null) ? safeVcsVersion(vcs, drive.driveId(), driveRel) : 0;
                    byRel.put(driveRel, new CachedEntry(p, name, driveRel, isDir, false, null, size, mtime, ft, ver));
                }
            } catch (IOException ignored) {
            }
        }
        if (!drive.isLocal() && remoteFolders != null) {
            for (SyncWire.FolderSummary folder : remoteFolders) {
                if (folder.entries == null) continue;
                for (SyncWire.RepoEntry entry : folder.entries) {
                    if (byRel.size() >= RECURSIVE_MAX_RESULTS) break;
                    if (entry.relativePath == null || entry.relativePath.isBlank()) continue;
                    String rel = DriveMount.normalizeRel(entry.relativePath);
                    if (byRel.containsKey(rel)) continue;
                    Path mirror;
                    try {
                        mirror = LiskovPaths.resolveInside(drive.rootDir(), rel);
                    } catch (IllegalArgumentException e) {
                        continue;
                    }
                    if (!mirror.startsWith(normRoot)) continue;
                    String name = mirror.getFileName().toString();
                    if (!name.toLowerCase(Locale.ROOT).contains(q) && !rel.toLowerCase(Locale.ROOT).contains(q)) {
                        continue;
                    }
                    LiskovFileType ft = fs.fileTypes().detect(mirror);
                    if (typeFilterId != null && !typeFilterId.equals(ft.id())) continue;
                    boolean cached = Files.isRegularFile(mirror);
                    if (cached) continue;
                    byRel.put(rel, new CachedEntry(mirror, name, rel, false, true, entry, entry.sizeBytes, entry.updatedAtMs, ft, entry.versionNum));
                }
            }
        }
        List<CachedEntry> out = new ArrayList<>(byRel.values());
        out.sort(comparatorFor(sortColumn, ascending));
        return out;
    }

    static Comparator<CachedEntry> comparatorFor(ExplorerWindowState.SortColumn col, boolean asc) {
        ExplorerWindowState.SortColumn c = col == null ? ExplorerWindowState.SortColumn.NAME : col;
        Comparator<CachedEntry> byField = switch (c) {
            case TYPE -> Comparator.comparing(e -> e.isDir ? "" : (e.fileType == null ? "" : e.fileType.monogram().toLowerCase(Locale.ROOT)));
            case SIZE -> Comparator.comparingLong(CachedEntry::sizeBytes);
            case MODIFIED -> Comparator.comparingLong(CachedEntry::modifiedMs);
            case NAME -> Comparator.comparing(e -> e.name.toLowerCase(Locale.ROOT));
        };
        if (!asc) byField = byField.reversed();
        Comparator<CachedEntry> tie = Comparator.comparing(e -> e.name.toLowerCase(Locale.ROOT));
        return Comparator.<CachedEntry, Boolean>comparing(e -> !e.isDir)
                .thenComparing(byField)
                .thenComparing(tie);
    }

    private List<CachedEntry> loadDirEntries(
            DriveMount drive,
            Path dir,
            LiskovFs fs,
            VcsStore vcs,
            List<SyncWire.FolderSummary> remoteFolders
    ) {
        Map<String, CachedEntry> byName = new LinkedHashMap<>();
        if (Files.isDirectory(dir)) {
            try (Stream<Path> s = Files.list(dir)) {
                for (Path p : s.toList()) {
                    String name = p.getFileName().toString();
                    if (isHiddenMeta(name)) continue;
                    boolean isDir = Files.isDirectory(p);
                    String rel = safeRel(drive, p);
                    LiskovFileType ft = isDir ? null : fs.fileTypes().detect(p);
                    long size = isDir ? 0L : safeSize(p);
                    long mtime = safeMtime(p);
                    int ver = (!isDir && vcs != null) ? safeVcsVersion(vcs, drive.driveId(), rel) : 0;
                    byName.put(name, new CachedEntry(p, name, rel, isDir, false, null, size, mtime, ft, ver));
                }
            } catch (IOException ignored) {
            }
        }

        if (!drive.isLocal() && remoteFolders != null && !remoteFolders.isEmpty()) {
            String dirRel = safeRel(drive, dir);
            String prefix = dirRel.isEmpty() ? "" : (dirRel + "/");
            for (SyncWire.FolderSummary folder : remoteFolders) {
                if (folder.entries == null) continue;
                for (SyncWire.RepoEntry entry : folder.entries) {
                    if (entry.relativePath == null || entry.relativePath.isBlank()) continue;
                    String entryRel = DriveMount.normalizeRel(entry.relativePath);
                    if (!prefix.isEmpty() && !entryRel.startsWith(prefix)) continue;
                    String remainder = prefix.isEmpty() ? entryRel : entryRel.substring(prefix.length());
                    if (remainder.isEmpty()) continue;
                    int slash = remainder.indexOf('/');
                    if (slash >= 0) {
                        // Synthesize virtual subfolder if it doesn't exist locally yet
                        String subName = remainder.substring(0, slash);
                        if (!subName.isEmpty() && !byName.containsKey(subName)) {
                            Path subPath = dir.resolve(subName);
                            String subRel = prefix + subName;
                            byName.put(subName, new CachedEntry(subPath, subName, subRel, true, true, null, 0L, 0L, null, 0));
                        }
                    } else {
                        if (!byName.containsKey(remainder)) {
                            Path mirror = dir.resolve(remainder);
                            LiskovFileType ft = fs.fileTypes().detect(mirror);
                            byName.put(remainder, new CachedEntry(mirror, remainder, entryRel, false, true, entry, entry.sizeBytes, entry.updatedAtMs, ft, entry.versionNum));
                        }
                    }
                }
            }
        }
        return List.copyOf(byName.values());
    }

    private static boolean isHiddenMeta(String name) {
        return name.startsWith(".") || name.equals("_folders.json") || name.equals("drive.json");
    }

    private static String safeRel(DriveMount drive, Path p) {
        try {
            Path root = drive.rootDir();
            Path norm = p.toAbsolutePath().normalize();
            if (norm.equals(root)) return "";
            return root.relativize(norm).toString().replace('\\', '/');
        } catch (Exception e) {
            return "";
        }
    }

    private static long safeSize(Path p) {
        try { return Files.size(p); } catch (Exception e) { return 0L; }
    }

    private static long safeMtime(Path p) {
        try { return Files.getLastModifiedTime(p).toMillis(); } catch (Exception e) { return 0L; }
    }

    private static int safeVcsVersion(VcsStore vcs, String driveId, String rel) {
        if (rel == null || rel.isEmpty()) return 0;
        try {
            VcsHead head = vcs.loadHead(driveId, VcsStore.repoIdFor(rel));
            return head == null ? 0 : head.latestVersion;
        } catch (Exception e) {
            return 0;
        }
    }
}
