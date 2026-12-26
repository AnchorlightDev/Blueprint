package dev.anchorlight.blueprint.service;

import dev.anchorlight.blueprint.PluginTestBase;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** A world imported without its spawn data must not leave players over empty space. */
class ImportSpawnTest extends PluginTestBase {

    private void importFort(Consumer<World> terrain) {
        server.terrain.put("fort", world -> {
            clearColumns(world, 0, 0);
            world.setSpawnLocation(0, 65, 0); // what Paper gives a world without spawn data
            terrain.accept(world);
        });
        run("import fort", "imported and loaded");
    }

    /** Mock worlds start with ground everywhere, but Blueprint's are empty. */
    private static void clearColumns(World world, int chunkX, int chunkZ) {
        for (int x = -2; x < 18; x++) {
            for (int z = -2; z < 18; z++) {
                for (int y = world.getMinHeight(); y < 10; y++) {
                    world.getBlockAt(chunkX * 16 + x, y, chunkZ * 16 + z).setType(Material.AIR);
                }
            }
        }
    }

    private static void floor(World world, int centreX, int y, int centreZ) {
        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                world.getBlockAt(centreX + x, y, centreZ + z).setType(Material.STONE);
            }
        }
    }

    /** Writes a region file that lists one chunk of the given size at each index. */
    private void region(String file, int... indexThenSize) throws IOException {
        ByteBuffer data = ByteBuffer.allocate(4096 * (2 + indexThenSize.length / 2));
        for (int i = 0; i < indexThenSize.length; i += 2) {
            int sector = 2 + i / 2;
            data.putInt(indexThenSize[i] * 4, sector << 8 | (indexThenSize[i + 1] / 4096 + 1));
            data.putInt(sector * 4096, indexThenSize[i + 1]);
            data.put(sector * 4096 + 4, (byte) 2);
        }
        Path folder = container.resolve("fort/region");
        Files.createDirectories(folder);
        Files.write(folder.resolve(file), data.array());
    }

    private void assertSpawn(int x, int y, int z) {
        Location spawn = server.getWorld("fort").getSpawnLocation();
        assertEquals(x + "," + y + "," + z,
                spawn.getBlockX() + "," + spawn.getBlockY() + "," + spawn.getBlockZ());
    }

    @Test
    void spawnMovesOntoABuildFarAway() throws IOException {
        region("r.0.0.mca", 0, 100);
        region("r.-2.1.mca", 3, 100, 32 * 5 + 4, 900); // chunk 4,5 of the region: -60,37
        importFort(world -> {
            clearColumns(world, -61, 32);
            clearColumns(world, -60, 37);
            floor(world, -60 * 16 + 8, 99, 37 * 16 + 8);
        });
        assertSpawn(-60 * 16 + 8, 100, 37 * 16 + 8);
    }

    @Test
    void spawnMovesUpOntoABuildAboveIt() throws IOException {
        region("r.0.0.mca", 0, 100);
        importFort(world -> floor(world, 0, 99, 0));
        assertSpawn(0, 100, 0);
    }

    @Test
    void spawnInsideTheGroundMovesToTheSurface() throws IOException {
        region("r.0.0.mca", 0, 100);
        importFort(world -> {
            for (int y = 50; y <= 80; y++) floor(world, 0, y, 0);
        });
        assertSpawn(0, 81, 0);
    }

    @Test
    void safeSpawnIsLeftAlone() throws IOException {
        region("r.0.0.mca", 0, 100);
        importFort(world -> {
            floor(world, 0, 60, 0);
            floor(world, 0, 99, 0); // a roof
        });
        assertSpawn(0, 65, 0);
        assertEquals(Material.AIR, server.getWorld("fort").getBlockAt(0, 64, 0).getType());
    }

    /** Used to load up to 200 empty chunks, which froze a real server for about 4 seconds. */
    @Test
    void searchStopsAfterHalfASecond() throws IOException {
        // Ten empty chunks that look more promising than the one with the build
        int[] chunks = new int[22];
        for (int i = 0; i < 10; i++) {
            chunks[i * 2] = i;
            chunks[i * 2 + 1] = 900;
        }
        chunks[20] = 10;
        chunks[21] = 100;
        region("r.3.3.mca", chunks);
        importFort(world -> {
            for (int i = 0; i <= 10; i++) clearColumns(world, 96 + i, 96);
        });
        World fort = server.getWorld("fort");
        floor(fort, 106 * 16 + 8, 99, 96 * 16 + 8);
        clearPlatform(fort);
        Location spawn = new Location(fort, 0, 65, 0);

        assertNotNull(new SpawnFinder(plugin.getLogger(), () -> 0).findGround(spawn));

        AtomicLong time = new AtomicLong();
        AtomicInteger checks = new AtomicInteger();
        assertNull(new SpawnFinder(plugin.getLogger(), () -> {
            checks.incrementAndGet();
            return time.getAndAdd(100_000_000L); // each chunk takes 0.1 seconds
        }).findGround(spawn));
        assertEquals(6, checks.get()); // at the start, for the region file, then after each of 4 chunks
    }

    /** Reading the exact size of every chunk held up big worlds before the time limit even started. */
    @Test
    void buildIsStillFoundWhenThereIsNoTimeToReadExactSizes() throws IOException {
        region("r.3.3.mca", 0, 900, 1, 900, 10, 9000);
        importFort(world -> {
            for (int i = 0; i <= 10; i++) clearColumns(world, 96 + i, 96);
        });
        World fort = server.getWorld("fort");
        floor(fort, 106 * 16 + 8, 99, 96 * 16 + 8);
        clearPlatform(fort);

        AtomicLong time = new AtomicLong();
        Location ground = new SpawnFinder(plugin.getLogger(), () -> time.getAndAdd(600_000_000L))
                .findGround(new Location(fort, 0, 65, 0));

        assertEquals(new Location(fort, 106 * 16 + 8, 100, 96 * 16 + 8), ground);
    }

    private static void clearPlatform(World world) {
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                world.getBlockAt(x, 64, z).setType(Material.AIR);
            }
        }
    }

    @Test
    void platformIsPlacedWhenThereIsNoGround() throws IOException {
        region("r.0.0.mca", 0, 100);
        importFort(world -> {});
        assertSpawn(0, 65, 0);
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                assertEquals(Material.GLASS, server.getWorld("fort").getBlockAt(x, 64, z).getType());
            }
        }
    }
}
