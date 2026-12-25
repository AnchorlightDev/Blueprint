package dev.anchorlight.blueprint.service;

import dev.anchorlight.blueprint.BlueprintPlugin;
import dev.anchorlight.blueprint.config.BlueprintConfig;
import dev.anchorlight.blueprint.database.BlueprintStorage;
import dev.anchorlight.blueprint.database.StorageException;
import dev.anchorlight.blueprint.model.AuditAction;
import dev.anchorlight.blueprint.model.SnapshotMetadata;
import dev.anchorlight.blueprint.model.WorldMetadata;
import dev.anchorlight.blueprint.model.WorldStatus;
import dev.anchorlight.blueprint.util.FileUtil;
import org.bukkit.Bukkit;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Manages snapshot creation, listing, restoration, and deletion.
 *
 * <p>Snapshot folder layout:</p>
 * <pre>&lt;world folder&gt;/snapshots/&lt;snapshotId&gt;/</pre>
 */
public class SnapshotService {

    private static final DateTimeFormatter SNAP_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss").withZone(ZoneOffset.UTC);

    private static final String SNAPSHOTS_DIR = "snapshots";
    private static final String METADATA_FILE = "blueprint.yml";

    /** Never part of a snapshot: other snapshots, and Blueprint's own record of the world. */
    private static final List<String> NOT_WORLD_DATA = List.of(SNAPSHOTS_DIR, METADATA_FILE);

    private final BlueprintPlugin plugin;
    private final BlueprintStorage storage;
    private final BlueprintConfig config;
    private final WorldService worldService;
    private final OperationLockService opLocks;
    private final Logger logger;

    public SnapshotService(
            @NotNull BlueprintPlugin plugin,
            @NotNull BlueprintStorage storage,
            @NotNull BlueprintConfig config,
            @NotNull WorldService worldService,
            @NotNull OperationLockService opLocks) {
        this.plugin       = plugin;
        this.storage      = storage;
        this.config       = config;
        this.worldService = worldService;
        this.opLocks      = opLocks;
        this.logger       = plugin.getLogger();
    }

