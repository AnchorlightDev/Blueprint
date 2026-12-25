package dev.anchorlight.blueprint.service;

import dev.anchorlight.blueprint.PluginTestBase;
import dev.anchorlight.blueprint.model.WorldStatus;
import dev.anchorlight.blueprint.util.FileUtil;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CloneAndSnapshotTest extends PluginTestBase {

    @Override
    protected YamlConfiguration config() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("snapshots.max-per-world", 2);
        return config;
    }

    private Path snapshotDir(String world, String id) {
        return server.dimension(world).resolve("snapshots").resolve(id);
    }

    // ── clone ─────────────────────────────────────────────────────────────

    @Test
    void cloneCopiesTheBuildButNotTheSnapshots() throws IOException {
        create("castle");
        build("castle", "towers");
        snapshot("castle");

        run("clone castle fort", "Clone complete");

        assertEquals("towers", built("fort"));
        assertEquals(WorldStatus.OPEN, status("fort"));
        assertNotNull(server.getWorld("castle"));
        assertNotNull(server.getWorld("fort"));
        assertFalse(Files.exists(server.dimension("fort").resolve("snapshots")));
        assertTrue(storage.listSnapshots("fort").isEmpty());
    }

    @Test
    void cloneGetsItsOwnWorldId() {
        create("castle");
        run("clone castle fort", "Clone complete");
        assertNotEquals(server.getWorld("castle").getUID(), server.getWorld("fort").getUID());
    }

    /** Clones made before the ID was reset still share it with their source. */
    @Test
    void worldWithADuplicateIdIsRepairedWhenOpened() throws IOException {
        create("castle");
        create("fort");
        build("fort", "walls");
        run("close fort", "closed.");
        server.getWorld("castle").save();
        String id = "data/paper/metadata.dat";
        Files.copy(server.dimension("castle").resolve(id), server.dimension("fort").resolve(id),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);

        run("open fort", "is now open");

        assertNotEquals(server.getWorld("castle").getUID(), server.getWorld("fort").getUID());
        assertEquals("walls", built("fort"));
    }

    @Test
    void cloneKeepsTheSourceLocked() {
        create("castle");
        run("lock castle", "locked");
        run("clone castle fort", "Clone complete");
        assertEquals(WorldStatus.LOCKED, status("castle"));
    }

    @Test
    void cloneRejectsBadTargets() throws IOException {
        create("castle");
        Files.createDirectories(container.resolve("uploaded"));
        run("clone missing fort", "not found");
        run("clone castle castle", "already exists");
        run("clone castle uploaded", "already exists on disk");
        run("clone castle overworld", "reserved");
        run("clone castle X!", "Invalid world name");
    }

    @Test
    void failedCloneReopensTheSourceAndFreesTheName() {
        create("castle");
        server.brokenWorlds.add("fort");
        run("clone castle fort", "could not be created");
        assertNotNull(server.getWorld("castle"));
        assertFalse(plugin.getOpLocks().isLocked("castle"));

        server.brokenWorlds.clear();
        run("clone castle fort", "Clone complete");
    }

    // ── snapshot ──────────────────────────────────────────────────────────

    @Test
    void restoreBringsBackTheOldBuildAndBacksUpTheNewOne() throws IOException {
        create("castle");
        build("castle", "before");
        String snap = snapshot("castle");
        build("castle", "after");

        run("snapshot restore castle " + snap, "restored successfully");

        assertEquals("before", built("castle"));
        assertNotNull(server.getWorld("castle"));
        String backup = storage.listSnapshots("castle").stream().map(s -> s.getSnapshotId())
                .filter(id -> id.startsWith("pre-restore-")).findFirst().orElseThrow();
        assertEquals("after", Files.readString(snapshotDir("castle", backup).resolve("region/r.0.0.mca")));
        assertFalse(Files.exists(server.dimension("castle").resolve("snapshots/.restoring")));
    }

    @Test
    void restoringASnapshotWithMissingFilesLeavesTheWorldAlone() throws IOException {
        create("castle");
        String snap = snapshot("castle");
        build("castle", "months of work");
        FileUtil.deleteDirectory(snapshotDir("castle", snap));

        run("snapshot restore castle " + snap, "are missing");

        assertEquals("months of work", built("castle"));
        assertNotNull(server.getWorld("castle"), "the world must be loaded again");
        assertFalse(plugin.getOpLocks().isLocked("castle"));
    }

    @Test
    void snapshotAndRestoreKeepTheWorldLocked() {
        create("castle");
        run("lock castle", "locked");
        String snap = snapshot("castle");
        assertEquals(WorldStatus.LOCKED, status("castle"));
        run("snapshot restore castle " + snap, "restored successfully");
        assertEquals(WorldStatus.LOCKED, status("castle"));
    }

    @Test
    void deleteRemovesTheSnapshotFilesNotJustTheRecord() {
        create("castle");
        String snap = snapshot("castle");
        assertTrue(Files.isDirectory(snapshotDir("castle", snap)));

        run("snapshot delete castle " + snap, "deleted.");

        assertFalse(Files.exists(snapshotDir("castle", snap)));
        assertNull(storage.getSnapshot("castle", snap));
    }

    @Test
    void snapshotCannotBeDeletedWhileTheWorldIsBusy() {
        create("castle");
        String snap = snapshot("castle");
        plugin.getOpLocks().tryLock("castle");
        run("snapshot delete castle " + snap, "busy");
        assertTrue(Files.isDirectory(snapshotDir("castle", snap)));
    }

    @Test
    void snapshotsTakenInTheSameSecondStaySeparate() throws IOException {
        create("castle");
        build("castle", "first");
        String first = snapshot("castle");
        build("castle", "second");
        String second = snapshot("castle");
        assertNotEquals(first, second);
        assertEquals("first", Files.readString(snapshotDir("castle", first).resolve("region/r.0.0.mca")));
    }

    @Test
    void oldestSnapshotIsPruned() {
        create("castle");
        String oldest = snapshot("castle");
        snapshot("castle");
        snapshot("castle");
        assertEquals(2, storage.listSnapshots("castle").size());
        assertFalse(Files.exists(snapshotDir("castle", oldest)));
    }

    @Test
    void listAndErrors() {
        create("castle");
        run("snapshot list castle", "No snapshots");
        String snap = snapshot("castle");
        run("snapshot list castle", snap);
        // These used to end in "an internal error occurred"
        run("snapshot create missing", "not found");
        run("snapshot restore missing x", "not found");
        run("snapshot delete missing x", "not found");
        run("snapshot restore castle nope", "Snapshot not found");
        run("snapshot nonsense castle", "Unknown snapshot action");
    }
}
