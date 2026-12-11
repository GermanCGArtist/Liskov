package dev.liskov.core;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Windows-safe 2-second timestamp + file-size polling watcher (zero OS directory handle locks).
 *
 * <p>{@link #pollIfDue} is called from the game tick. It never walks the disk on that thread: it starts a scan on a
 * background thread and, on a later call, hands that scan's events to the listeners (on the calling thread, so
 * listeners can touch game and UI state). {@link #reloadNow} still scans on the caller's thread, for explicit
 * user actions and tests. A scan reads each file's time and size from the directory listing it walks, without
 * extra calls per file.
 */
public final class ReloadWatcher {
    public static final long DEFAULT_POLL_MS = 2000L;

    public record ReloadEvent(String namespaceId, List<Path> changedFiles) {}

    private record WatchRoot(String namespaceId, Path directory) {}

    private record FileStamp(long modifiedMs, long size) {}

    private final List<WatchRoot> roots = new CopyOnWriteArrayList<>();
    private final List<Consumer<ReloadEvent>> listeners = new CopyOnWriteArrayList<>();
    private final Map<Path, FileStamp> known = new LinkedHashMap<>();
    private final long pollIntervalMs;
    private volatile boolean enabled = true;
    private long lastPollMs;
    /** The scan started by {@link #pollIfDue}; its events are delivered by the call after it finishes. */
    private CompletableFuture<List<ReloadEvent>> background;

    private static final ExecutorService SCANNER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Liskov reload watcher");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    public ReloadWatcher() {
        this(DEFAULT_POLL_MS);
    }

    public ReloadWatcher(long pollIntervalMs) {
        this.pollIntervalMs = Math.max(100L, pollIntervalMs);
    }

    public void watch(String namespaceId, Path directory) {
        if (namespaceId == null || directory == null) return;
        Path norm = directory.toAbsolutePath().normalize();
        roots.removeIf(r -> r.namespaceId().equals(namespaceId) && r.directory().equals(norm));
        roots.add(new WatchRoot(namespaceId, norm));
        seedBaseline(norm);
    }

    public void addListener(Consumer<ReloadEvent> listener) {
        if (listener != null) listeners.add(listener);
    }

    public void removeListener(Consumer<ReloadEvent> listener) {
        listeners.remove(listener);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public void pollIfDue(long nowMs) {
        if (background != null) {
            if (!background.isDone()) return;
            List<ReloadEvent> events = background.getNow(List.of());
            background = null;
            deliver(events);
        }
        if (!enabled) return;
        if (nowMs - lastPollMs < pollIntervalMs) return;
        lastPollMs = nowMs;
        background = CompletableFuture.supplyAsync(this::scanAll, SCANNER).exceptionally(t -> List.of());
    }

    /** Forces an immediate disk scan and emits {@link ReloadEvent}s for any created/modified/deleted files. */
    public List<ReloadEvent> reloadNow() {
        lastPollMs = System.currentTimeMillis();
        List<ReloadEvent> events = scanAll();
        deliver(events);
        return events;
    }

    /** Scans every root; synchronized, so a background scan and {@link #reloadNow} never interleave. */
    private synchronized List<ReloadEvent> scanAll() {
        List<ReloadEvent> events = new ArrayList<>();
        for (WatchRoot root : roots) {
            List<Path> changed = scanRoot(root.directory());
            if (!changed.isEmpty()) events.add(new ReloadEvent(root.namespaceId(), List.copyOf(changed)));
        }
        return events;
    }

    private void deliver(List<ReloadEvent> events) {
        for (ReloadEvent ev : events) {
            for (Consumer<ReloadEvent> l : listeners) {
                l.accept(ev);
            }
        }
    }

    private synchronized void seedBaseline(Path dir) {
        known.putAll(stamps(dir));
    }

    /** Every watched file under {@code dir} (6 levels deep) with its time and size, from one walk. */
    private static Map<Path, FileStamp> stamps(Path dir) {
        Map<Path, FileStamp> out = new LinkedHashMap<>();
        if (!Files.isDirectory(dir)) return out;
        try {
            Files.walkFileTree(dir, EnumSet.noneOf(FileVisitOption.class), 6, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                    // caches and version stores are never reported, so their files are not even listed
                    String name = d.equals(dir) || d.getFileName() == null ? "" : d.getFileName().toString();
                    return name.equals(".cache") || name.equals(".liskov-vcs") ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path p, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile() && !isIgnored(p)) {
                        out.put(p, new FileStamp(attrs.lastModifiedTime().toMillis(), attrs.size()));
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path p, IOException e) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
        }
        return out;
    }

    private List<Path> scanRoot(Path dir) {
        List<Path> changed = new ArrayList<>();
        Map<Path, FileStamp> current = stamps(dir);
        for (var e : current.entrySet()) {
            FileStamp prev = known.get(e.getKey());
            if (prev == null || !prev.equals(e.getValue())) changed.add(e.getKey());
        }
        // Detect deletions inside this root
        List<Path> deleted = new ArrayList<>();
        for (Path prevPath : known.keySet()) {
            if (prevPath.startsWith(dir) && !current.containsKey(prevPath)) {
                deleted.add(prevPath);
                changed.add(prevPath);
            }
        }
        for (Path d : deleted) known.remove(d);
        known.putAll(current);
        return changed;
    }

    private static boolean isIgnored(Path p) {
        String s = p.toString().replace('\\', '/');
        return s.contains("/.cache/") || s.contains("/.liskov-vcs/") || s.endsWith(".tmp");
    }
}
