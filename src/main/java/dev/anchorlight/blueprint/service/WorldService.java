package dev.anchorlight.blueprint.service;

import dev.anchorlight.blueprint.BlueprintPlugin;
import dev.anchorlight.blueprint.config.BlueprintConfig;
import dev.anchorlight.blueprint.database.BlueprintStorage;
import dev.anchorlight.blueprint.database.StorageException;
import dev.anchorlight.blueprint.database.YamlBlueprintStorage;
import dev.anchorlight.blueprint.model.AuditAction;
import dev.anchorlight.blueprint.model.WorldMetadata;
import dev.anchorlight.blueprint.model.WorldStatus;
import dev.anchorlight.blueprint.util.FileUtil;
import dev.anchorlight.blueprint.util.VoidGenerator;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import java.util.logging.Logger;

/**
 * Core service that manages Blueprint world lifecycle:
 * create, open, close, lock, unlock, teleport, and delete.
 */
public class WorldService {

    /** Where Paper 26+ keeps a world's unique ID, relative to the world folder. */
    static final String PAPER_ID_FILE = "data/paper/metadata.dat";

    /** Height of the glass platform in new worlds. Players spawn on the block above it. */
    private static final int PLATFORM_Y = 64;
    private static final long NOON = 6000; // ticks

    private final BlueprintPlugin plugin;
    private final BlueprintStorage storage;
    private final BlueprintConfig config;
    private final OperationLockService opLocks;
    private final Logger logger;

    public WorldService(
            @NotNull BlueprintPlugin plugin,
            @NotNull BlueprintStorage storage,
            @NotNull BlueprintConfig config,
            @NotNull OperationLockService opLocks) {
        this.plugin  = plugin;
        this.storage = storage;
        this.config  = config;
        this.opLocks = opLocks;
        this.logger  = plugin.getLogger();
    }

    /**
     * Registers an externally-prepared world with Blueprint and immediately loads it.
     *
     * <p>Unlike {@link #createWorld}, this keeps the existing terrain. It only changes the spawn
     * if players would fall or be stuck there.</p>
     *
     * <strong>Must be called on the main thread.</strong>
     *
     * @throws IllegalArgumentException if the name is invalid or already registered
     * @throws StorageException         if the world's record cannot be read or saved
     */
    public WorldMetadata importWorld(@NotNull String name, @Nullable UUID actor) throws StorageException {
        if (!config.isValidWorldName(name)) {
            throw new IllegalArgumentException("Invalid world name: " + name);
        }
        if (isReservedName(name)) {
            throw new IllegalArgumentException("'" + name + "' is reserved for the server's own worlds.");
        }
        requireNotBusy(name);
        if (storage.getWorld(name) != null) {
            throw new IllegalArgumentException("World '" + name + "' is already registered in Blueprint.");
        }

        String folderName = name;
        // Look for world data in the world container - search case-insensitively on disk
        // since the folder may have been created with mixed case (e.g. CFCHubExpansion).
        Path importPath    = findImportFolder(name);
        Path dimensionPath = computeDimensionPath(folderName);
        if (hasRegionData(dimensionPath)) {
            if (importPath != null) {
                throw new IllegalArgumentException("World folder already exists on disk: " + name);
            }
            importPath = dimensionPath; // already in place, e.g. an earlier import failed after moving it
        }

        if (importPath == null) {
            Path expected = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize().resolve(name);
            throw new IllegalArgumentException(
                    "No world data found for '" + name + "'. "
                    + "Copy your region/, entities/, and poi/ folders to:\n  " + expected
                    + "\nthen run /bp import " + name + " again.");
        }

        try {
            // A record copied along with the folder describes the original world, not this one.
            FileUtil.deleteIfExists(importPath.resolve(YamlBlueprintStorage.RECORD_FILE));
        } catch (IOException e) {
            throw new IllegalStateException("Could not prepare '" + name + "' for import: " + e.getMessage());
        }

        // Data confirmed - load the world, save its record, apply rules
        World world = Bukkit.getWorld(folderName);
        if (world == null) {
            world = createBukkitWorld(folderName);
        }

        Instant now = Instant.now();
        WorldMetadata meta = new WorldMetadata(name, folderName, actor, WorldStatus.OPEN, now, now, null, null);
        meta.markOpened();
        storage.saveWorld(meta);
        storage.logAudit(AuditAction.IMPORT_WORLD, name, actor, "folder=" + folderName);

        applyBuildWorldRules(world);
        makeSpawnSafe(world);
        world.save();
        logger.info("[Blueprint] Imported world '" + name + "' -> actual path: "
                + world.getWorldFolder().toPath().toAbsolutePath().normalize());
        return meta;
    }

