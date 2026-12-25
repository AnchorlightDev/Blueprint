package dev.anchorlight.blueprint.service;

import dev.anchorlight.blueprint.BlueprintPlugin;
import dev.anchorlight.blueprint.config.BlueprintConfig;
import dev.anchorlight.blueprint.database.BlueprintStorage;
import dev.anchorlight.blueprint.database.StorageException;
import dev.anchorlight.blueprint.model.AuditAction;
import dev.anchorlight.blueprint.model.WorldMetadata;
import dev.anchorlight.blueprint.model.WorldStatus;
import dev.anchorlight.blueprint.util.FileUtil;
import dev.anchorlight.blueprint.util.VoidGenerator;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/**
 * Handles asynchronous world cloning.
 *
 * <p>Flow:</p>
 * <ol>
 *   <li>Validate source exists, target does not.</li>
 *   <li>Close source world if open (main thread).</li>
 *   <li>Copy world folder on the IO executor (async).</li>
 *   <li>Remove uid.dat and session.lock from clone.</li>
 *   <li>Register clone metadata in storage.</li>
 *   <li>Optionally load clone on main thread.</li>
 * </ol>
 */
public class CloneService {

    private final BlueprintPlugin plugin;
    private final BlueprintStorage storage;
    private final BlueprintConfig config;
    private final WorldService worldService;
    private final OperationLockService opLocks;
    private final Logger logger;

    public CloneService(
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
     * Clones {@code sourceName} into a new world named {@code targetName}.
     *
     * @return a future that completes with the new world's metadata on success,
     *         or completes exceptionally on failure
     */
    public CompletableFuture<WorldMetadata> cloneWorld(
            @NotNull String sourceName,
            @NotNull String targetName,
            @Nullable UUID actor) {

        CompletableFuture<WorldMetadata> future = new CompletableFuture<>();

        try {
            WorldMetadata sourceMeta = storage.getWorld(sourceName);
            if (sourceMeta == null) {
                future.completeExceptionally(new IllegalArgumentException("Source world not found: " + sourceName));
                return future;
            }
            worldService.requireNameAvailable(targetName);

            // Acquire operation lock on both worlds
            if (!opLocks.tryLock(sourceName)) {
                future.completeExceptionally(new IllegalStateException("Source world '" + sourceName + "' is busy."));
                return future;
            }
            if (!opLocks.tryLock(targetName)) {
                opLocks.unlock(sourceName);
                future.completeExceptionally(new IllegalStateException("Target world '" + targetName + "' is busy."));
                return future;
            }

            boolean sourceWasOpen = sourceMeta.getStatus() == WorldStatus.OPEN
                    || sourceMeta.getStatus() == WorldStatus.LOCKED;

            // Close source on main thread before copying
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                Path[] createdTarget = new Path[1]; // set once the target folder exists and is ours to clean up
                try {
                    // Capture the authoritative source folder BEFORE unloading.
                    Path sourceActualPath = worldService.resolveWorldPath(sourceMeta);

                    // Probe the target world to discover where Paper will actually store
                    // it. WorldCreator("blueprint/<name>") maps to a Paper dimension path
                    // (e.g. world/dimensions/minecraft/blueprint/<name>/) that differs from
                    // the computed Bukkit.getWorldContainer()+"/blueprint/<name>" path.
                    Path targetActualPath = probeTargetPath(targetName);
                    createdTarget[0] = targetActualPath;

                    if (sourceWasOpen) {
                        worldService.unloadBukkitWorld(sourceMeta);
                    }

                    // Dispatch file copy to IO executor
                    plugin.getIoExecutor().submit(() -> {
                        try {
                            performCopy(sourceMeta, sourceActualPath, targetActualPath, targetName, actor, sourceWasOpen, future);
                        } catch (Exception e) {
                            discardTarget(targetActualPath, targetName);
                            reopenAndFail(sourceMeta, targetName, sourceWasOpen, future, e);
                        }
                    });
                } catch (Exception e) {
                    if (createdTarget[0] != null) discardTarget(createdTarget[0], targetName);
                    reopenAndFail(sourceMeta, targetName, sourceWasOpen, future, e);
                }
            });

        } catch (RuntimeException e) {
            future.completeExceptionally(e);
        }

