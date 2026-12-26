package dev.anchorlight.blueprint.service;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds a safe place to spawn in an imported world.
 *
 * <p>A world imported without its spawn data gets Blueprint's default spawn, which may be over
 * empty space, or inside the ground.</p>
 */
final class SpawnFinder {

    private static final Pattern REGION_FILE = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
    private static final int CHUNKS_PER_REGION_SIDE = 32;
    private static final int SECTOR_BYTES = 4096;
    /** Set in a chunk's compression byte when it is so big that it is kept in its own .mcc file. */
    private static final int STORED_SEPARATELY = 0x80;
    /** Loading chunks holds up the whole server, so stop looking after half a second. */
    private static final long SEARCH_LIMIT_NANOS = 500_000_000L;
    /** Part of the time above. In a big world, reading every chunk's exact size takes seconds. */
    private static final long EXACT_SIZE_LIMIT_NANOS = 250_000_000L;

    private final Logger logger;
    private final LongSupplier nanoClock;

    SpawnFinder(@NotNull Logger logger) {
        this(logger, System::nanoTime);
    }

    /** Lets tests control the time. */
    SpawnFinder(@NotNull Logger logger, @NotNull LongSupplier nanoClock) {
        this.logger = logger;
        this.nanoClock = nanoClock;
    }

    private record StoredChunk(int x, int z, int size) {}

    /** Whether a player at this spawn would land on something, and not be stuck inside blocks. */
    boolean isSafe(@NotNull Location spawn) {
        World world = spawn.getWorld();
        int x = spawn.getBlockX(), y = spawn.getBlockY(), z = spawn.getBlockZ();
        if (y >= world.getMinHeight() && y + 1 < world.getMaxHeight()
                && world.getBlockAt(x, y, z).getType().isOccluding()
                && world.getBlockAt(x, y + 1, z).getType().isOccluding()) {
            return false;
        }
        // Start at the feet: the player may be standing on a slab
        for (int below = Math.min(y, world.getMaxHeight() - 1); below >= world.getMinHeight(); below--) {
            if (world.getBlockAt(x, below, z).getType().isSolid()) return true;
        }
        return false;
    }

    /**
     * Finds ground to stand on: straight above or below the spawn if possible, otherwise
     * on the build itself. Returns {@code null} if there is none, or the search takes too long.
     */
    @Nullable Location findGround(@NotNull Location spawn) {
        World world = spawn.getWorld();
        Location inColumn = topOfColumn(world, spawn.getBlockX(), spawn.getBlockZ());
        if (inColumn != null) return inColumn;

        // Empty chunks take the least space on disk, so the biggest one is part of the build.
        long start = nanoClock.getAsLong();
        List<StoredChunk> chunks = readStoredChunks(world.getWorldFolder().toPath().resolve("region"), start);
        chunks.sort(Comparator.comparingInt(StoredChunk::size).reversed());
        for (StoredChunk chunk : chunks) {
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    // (i + 8) % 16 starts in the middle of the chunk, away from its edge
                    Location ground = topOfColumn(world,
                            chunk.x * 16 + (x + 8) % 16, chunk.z * 16 + (z + 8) % 16);
                    if (ground != null) return ground;
                }
            }
            // Checked after each chunk, so the biggest one is always tried
            if (nanoClock.getAsLong() - start >= SEARCH_LIMIT_NANOS) break;
        }
        return null;
    }

    /** The space above the highest block, or {@code null} if that block cannot be stood on. */
    private @Nullable Location topOfColumn(@NotNull World world, int x, int z) {
        int y = world.getHighestBlockYAt(x, z);
        if (y < world.getMinHeight() || y + 2 >= world.getMaxHeight()) return null; // no room for a player
        Block block = world.getBlockAt(x, y, z);
        return block.getType().isSolid() ? new Location(world, x, y + 1, z) : null;
    }

    private @NotNull List<StoredChunk> readStoredChunks(@NotNull Path regionFolder, long start) {
        List<StoredChunk> chunks = new ArrayList<>();
        if (!Files.isDirectory(regionFolder)) return chunks;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(regionFolder, "*.mca")) {
            for (Path file : files) {
                Matcher name = REGION_FILE.matcher(file.getFileName().toString());
                if (!name.matches()) continue;
                boolean exactSizes = nanoClock.getAsLong() - start < EXACT_SIZE_LIMIT_NANOS;
                try {
                    readRegion(file, Integer.parseInt(name.group(1)), Integer.parseInt(name.group(2)),
                            exactSizes, chunks);
                } catch (IOException | NumberFormatException e) {
                    logger.warning("[Blueprint] Skipped " + file + " while looking for a spawn: " + e.getMessage());
                }
            }
        } catch (IOException e) {
            logger.warning("[Blueprint] Could not list " + regionFolder + ": " + e.getMessage());
        }
        return chunks;
    }

    /**
     * Lists the chunks in a region file. The file starts with one 4-byte entry per chunk: where the
     * chunk is (3 bytes) and its length (1 byte), both in 4096-byte sectors. At that place are the
     * chunk's exact length in bytes (4 bytes) and its compression type (1 byte).
     *
     * @param exactSizes whether to read each chunk's exact length, or just use its sectors (much faster)
     */
    private void readRegion(Path file, int regionX, int regionZ, boolean exactSizes,
                            List<StoredChunk> chunks) throws IOException {
        try (FileChannel channel = FileChannel.open(file)) {
            ByteBuffer header = ByteBuffer.allocate(SECTOR_BYTES);
            if (!readFully(channel, header, 0)) return; // new region files can be empty
            for (int i = 0; i < CHUNKS_PER_REGION_SIDE * CHUNKS_PER_REGION_SIDE; i++) {
                int entry = header.getInt(i * Integer.BYTES);
                if (entry == 0) continue; // chunk not saved
                // The least it can be, so that it never outranks a chunk known to be bigger
                int size = ((entry & 0xFF) - 1) * SECTOR_BYTES;
                if (exactSizes) {
                    ByteBuffer details = ByteBuffer.allocate(Integer.BYTES + 1);
                    if (!readFully(channel, details, (long) (entry >>> 8) * SECTOR_BYTES)) continue;
                    boolean separate = (details.get(Integer.BYTES) & STORED_SEPARATELY) != 0;
                    size = separate ? Integer.MAX_VALUE : details.getInt(0);
                }
                chunks.add(new StoredChunk(
                        regionX * CHUNKS_PER_REGION_SIDE + i % CHUNKS_PER_REGION_SIDE,
                        regionZ * CHUNKS_PER_REGION_SIDE + i / CHUNKS_PER_REGION_SIDE,
                        size));
            }
        }
    }

    /** Fills the buffer from {@code position}; returns false if the file ends first. */
    private boolean readFully(FileChannel channel, ByteBuffer buffer, long position) throws IOException {
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer, position + buffer.position());
            if (read < 0) return false;
        }
        return true;
    }
}