    /**
     * Searches the world container for a folder matching {@code name} case-insensitively
     * and containing region data. If the folder exists under a different case, it is
     * renamed to the canonical lowercase name so Paper's WorldCreator can find it.
     * Returns the resolved path, or {@code null} if no matching data is found.
     */
    private @Nullable Path findImportFolder(@NotNull String name) {
        File worldContainer = Bukkit.getWorldContainer();
        // Exact match first
        File exact = new File(worldContainer, name);
        if (hasRegionData(exact.toPath())) return exact.toPath().toAbsolutePath().normalize();

        // Case-insensitive fallback - common when users upload worlds with mixed-case names
        File[] dirs = worldContainer.listFiles(File::isDirectory);
        if (dirs == null) return null;
        for (File dir : dirs) {
            if (dir.getName().equalsIgnoreCase(name) && hasRegionData(dir.toPath())) {
                if (!dir.getName().equals(name)) {
                    // Rename to canonical lowercase so WorldCreator can locate the folder
                    File canonical = new File(worldContainer, name);
                    if (dir.renameTo(canonical)) {
                        logger.info("[Blueprint] Renamed '" + dir.getName() + "' -> '" + name + "' for import.");
                        return canonical.toPath().toAbsolutePath().normalize();
                    }
                    logger.warning("[Blueprint] Could not rename '" + dir.getName() + "'; trying as-is.");
                }
                return dir.toPath().toAbsolutePath().normalize();
            }
        }
        return null;
    }

    /**
     * Works out where Paper 26 keeps a world's files: inside the main world's folder, at
     * {@code <world container>/<main world>/dimensions/minecraft/<name>/}.
     */
    private @NotNull Path computeDimensionPath(@NotNull String folderName) {
        // The main world is not always the configured fallback world, so ask the server for it.
        // Its getWorldFolder() is no help: that is already inside dimensions/minecraft/.
        return Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize()
                .resolve(Bukkit.getWorlds().get(0).getName())
                .resolve("dimensions/minecraft")
                .resolve(folderName);
    }

