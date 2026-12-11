package dev.liskov.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReloadWatcherTest {
    @TempDir Path tmp;

    /** The tick-driven poll scans in the background and reports on a later call, on the calling thread. */
    @Test
    void pollScansOffThreadAndDeliversOnTheCaller() throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("work"));
        Files.writeString(dir.resolve("a.txt"), "1");
        ReloadWatcher watcher = new ReloadWatcher(100);
        watcher.watch("ns", dir);
        List<ReloadWatcher.ReloadEvent> seen = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        watcher.addListener(ev -> { seen.add(ev); threads.add(Thread.currentThread()); });

        Files.writeString(dir.resolve("b.txt"), "new");
        long now = System.currentTimeMillis() + 1000;
        watcher.pollIfDue(now);
        assertTrue(seen.isEmpty(), "the poll that starts a scan does not wait for it");
        long deadline = System.currentTimeMillis() + 10_000;
        while (seen.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
            watcher.pollIfDue(now);
        }
        assertEquals(1, seen.size());
        assertEquals(List.of(dir.resolve("b.txt")), seen.getFirst().changedFiles());
        assertSame(Thread.currentThread(), threads.getFirst());
    }

    @Test
    void reloadNowReportsChangesAndDeletionsButSkipsCaches() throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("work"));
        Files.writeString(dir.resolve("keep.txt"), "1");
        Files.writeString(dir.resolve("gone.txt"), "1");
        ReloadWatcher watcher = new ReloadWatcher(100);
        watcher.watch("ns", dir);
        assertTrue(watcher.reloadNow().isEmpty(), "nothing changed since the baseline");

        Files.writeString(dir.resolve("keep.txt"), "changed size");
        Files.delete(dir.resolve("gone.txt"));
        Files.writeString(Files.createDirectories(dir.resolve(".cache")).resolve("x.bin"), "ignored");
        Files.writeString(dir.resolve("draft.tmp"), "ignored");
        var events = watcher.reloadNow();
        assertEquals(1, events.size());
        assertEquals(List.of(dir.resolve("keep.txt"), dir.resolve("gone.txt")), events.getFirst().changedFiles());
    }
}