        return future;
    }

    /**
     * Discovers the actual on-disk path Paper will use for a new target world by
     * briefly creating and immediately unloading it (save=false so no chunk data
     * is written). Paper may route "blueprint/&lt;name&gt;" through its dimension
     * storage rather than the world container root.
     *
     * <strong>Must be called on the main thread.</strong>
     */
    private @NotNull Path probeTargetPath(@NotNull String targetName) {
        String targetFolder = targetName;
        WorldCreator creator = new WorldCreator(targetFolder)
                .generator(new VoidGenerator())
                .generateStructures(false);
        World world = creator.createWorld();
        if (world == null) {
            throw new IllegalStateException("World '" + targetName + "' could not be created.");
        }
        Path actualPath = world.getWorldFolder().toPath().toAbsolutePath().normalize();
        // Discard the empty world: the copy will overwrite its files, so it must not stay loaded
        if (!Bukkit.unloadWorld(world, false)) {
            throw new IllegalStateException("World '" + targetName + "' could not be prepared for cloning.");
        }
        logger.info("[Blueprint] Clone target actual path: " + actualPath);
        return actualPath;
    }

    private void performCopy(
            @NotNull WorldMetadata sourceMeta,
            @NotNull Path sourceDir,
            @NotNull Path targetDir,
            @NotNull String targetName,
            @Nullable UUID actor,
            boolean sourceWasOpen,
            @NotNull CompletableFuture<WorldMetadata> future) throws IOException, StorageException {

        Path worldContainer = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize();
        String targetFolder = targetName;

        FileUtil.ensureInsideDirectory(worldContainer, sourceDir);
        FileUtil.ensureInsideDirectory(worldContainer, targetDir);

        logger.info("[Blueprint] Cloning '" + sourceMeta.getName() + "' -> '" + targetName + "'...");

        // Snapshots and the metadata record belong to the source world only.
        FileUtil.copyDirectory(sourceDir, targetDir, List.of("snapshots", "blueprint.yml"));

        // Remove files that must not be shared between worlds.
        // level.dat contains the world UUID — Paper 1.21 uses it to detect duplicates,
        // so it must be deleted from the clone so Paper regenerates a fresh identity.
        FileUtil.deleteIfExists(targetDir.resolve("uid.dat"));
        FileUtil.deleteIfExists(targetDir.resolve("session.lock"));
        FileUtil.deleteIfExists(targetDir.resolve("level.dat"));
        FileUtil.deleteIfExists(targetDir.resolve(WorldService.PAPER_ID_FILE));

        // Persist clone metadata
        Instant now = Instant.now();
        WorldMetadata cloneMeta = new WorldMetadata(
                targetName, targetFolder, actor,
                WorldStatus.CLOSED, now, now, null, null);
        storage.saveWorld(cloneMeta);
        storage.logAudit(AuditAction.CLONE_WORLD, targetName, actor,
                "source=" + sourceMeta.getName());

        logger.info("[Blueprint] Clone complete: '" + targetName + "'");

        // The clone is complete and registered from here on, so a failure must no longer discard it.
        // Re-open source world on main thread if it was open before
        // Then optionally open clone
        Runnable finish = () -> {
            try {
                if (sourceWasOpen) {
                    worldService.loadBukkitWorld(sourceMeta); // status is unchanged, so a LOCKED world stays locked
                }

                if (config.isAutoOpenClones()) {
                    worldService.loadBukkitWorld(cloneMeta);
                    cloneMeta.setStatus(WorldStatus.OPEN);
                    cloneMeta.markOpened();
                    storage.saveWorld(cloneMeta);
                }

                unlockBoth(sourceMeta, targetName);
                future.complete(cloneMeta);
            } catch (Exception e) {
                unlockBoth(sourceMeta, targetName);
                future.completeExceptionally(e);
            }
        };
        try {
            plugin.getServer().getScheduler().runTask(plugin, finish);
        } catch (RuntimeException e) { // the plugin is shutting down
            unlockBoth(sourceMeta, targetName);
            future.completeExceptionally(e);
        }
    }

    private void unlockBoth(@NotNull WorldMetadata sourceMeta, @NotNull String targetName) {
        opLocks.unlock(sourceMeta.getName());
        opLocks.unlock(targetName);
    }

    /**
     * Removes what a failed clone left behind, so the name can be used again. Safe because
     * {@link WorldService#requireNameAvailable} proved nothing existed there before the clone.
     */
    private void discardTarget(@NotNull Path targetDir, @NotNull String targetName) {
        try {
            storage.deleteWorld(targetName);
            FileUtil.deleteDirectory(targetDir);
        } catch (IOException | RuntimeException e) {
            logger.warning("[Blueprint] Could not clean up failed clone '" + targetName + "': " + e.getMessage());
        }
    }

    /** Reloads the source world after a failed clone, releases the locks and reports the failure. */
    private void reopenAndFail(@NotNull WorldMetadata sourceMeta, @NotNull String targetName, boolean sourceWasOpen,
                               @NotNull CompletableFuture<?> future, @NotNull Exception cause) {
        Runnable finish = () -> {
            try {
                if (sourceWasOpen) worldService.loadBukkitWorld(sourceMeta);
            } catch (RuntimeException e) {
                logger.severe("[Blueprint] Could not reload '" + sourceMeta.getName() + "': " + e.getMessage());
            } finally {
                unlockBoth(sourceMeta, targetName);
                future.completeExceptionally(cause);
            }
        };
        try {
            plugin.getServer().getScheduler().runTask(plugin, finish);
        } catch (RuntimeException e) { // the plugin is shutting down
            unlockBoth(sourceMeta, targetName);
            future.completeExceptionally(cause);
        }
    }
}