    /**
     * Creates a snapshot of the named world asynchronously.
     *
     * @return a future completing with the new {@link SnapshotMetadata}
     */
    public CompletableFuture<SnapshotMetadata> createSnapshot(
            @NotNull String worldName,
            @Nullable UUID actor) {

        CompletableFuture<SnapshotMetadata> future = new CompletableFuture<>();

        if (!config.isSnapshotsEnabled()) {
            future.completeExceptionally(new IllegalStateException("Snapshots are disabled."));
            return future;
        }

        try {
            WorldMetadata meta = worldService.requireWorld(worldName);

            if (!opLocks.tryLock(worldName)) {
                future.completeExceptionally(new IllegalStateException("World '" + worldName + "' is busy."));
                return future;
            }

            String snapshotId = "snap-" + SNAP_FMT.format(Instant.now());
            boolean wasOpen   = meta.getStatus() == WorldStatus.OPEN || meta.getStatus() == WorldStatus.LOCKED;

            // Must run on main thread: get world folder before unloading, then unload.
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    // Capture the authoritative folder from Bukkit BEFORE unloading.
                    // world.getWorldFolder() may differ from our computed path in some
                    // Paper configurations.
                    Path worldPath = worldService.resolveWorldPath(meta);

                    if (wasOpen) worldService.unloadBukkitWorld(meta);

                    plugin.getIoExecutor().submit(() -> {
                        try {
                            doCreateSnapshot(meta, snapshotId, actor, wasOpen, worldPath, future);
                        } catch (Exception e) {
                            reopenAndFail(meta, wasOpen, future, e);
                        }
                    });
                } catch (Exception e) {
                    opLocks.unlock(worldName);
                    future.completeExceptionally(e);
                }
            });
        } catch (RuntimeException e) { // includes "world not found"
            future.completeExceptionally(e);
        }

        return future;
    }

    private void doCreateSnapshot(
            @NotNull WorldMetadata meta,
            @NotNull String baseId,
            @Nullable UUID actor,
            boolean wasOpen,
            @NotNull Path worldPath,
            @NotNull CompletableFuture<SnapshotMetadata> future) throws IOException, StorageException {

        Path worldContainer = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize();
        Path snapshotsDir   = worldPath.resolve(SNAPSHOTS_DIR);
        String snapshotId   = unusedId(snapshotsDir, baseId);
        Path snapDir        = snapshotsDir.resolve(snapshotId).normalize();

        FileUtil.ensureInsideDirectory(worldContainer, worldPath);
        FileUtil.ensureInsideDirectory(worldPath, snapDir);

        logger.info("[Blueprint] Snapshot path: " + snapDir);
        logger.info("[Blueprint] World path: " + worldPath);
        logger.info("[Blueprint] World path size before snapshot: " + FileUtil.directorySize(worldPath) + " bytes");
        logger.info("[Blueprint] Creating snapshot '" + snapshotId + "' for world '" + meta.getName() + "'...");
        FileUtil.copyDirectory(worldPath, snapDir, NOT_WORLD_DATA);
        logger.info("[Blueprint] Snapshot size after copy: " + FileUtil.directorySize(snapDir) + " bytes");

        // Prune oldest snapshots if limit exceeded
        pruneOldSnapshots(meta.getName(), worldPath);

        SnapshotMetadata snapMeta = new SnapshotMetadata(snapshotId, meta.getName(), actor, Instant.now(), null);
        storage.saveSnapshot(snapMeta);
        storage.logAudit(AuditAction.CREATE_SNAPSHOT, meta.getName(), actor, snapshotId);
        logger.info("[Blueprint] Snapshot created: " + snapshotId);

        // Restore world load state on main thread
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            try {
                if (wasOpen) {
                    worldService.loadBukkitWorld(meta); // status is unchanged, so a LOCKED world stays locked
                }
                opLocks.unlock(meta.getName());
                future.complete(snapMeta);
            } catch (Exception e) {
                opLocks.unlock(meta.getName());
                future.completeExceptionally(e);
            }
        });
    }

    /**
     * Lists all snapshots for a world, newest first.
     */
    public List<SnapshotMetadata> listSnapshots(@NotNull String worldName) throws StorageException {
        worldService.requireWorld(worldName); // validate world exists
        return storage.listSnapshots(worldName);
    }

    /**
     * Restores a snapshot, replacing the current world folder.
     * An automatic pre-restore backup is taken if configured.
     *
     * @return a future completing when restoration is done
     */
    public CompletableFuture<Void> restoreSnapshot(
            @NotNull String worldName,
            @NotNull String snapshotId,
            @Nullable UUID actor) {

        CompletableFuture<Void> future = new CompletableFuture<>();

        try {
            WorldMetadata meta    = worldService.requireWorld(worldName);
            SnapshotMetadata snap = storage.getSnapshot(worldName, snapshotId);
            if (snap == null) {
                future.completeExceptionally(new IllegalArgumentException("Snapshot not found: " + snapshotId));
                return future;
            }

            if (!opLocks.tryLock(worldName)) {
                future.completeExceptionally(new IllegalStateException("World '" + worldName + "' is busy."));
                return future;
            }

            boolean wasOpen = meta.getStatus() == WorldStatus.OPEN || meta.getStatus() == WorldStatus.LOCKED;

            // Unload on main thread
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    // Capture the authoritative folder BEFORE unloading.
                    Path worldPath = worldService.resolveWorldPath(meta);
                    worldService.unloadBukkitWorld(meta);

                    plugin.getIoExecutor().submit(() -> {
                        try {
                            doRestore(meta, snap, actor, wasOpen, worldPath, future);
                        } catch (Exception e) {
                            reopenAndFail(meta, wasOpen, future, e);
                        }
                    });
                } catch (Exception e) {
                    opLocks.unlock(worldName);
                    future.completeExceptionally(e);
                }
            });
        } catch (RuntimeException e) { // includes "world not found"
            future.completeExceptionally(e);
        }

        return future;
    }

    private void doRestore(
            @NotNull WorldMetadata meta,
            @NotNull SnapshotMetadata snap,
            @Nullable UUID actor,
            boolean wasOpen,
            @NotNull Path worldPath,
            @NotNull CompletableFuture<Void> future) throws IOException, StorageException {

        // Log initial info
        logger.info("[Blueprint] Restoration started for world: " + meta.getName());
        logger.info("[Blueprint] Snapshot ID: " + snap.getSnapshotId());

        Path worldContainer = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize();
        Path snapshotsDir   = worldPath.resolve(SNAPSHOTS_DIR);
        Path snapDir        = snapshotsDir.resolve(snap.getSnapshotId()).normalize();

        FileUtil.ensureInsideDirectory(worldContainer, worldPath);
        FileUtil.ensureInsideDirectory(worldPath, snapDir);

        // Check before touching the live world: the record can outlive its files.
        if (!Files.isDirectory(snapDir)) {
            throw new IllegalStateException("The files for snapshot '" + snap.getSnapshotId() + "' are missing.");
        }

        logger.info("[Blueprint] Snapshot path: " + snapDir);
        logger.info("[Blueprint] World path: " + worldPath);
        logger.info("[Blueprint] Snapshot size: " + FileUtil.directorySize(snapDir) + " bytes");
        logger.info("[Blueprint] World path size before restore: " + FileUtil.directorySize(worldPath) + " bytes");

        // Auto-backup before restoring
        if (config.isAutoBackupBeforeRestore()) {
            String backupId = unusedId(snapshotsDir, "pre-restore-" + SNAP_FMT.format(Instant.now()));
            Path backupDir  = snapshotsDir.resolve(backupId);
            logger.info("[Blueprint] Auto-backup before restore: " + backupId);
            FileUtil.copyDirectory(worldPath, backupDir, NOT_WORLD_DATA);

            SnapshotMetadata backupMeta = new SnapshotMetadata(
                    backupId, meta.getName(), actor, Instant.now(), "auto-backup before restore of " + snap.getSnapshotId());
            storage.saveSnapshot(backupMeta);
        }

        // Replace world folder contents
        logger.info("[Blueprint] Restoring snapshot '" + snap.getSnapshotId() + "' into '" + meta.getName() + "'...");
        replaceWorldContents(snapDir, worldPath, snapshotsDir.resolve(".restoring"));
        logger.info("[Blueprint] World path size after restore: " + FileUtil.directorySize(worldPath) + " bytes");

        // Remove world-unique files so Bukkit assigns a fresh UID
        FileUtil.deleteIfExists(worldPath.resolve("uid.dat"));
        FileUtil.deleteIfExists(worldPath.resolve("session.lock"));

        storage.logAudit(AuditAction.RESTORE_SNAPSHOT, meta.getName(), actor, snap.getSnapshotId());
        logger.info("[Blueprint] Restore complete.");

        // Reload world on main thread if it was open
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            try {
                boolean reloadSuccess = false;
                if (wasOpen) {
                    worldService.loadBukkitWorld(meta);
                    meta.markOpened(); // status is unchanged, so a LOCKED world stays locked
                    storage.saveWorld(meta);
                    reloadSuccess = true;
                }
                logger.info("[Blueprint] Reload result: " + (wasOpen ? (reloadSuccess ? "RELOADED" : "RELOAD_FAILED") : "NOT_RELOADED"));
                opLocks.unlock(meta.getName());
                future.complete(null);
            } catch (Exception e) {
                logger.severe("[Blueprint] Reload result: FAILED (" + e.getMessage() + ")");
                opLocks.unlock(meta.getName());
                future.completeExceptionally(e);
            }
        });
    }

    /** IDs only have one-second resolution, so a second snapshot in that time needs a suffix. */
    private static @NotNull String unusedId(@NotNull Path snapshotsDir, @NotNull String baseId) {
        String id = baseId;
        for (int n = 2; Files.exists(snapshotsDir.resolve(id)); n++) id = baseId + "-" + n;
        return id;
    }

    /**
     * Replaces the live world files with the snapshot's. The snapshot is copied in full to
     * {@code staging} first, so running out of disk space cannot leave a half-restored world.
     */
    private static void replaceWorldContents(@NotNull Path snapDir, @NotNull Path worldPath, @NotNull Path staging)
            throws IOException {
        FileUtil.deleteDirectory(staging); // left over from an interrupted restore
        try {
            FileUtil.copyDirectory(snapDir, staging, NOT_WORLD_DATA);
        } catch (IOException e) {
            FileUtil.deleteDirectory(staging);
            throw e;
        }

        FileUtil.deleteDirectory(worldPath, NOT_WORLD_DATA);
        List<Path> entries;
        try (Stream<Path> files = Files.list(staging)) {
            entries = files.toList();
        }
        for (Path entry : entries) {
            Files.move(entry, worldPath.resolve(entry.getFileName()));
        }
        FileUtil.deleteDirectory(staging);
    }

    /** Reloads a world that was unloaded for an operation that then failed, and reports the failure. */
    private void reopenAndFail(@NotNull WorldMetadata meta, boolean wasOpen,
                               @NotNull CompletableFuture<?> future, @NotNull Exception cause) {
        Runnable finish = () -> {
            try {
                if (wasOpen) worldService.loadBukkitWorld(meta);
            } catch (RuntimeException e) {
                logger.severe("[Blueprint] Could not reload '" + meta.getName() + "': " + e.getMessage());
            } finally {
                opLocks.unlock(meta.getName());
                future.completeExceptionally(cause);
            }
        };
        try {
            plugin.getServer().getScheduler().runTask(plugin, finish);
        } catch (RuntimeException e) { // the plugin is shutting down
            opLocks.unlock(meta.getName());
            future.completeExceptionally(cause);
        }
    }

    /**
     * Deletes a snapshot folder and its metadata.
     *
     * @return a future completing when deletion is done
     */
    public CompletableFuture<Void> deleteSnapshot(
            @NotNull String worldName,
            @NotNull String snapshotId,
            @Nullable UUID actor) {

        CompletableFuture<Void> future = new CompletableFuture<>();

        try {
            WorldMetadata meta = worldService.requireWorld(worldName);
            SnapshotMetadata snap = storage.getSnapshot(worldName, snapshotId);
            if (snap == null) {
                future.completeExceptionally(new IllegalArgumentException("Snapshot not found: " + snapshotId));
                return future;
            }

            // The same folder the snapshot was written to, which is not always container/<name>.
            Path worldPath = worldService.resolveWorldPath(meta);

            // Without the lock, a snapshot could be deleted while it is being restored.
            if (!opLocks.tryLock(worldName)) {
                future.completeExceptionally(new IllegalStateException("World '" + worldName + "' is busy."));
                return future;
            }

            plugin.getIoExecutor().submit(() -> {
                try {
                    Path snapDir   = worldPath.resolve(SNAPSHOTS_DIR).resolve(snapshotId).normalize();
                    FileUtil.ensureInsideDirectory(worldPath, snapDir);
                    FileUtil.deleteDirectory(snapDir);

                    storage.deleteSnapshot(worldName, snapshotId);
                    storage.logAudit(AuditAction.DELETE_SNAPSHOT, worldName, actor, snapshotId);
                    logger.info("[Blueprint] Deleted snapshot '" + snapshotId + "' for world '" + worldName + "'");
                    opLocks.unlock(worldName);
                    future.complete(null);
                } catch (Exception e) {
                    opLocks.unlock(worldName);
                    future.completeExceptionally(e);
                }
            });
        } catch (RuntimeException e) { // includes "world not found"
            future.completeExceptionally(e);
        }

        return future;
    }

    /** Removes oldest snapshots if the per-world limit is exceeded. */
    private void pruneOldSnapshots(@NotNull String worldName, @NotNull Path worldPath) throws StorageException {
        int max = config.getMaxSnapshotsPerWorld();
        if (max <= 0) return;

        List<SnapshotMetadata> snapshots = storage.listSnapshots(worldName);
        // listSnapshots returns newest-first; remove from the end
        while (snapshots.size() >= max) {
            SnapshotMetadata oldest = snapshots.get(snapshots.size() - 1);
            try {
                Path dir = worldPath.resolve(SNAPSHOTS_DIR).resolve(oldest.getSnapshotId()).normalize();
                FileUtil.deleteDirectory(dir);
            } catch (IOException e) {
                logger.warning("[Blueprint] Failed to prune snapshot folder: " + e.getMessage());
            }
            storage.deleteSnapshot(worldName, oldest.getSnapshotId());
            snapshots.remove(snapshots.size() - 1);
        }
    }
}
