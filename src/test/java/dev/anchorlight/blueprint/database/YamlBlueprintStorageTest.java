package dev.anchorlight.blueprint.database;

import dev.anchorlight.blueprint.PluginTestBase;
import dev.anchorlight.blueprint.model.AuditAction;
import dev.anchorlight.blueprint.model.SnapshotMetadata;
import dev.anchorlight.blueprint.model.WorldMetadata;
import dev.anchorlight.blueprint.model.WorldStatus;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class YamlBlueprintStorageTest extends PluginTestBase {

    private WorldMetadata world(String name) {
        Instant created = Instant.ofEpochMilli(1_700_000_000_000L);
        return new WorldMetadata(name, name, UUID.randomUUID(), WorldStatus.LOCKED, created, created, created, null);
    }

    @Test
    void worldSurvivesARoundTrip() {
        WorldMetadata saved = world("castle");
        storage.saveWorld(saved);
        WorldMetadata loaded = storage.getWorldByFolder("castle");
        assertEquals(saved.getOwnerUuid(), loaded.getOwnerUuid());
        assertEquals(WorldStatus.LOCKED, loaded.getStatus());
        assertEquals(saved.getCreatedAt(), loaded.getCreatedAt());
        assertEquals(saved.getLastOpenedAt(), loaded.getLastOpenedAt());
        assertNull(loaded.getLastClosedAt());
        assertFalse(Files.exists(container.resolve("castle/blueprint.yml.tmp")));
    }

    /** With flat world folders, the folder moves first and takes the record with it. */
    @Test
    void renameWorksWhenTheRecordMovedWithTheFolder() throws IOException {
        storage.saveWorld(world("castle"));
        storage.saveSnapshot(new SnapshotMetadata("snap-1", "castle", null, Instant.now(), null));
        Files.move(container.resolve("castle"), container.resolve("fort"));
        storage.renameWorld("castle", "fort", "fort");
        assertNull(storage.getWorld("castle"));
        assertEquals(WorldStatus.LOCKED, storage.getWorld("fort").getStatus());
        assertNotNull(storage.getSnapshot("fort", "snap-1"));
    }

    @Test
    void corruptRecordIsSkippedAndReportedAsAStorageError() throws IOException {
        storage.saveWorld(world("castle"));
        Files.createDirectories(container.resolve("broken"));
        Files.writeString(container.resolve("broken/blueprint.yml"), "{ not: [yaml");
        assertEquals(1, storage.listAllWorlds().size());
        assertThrows(StorageException.class, () -> storage.getWorldByFolder("broken"));
        assertThrows(StorageException.class, () -> storage.saveWorld(world("broken")));
    }

    @Test
    void unwritableAuditLogDoesNotAbortTheOperation() throws IOException {
        Path audit = plugin.getDataFolder().toPath().resolve("audit.yml");
        Files.createDirectories(audit.getParent());
        Files.writeString(audit, "{ not: [yaml");
        assertDoesNotThrow(() -> storage.logAudit(AuditAction.CREATE_WORLD, "castle", null, null));
        create("castle");
    }

    @Test
    void readsStayCorrectWhileAnotherThreadWrites() throws Exception {
        storage.saveWorld(world("castle"));
        CompletableFuture<Void> writer = CompletableFuture.runAsync(() -> {
            for (int i = 0; i < 60; i++) {
                storage.saveSnapshot(new SnapshotMetadata("snap-" + i, "castle", null, Instant.now(), null));
            }
        });
        while (!writer.isDone()) {
            WorldMetadata seen = storage.getWorldByFolder("castle");
            assertNotNull(seen, "a locked world must never look unmanaged");
            assertEquals(WorldStatus.LOCKED, seen.getStatus());
            storage.saveWorld(seen); // rewrites the same file, and must not lose snapshots
        }
        writer.get();
        assertEquals(60, storage.listSnapshots("castle").size());
    }
}