    private boolean hasRegionData(@NotNull Path worldPath) {
        Path regionDir = worldPath.resolve("region");
        if (!Files.isDirectory(regionDir)) return false;
        try (var files = Files.list(regionDir)) {
            return files.anyMatch(p -> p.getFileName().toString().endsWith(".mca"));
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Creates and registers a new managed world.
     * If {@code autoOpenCreatedWorlds} is true in config, the world is loaded on the main thread.
     *
     * @param name  logical world name (validated)
     * @param owner UUID of the creating player; null for console
     * @throws IllegalArgumentException if the name is invalid or already taken
     * @throws StorageException         if the world's record cannot be read or saved
     */
    public WorldMetadata createWorld(@NotNull String name, @Nullable UUID owner) throws StorageException {
        requireNameAvailable(name);
        requireNotBusy(name);

        String folderName = name;

        Instant now = Instant.now();
        WorldMetadata meta = new WorldMetadata(name, folderName, owner, WorldStatus.CLOSED, now, now, null, null);

        if (config.isAutoOpenCreatedWorlds()) {
            meta.setStatus(WorldStatus.OPEN);
            meta.markOpened();
        }

        storage.saveWorld(meta);

        if (config.isAutoOpenCreatedWorlds()) {
            // World creation must happen on the main thread
            if (Bukkit.isPrimaryThread()) {
                try {
                    loadBukkitWorld(meta);
                } catch (RuntimeException e) {
                    storage.deleteWorld(name); // don't leave a record for a world that never existed
                    throw e;
                }
            } else {
                // Schedule on the main thread and wait (we are already async)
                plugin.getServer().getScheduler().runTask(plugin, () -> loadBukkitWorld(meta));
            }
        }

        storage.logAudit(AuditAction.CREATE_WORLD, name, owner, "folder=" + folderName);
        return meta;
    }

    /**
     * Opens (loads) a closed world.
     *
     * <p>Must be called from the main server thread, or will be scheduled there.</p>
     */
    public void openWorld(@NotNull String name) throws StorageException {
        WorldMetadata meta = requireWorld(name);
        requireNotBusy(name);

        if (meta.getStatus() == WorldStatus.OPEN) {
            throw new IllegalStateException("World '" + name + "' is already open.");
        }
        if (meta.getStatus() == WorldStatus.LOCKED) {
            // Opening would silently clear the lock without the unlock permission.
            throw new IllegalStateException("World '" + name + "' is already open and locked.");
        }

        ensureMainThread(() -> loadBukkitWorld(meta));

        meta.setStatus(WorldStatus.OPEN);
        meta.markOpened();
        storage.saveWorld(meta);
        storage.logAudit(AuditAction.OPEN_WORLD, name, null, null);
    }

    /**
     * Closes (unloads) an open world, evacuating players to the fallback world.
     */
    public void closeWorld(@NotNull String name) throws StorageException {
        WorldMetadata meta = requireWorld(name);
        requireNotBusy(name);

        if (meta.getStatus() == WorldStatus.CLOSED) {
            throw new IllegalStateException("World '" + name + "' is already closed.");
        }

        ensureMainThread(() -> unloadBukkitWorld(meta));

        meta.setStatus(WorldStatus.CLOSED);
        meta.markClosed();
        storage.saveWorld(meta);
        storage.logAudit(AuditAction.CLOSE_WORLD, name, null, null);
    }

    /**
     * Teleports a player to the spawn of the named world.
     * The world must be OPEN or LOCKED. If it is marked open in its record but not
     * actually loaded (e.g. after a server restart), it is auto-loaded first.
     */
    public void teleport(@NotNull Player player, @NotNull String name) throws StorageException {
        WorldMetadata meta = requireWorld(name);
        requireNotBusy(name);

        if (meta.getStatus() == WorldStatus.CLOSED) {
            throw new IllegalStateException("World '" + name + "' is closed and must be opened before teleporting.");
        }

        World world = Bukkit.getWorld(meta.getFolderName());
        if (world == null) {
            // The record says OPEN or LOCKED but the world is not loaded - recover by loading it now.
            // This can happen after a server restart since Blueprint worlds aren't in
            // server.properties and won't auto-load with Bukkit.
            if (!Bukkit.isPrimaryThread()) {
                // Must load on main thread; schedule and abort this call - the player
                // should re-issue the command. We inform them below.
                plugin.getServer().getScheduler().runTask(plugin, () -> loadBukkitWorld(meta));
                throw new IllegalStateException("World '" + name + "' was loading, try again in a moment.");
            }
            loadBukkitWorld(meta);
            world = Bukkit.getWorld(meta.getFolderName());
            if (world == null) {
                throw new IllegalStateException("World '" + name + "' could not be loaded.");
            }
        }

        final World finalWorld = world;
        if (Bukkit.isPrimaryThread()) {
            player.teleport(finalWorld.getSpawnLocation());
        } else {
            plugin.getServer().getScheduler().runTask(plugin, () -> player.teleport(finalWorld.getSpawnLocation()));
        }
    }

    /**
     * Locks a world, enabling ProtectionListener blocks.
     */
    public void lockWorld(@NotNull String name) throws StorageException {
        WorldMetadata meta = requireWorld(name);
        requireNotBusy(name);
        if (meta.getStatus() == WorldStatus.LOCKED) {
            throw new IllegalStateException("World '" + name + "' is already locked.");
        }

        // The world must be loaded to enforce protection; open it if closed
        if (meta.getStatus() == WorldStatus.CLOSED) {
            ensureMainThread(() -> loadBukkitWorld(meta));
        }

        meta.setStatus(WorldStatus.LOCKED);
        storage.saveWorld(meta);
        storage.logAudit(AuditAction.LOCK_WORLD, name, null, null);
    }

    /**
     * Unlocks a locked world, reverting it to OPEN status.
     */
    public void unlockWorld(@NotNull String name) throws StorageException {
        WorldMetadata meta = requireWorld(name);
        requireNotBusy(name);
        if (meta.getStatus() != WorldStatus.LOCKED) {
            throw new IllegalStateException("World '" + name + "' is not locked.");
        }

        meta.setStatus(WorldStatus.OPEN);
        storage.saveWorld(meta);
        storage.logAudit(AuditAction.UNLOCK_WORLD, name, null, null);
    }

    /**
     * Deletes a managed world: unloads it, deletes the folder async, removes metadata.
     * The caller must hold the operation lock for this world.
     *
     * @param actor UUID of the player or admin deleting the world; null for console
     */
    public void deleteWorld(@NotNull String name, @Nullable UUID actor) throws StorageException, IOException {
        WorldMetadata meta = requireWorld(name);

        if (isReservedName(meta.getFolderName())) {
            // The folder belongs to the server, not to Blueprint: drop the record, never the files.
            storage.deleteWorld(name);
            storage.logAudit(AuditAction.DELETE_WORLD, name, actor, "record only, reserved name");
            logger.warning("[Blueprint] Removed the record for reserved world '" + name + "'; its files were kept.");
            return;
        }

        // Capture actual path while world may still be loaded, then unload
        Path worldPath = resolveWorldPath(meta);
        if (meta.getStatus() != WorldStatus.CLOSED) {
            try {
                runOnMainThreadAndWait(() -> unloadBukkitWorld(meta));
            } catch (IOException e) {
                throw new IOException("Failed to unload world before delete: " + e.getMessage());
            }
        }

        // Validate the world folder is inside the configured world container
        Path worldContainer = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize();
        FileUtil.ensureInsideDirectory(worldContainer, worldPath);
        FileUtil.deleteDirectory(worldPath);

        storage.deleteWorld(name);
        storage.logAudit(AuditAction.DELETE_WORLD, name, actor, "folder=" + meta.getFolderName());
        logger.info("[Blueprint] Deleted world '" + name + "' (actor=" + actor + ")");
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    /** Fetches world metadata or throws a user-friendly exception. */
    public WorldMetadata requireWorld(@NotNull String name) throws StorageException {
        WorldMetadata meta = storage.getWorld(name);
        if (meta == null) {
            throw new IllegalArgumentException("World not found: " + name);
        }
        return meta;
    }

    /**
     * Returns true for names that resolve to the server's own dimensions. Paper stores world
     * {@code <name>} under the key {@code minecraft:<name>}, so a Blueprint world called
     * "overworld" would share its folder with the main world.
     */
    boolean isReservedName(@NotNull String name) {
        String main = Bukkit.getWorlds().get(0).getName();
        return Stream.of("overworld", "the_nether", "the_end", main, main + "_nether", main + "_the_end")
                .anyMatch(name::equalsIgnoreCase);
    }

    /**
     * Ensures a new world can be called {@code name} without touching anything that already exists.
     *
     * @throws IllegalArgumentException if the name is invalid, reserved, registered or used on disk
     */
    void requireNameAvailable(@NotNull String name) throws StorageException {
        if (!config.isValidWorldName(name)) {
            throw new IllegalArgumentException("Invalid world name: " + name);
        }
        if (isReservedName(name)) {
            throw new IllegalArgumentException("'" + name + "' is reserved for the server's own worlds.");
        }
        if (storage.getWorld(name) != null) {
            throw new IllegalArgumentException("World already exists: " + name);
        }
        if (Bukkit.getWorld(name) != null
                || new File(Bukkit.getWorldContainer(), name).exists()
                || Files.exists(computeDimensionPath(name))) {
            throw new IllegalArgumentException("World folder already exists on disk: " + name);
        }
    }

    /** Rejects changes to a world whose files are being copied, restored, renamed or deleted. */
    private void requireNotBusy(@NotNull String name) {
        if (opLocks.isLocked(name)) {
            throw new IllegalStateException("World '" + name + "' is busy. Try again later.");
        }
    }

    /** Finds the folder holding a world's region data, whether or not the world is loaded. */
    public @NotNull Path resolveWorldPath(@NotNull WorldMetadata meta) {
        if (isReservedName(meta.getFolderName())) {
            throw new IllegalStateException("'" + meta.getName() + "' is one of the server's own worlds.");
        }
        World world = Bukkit.getWorld(meta.getFolderName());
        if (world != null) {
            // Authoritative path when loaded - Paper may have migrated the folder.
            return world.getWorldFolder().toPath().toAbsolutePath().normalize();
        }
        // A closed world cannot be asked, so look where Paper 26 keeps it first.
        Path dimensionPath = computeDimensionPath(meta.getFolderName());
        if (!hasRegionData(dimensionPath)) {
            // Worlds not migrated yet, and servers without the dimension layout, keep their files directly in the container.
            Path flatPath = new File(Bukkit.getWorldContainer(), meta.getFolderName())
                    .toPath().toAbsolutePath().normalize();
            if (hasRegionData(flatPath)) return flatPath;
        }
        return dimensionPath;
    }

    /** Removes uid.dat from both the flat stub folder and the dimension path. */
    private void deleteUidFiles(@NotNull String folderName) {
        try {
            FileUtil.deleteIfExists(new File(Bukkit.getWorldContainer(), folderName).toPath().resolve("uid.dat"));
            FileUtil.deleteIfExists(computeDimensionPath(folderName).resolve("uid.dat"));
        } catch (IOException ignored) {}
    }

    /**
     * Has Bukkit load (or create) the world, first moving files that Paper's own migration of flat
     * world folders would skip or delete.
     */
    private @NotNull World createBukkitWorld(@NotNull String folderName) {
        Path flatPath      = new File(Bukkit.getWorldContainer(), folderName).toPath().toAbsolutePath().normalize();
        Path dimensionPath = computeDimensionPath(folderName);
        Path recordFile    = flatPath.resolve(YamlBlueprintStorage.RECORD_FILE);
        byte[] record      = null;
        try {
            if (Files.exists(recordFile)) record = Files.readAllBytes(recordFile);
            if (usesDimensionLayout()) moveIntoDimension(flatPath, dimensionPath);
        } catch (IOException e) {
            throw new IllegalStateException("World '" + folderName + "' could not be prepared for loading: " + e.getMessage());
        }
        // A copied world carries the original's ID, which makes Bukkit reject it as a duplicate.
        deleteUidFiles(folderName);

        try {
            // Always use VoidGenerator: existing chunks load from region files regardless.
            WorldCreator creator = new WorldCreator(folderName)
                    .generator(new VoidGenerator())
                    .generateStructures(false);
            World world = creator.createWorld();
            if (world == null) {
                // Paper returns null for a duplicate ID, which older Blueprint clones have.
                logger.warning("[Blueprint] '" + folderName + "' shares its ID with another world; giving it a new one.");
                FileUtil.deleteIfExists(dimensionPath.resolve(PAPER_ID_FILE));
                world = creator.createWorld();
            }
            if (world == null) {
                throw new IllegalStateException("World '" + folderName + "' could not be loaded.");
            }
            return world;
        } catch (IOException e) {
            throw new IllegalStateException("World '" + folderName + "' could not be loaded: " + e.getMessage());
        } finally {
            restoreRecord(recordFile, record);
        }
    }

    /** True if the server stores worlds as dimensions of the main world (Paper 26+). */
    private boolean usesDimensionLayout() {
        return Files.isDirectory(computeDimensionPath("overworld"));
    }

    /**
     * Moves what Paper's migration does not carry over. It only migrates folders that have a
     * level.dat, and afterwards deletes the whole flat folder, snapshots included.
     */
    private void moveIntoDimension(@NotNull Path flatPath, @NotNull Path dimensionPath) throws IOException {
        boolean paperMigrates = Files.exists(flatPath.resolve("level.dat")) || Files.exists(flatPath.resolve("level.dat_old"));
        if (!paperMigrates && hasRegionData(dimensionPath)) return; // already in place
        List<String> folders = paperMigrates
                ? List.of("snapshots")
                : List.of("region", "entities", "poi", "data", "snapshots");
        for (String folder : folders) {
            Path from = flatPath.resolve(folder);
            Path to   = dimensionPath.resolve(folder);
            if (Files.isDirectory(from) && !Files.exists(to)) {
                Files.createDirectories(dimensionPath);
                moveFolder(from, to);
            } else if (folder.equals("snapshots") && Files.isDirectory(from)) {
                // An earlier attempt moved the older snapshots and then failed: add the newer ones.
                List<Path> snapshots;
                try (Stream<Path> files = Files.list(from)) {
                    snapshots = files.toList();
                }
                for (Path snapshot : snapshots) {
                    Path target = to.resolve(snapshot.getFileName());
                    if (!Files.exists(target)) moveFolder(snapshot, target);
                }
            }
        }
    }

    /** Puts back a blueprint.yml that Paper's migration deleted along with the flat folder. */
    private void restoreRecord(@NotNull Path recordFile, @Nullable byte[] record) {
        if (record == null || Files.exists(recordFile)) return;
        try {
            Files.createDirectories(recordFile.getParent());
            Files.write(recordFile, record);
        } catch (IOException e) {
            logger.severe("[Blueprint] Could not restore " + recordFile + ": " + e.getMessage());
        }
    }

    void loadBukkitWorld(@NotNull WorldMetadata meta) {
        World existing = Bukkit.getWorld(meta.getFolderName());
        if (existing != null) {
            applyBuildWorldRules(existing);
            return;
        }

        World world = createBukkitWorld(meta.getFolderName());
        applyBuildWorldRules(world);

        // Ask the loaded world where its files are instead of working the path out: a wrong guess
        // would treat an existing build as new and place a platform in it.
        Path actualFolder = world.getWorldFolder().toPath().toAbsolutePath().normalize();
        boolean isNew = !Files.isDirectory(actualFolder.resolve("region"));
        logger.info("[Blueprint] loadBukkitWorld '" + meta.getName() + "'"
                + " actual=" + actualFolder + " isNew=" + isNew);

        if (isNew) {
            world.setSpawnLocation(0, PLATFORM_Y + 1, 0);
            generateSpawnPlatform(world);
        }
        world.save();
    }

    /** Places a 3x3 glass floor, so players do not fall when they first enter an empty world. */
    private void generateSpawnPlatform(@NotNull World world) {
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                Block block = world.getBlockAt(x, PLATFORM_Y, z);
                if (block.getType().isAir()) block.setType(Material.GLASS);
            }
        }
    }

    /**
     * Moves an imported world's spawn onto the build if it is over empty space or inside the
     * ground, which happens when the world comes without its spawn data. Places a platform
     * if the world has no ground at all.
     */
    private void makeSpawnSafe(@NotNull World world) {
        SpawnFinder finder = new SpawnFinder(logger);
        Location spawn = world.getSpawnLocation();
        if (finder.isSafe(spawn)) return;

        Location ground = finder.findGround(spawn);
        if (ground == null) {
            ground = new Location(world, 0, PLATFORM_Y + 1, 0);
            generateSpawnPlatform(world);
        }
        world.setSpawnLocation(ground.getBlockX(), ground.getBlockY(), ground.getBlockZ());
        logger.info("[Blueprint] The spawn of '" + world.getName() + "' was not safe, so it is now at "
                + ground.getBlockX() + ", " + ground.getBlockY() + ", " + ground.getBlockZ() + ".");
    }

    /**
     * Makes a world safe to build in: no natural mobs, no mob griefing, and always noon.
     * Applied on every load, so it overrides game rules changed by hand.
     * <strong>Must be called on the main thread.</strong>
     */
    private void applyBuildWorldRules(@NotNull World world) {
        // Disable all mob spawning
        world.setSpawnFlags(false, false); // monsters=false, animals=false
        world.setGameRule(org.bukkit.GameRule.DO_MOB_SPAWNING, false);
        world.setGameRule(org.bukkit.GameRule.DO_PATROL_SPAWNING, false);
        world.setGameRule(org.bukkit.GameRule.DO_TRADER_SPAWNING, false);
        world.setGameRule(org.bukkit.GameRule.DO_INSOMNIA, false);       // no phantoms
        world.setGameRule(org.bukkit.GameRule.DISABLE_RAIDS, true);      // no raids
        world.setGameRule(org.bukkit.GameRule.DO_WARDEN_SPAWNING, false); // no wardens
        // Prevent mob griefing (creeper explosions, enderman block picking, etc.)
        world.setGameRule(org.bukkit.GameRule.MOB_GRIEFING, false);
        // Lock build worlds to permanent day
        world.setGameRule(org.bukkit.GameRule.DO_DAYLIGHT_CYCLE, false);
        world.setTime(NOON);
        // Suppress advancement chat announcements in build worlds
        world.setGameRule(org.bukkit.GameRule.ANNOUNCE_ADVANCEMENTS, false);
    }

    /**
     * Re-loads all worlds that were OPEN or LOCKED when the server last stopped.
     * Call this during plugin startup after services are ready.
     * <strong>Must be called on the main thread.</strong>
     */
    public void restoreOpenWorlds() throws StorageException {
        List<WorldMetadata> all = storage.listAllWorlds();

        if (config.isCloseOnRestart()) {
            int count = 0;
            for (WorldMetadata meta : all) {
                if (meta.getStatus().isLoaded()) {
                    meta.setStatus(WorldStatus.CLOSED);
                    meta.markClosed();
                    storage.saveWorld(meta);
                    count++;
                }
            }
            if (count > 0) {
                logger.info("[Blueprint] Marked " + count + " world(s) as CLOSED on restart (close-on-restart=true).");
            }
            return;
        }

        int count = 0;
        for (WorldMetadata meta : all) {
            if (meta.getStatus().isLoaded()) {
                try {
                    loadBukkitWorld(meta);
                    count++;
                } catch (RuntimeException e) {
                    // One broken world must not stop the others, or the plugin, from loading.
                    logger.severe("[Blueprint] Could not restore world '" + meta.getName() + "': " + e.getMessage());
                }
            }
        }
        if (count > 0) {
            logger.info("[Blueprint] Restored " + count + " world(s) from previous session.");
        }
    }

    /**
     * Evacuates players and unloads the world.
     * <strong>Must be called on the main thread.</strong>
     *
     * @throws IllegalStateException if the world cannot be unloaded
     */
    void unloadBukkitWorld(@NotNull WorldMetadata meta) {
        World world = Bukkit.getWorld(meta.getFolderName());
        if (world == null) return;

        // Move players to fallback world before unloading
        World fallback = Bukkit.getWorld(config.getFallbackWorld());
        if (fallback == null || fallback.equals(world)) fallback = Bukkit.getWorlds().get(0); // last resort

        for (Player p : world.getPlayers()) {
            p.teleport(fallback.getSpawnLocation());
            p.sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                    .deserialize("<yellow>You were moved to the fallback world because '" + meta.getName() + "' was unloaded."));
        }

        // Explicitly save all chunks before unloading so file operations see a fully
        // flushed state. world.save() can schedule an async flush that may not complete
        // before unloadWorld returns, so we also pass save=true to unloadWorld to force a
        // synchronous save as part of the unload. Passing false here was dropping world data.
        world.save();
        if (!Bukkit.unloadWorld(world, true)) {
            throw new IllegalStateException("Failed to unload world '" + meta.getName() + "' — cannot proceed with file operations.");
        }
    }

    /**
     * Runs {@code task} on the main thread.
     * If already on the main thread, runs immediately; otherwise schedules synchronously.
     * <p>Note: the "synchronous" scheduler variant blocks the calling thread, so we run
     * async tasks and schedule the Bukkit-API portion back on the main thread.</p>
     */
    private void ensureMainThread(@NotNull Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            // We can't block here without deadlock risk; callers in async context should
            // schedule back to the main thread themselves. This is a best-effort convenience.
            plugin.getServer().getScheduler().runTask(plugin, task);
        }
    }

    /**
     * Renames a managed world: evacuates players, renames the world folder on disk,
     * updates its record (and all snapshot references) atomically, then reloads
     * the world if it was previously open.
     *
     * <p>Designed to be called from a background thread; Bukkit operations are
     * dispatched to the main thread and awaited.</p>
     *
     * @param actor UUID of the requesting player for the audit log; null for console
     * @return the new {@link WorldMetadata} record
     */
    public WorldMetadata renameWorld(@NotNull String oldName, @NotNull String newName, @Nullable UUID actor)
            throws StorageException, IOException {
        WorldMetadata meta = requireWorld(oldName);
        requireNameAvailable(newName);

        String newFolderName = newName;
        // Capture old actual path before any potential unload (post-migration dimension path)
        Path oldFolder = resolveWorldPath(meta);
        // Keep the renamed world beside the old one, whichever folder layout the server uses
        Path newFolder = oldFolder.resolveSibling(newFolderName);

        boolean wasLoaded = meta.getStatus() != WorldStatus.CLOSED;

        // ── 1. Unload on the main thread (evacuates players) ──────────────
        if (wasLoaded) {
            runOnMainThreadAndWait(() -> unloadBukkitWorld(meta));
        }

        // ── 2. Rename folder on disk, then the record and its snapshots ────
        boolean moved = false;
        try {
            if (Files.exists(oldFolder)) { // absent if the world was never opened
                moveFolder(oldFolder, newFolder);
                moved = true;
            }
            storage.renameWorld(oldName, newName, newFolderName);
        } catch (IOException | RuntimeException e) {
            // Put things back so the world stays usable under its old name
            if (moved) moveFolder(newFolder, oldFolder);
            if (wasLoaded) ensureMainThread(() -> loadBukkitWorld(meta));
            throw e;
        }

        // ── 3. Audit ───────────────────────────────────────────────────────
        storage.logAudit(AuditAction.RENAME_WORLD, newName, actor, "renamed-from=" + oldName);

        // ── 4. Reload on main thread if it was loaded ──────────────────────
        WorldMetadata newMeta = requireWorld(newName);
        if (wasLoaded) {
            if (Bukkit.isPrimaryThread()) {
                loadBukkitWorld(newMeta);
            } else {
                plugin.getServer().getScheduler().runTask(plugin, () -> loadBukkitWorld(newMeta));
            }
        }

        logger.info("[Blueprint] Renamed world '" + oldName + "' -> '" + newName + "'");
        return newMeta;
    }

    private static void moveFolder(@NotNull Path from, @NotNull Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(from, to);
        }
    }

    /**
     * Runs {@code task} on the main thread and blocks the calling thread until it completes.
     * If already on the main thread, runs immediately.
     */
    private void runOnMainThreadAndWait(@NotNull Runnable task) throws IOException {
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }
        CompletableFuture<Void> done = new CompletableFuture<>();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            try {
                task.run();
                done.complete(null);
            } catch (RuntimeException e) {
                done.completeExceptionally(e); // report it now instead of waiting for the timeout
            }
        });
        try {
            done.get(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted waiting for main-thread task");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException cause) throw cause;
            throw new IOException("Main-thread task failed", e.getCause());
        } catch (TimeoutException e) {
            throw new IOException("Main-thread task did not complete in time: " + e.getMessage());
        }
    }

    public List<WorldMetadata> listWorlds(int page) throws StorageException {
        return storage.listWorlds(page, config.getPageSize());
    }

    /**
     * Returns the logical names of all managed worlds, optionally filtered by status.
     * Pass no arguments to get every world regardless of status.
     * Results are sorted alphabetically.
     */
    public List<String> worldNames(WorldStatus... statuses) throws StorageException {
        Set<WorldStatus> filter = statuses.length > 0 ? Set.copyOf(Arrays.asList(statuses)) : Set.of();
        return storage.listAllWorlds().stream()
                .filter(m -> filter.isEmpty() || filter.contains(m.getStatus()))
                .map(WorldMetadata::getName)
                .sorted()
                .toList();
    }
}
