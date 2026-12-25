package dev.anchorlight.blueprint;

import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/**
 * A mock server whose worlds have real folders, laid out the way Paper does it:
 * {@code <container>/world/dimensions/minecraft/<name>/}.
 */
public class DiskServer extends ServerMock {

    private final Path container;
    /** World names that fail to load, to simulate a broken world. */
    public final Set<String> brokenWorlds = new HashSet<>();

    public DiskServer(Path container) {
        this.container = container;
    }

    public Path dimension(String name) {
        return container.resolve("world/dimensions/minecraft").resolve(name);
    }

    /** Adds the server's own main world, stored as "overworld" like Paper does. */
    public void addMainWorld() {
        addWorld(new DiskWorld("world", dimension("overworld")));
    }

    @Override
    public File getWorldContainer() {
        return container.toFile();
    }

    @Override
    public World createWorld(WorldCreator creator) {
        String name = creator.name();
        World existing = getWorld(name);
        if (existing != null) return existing;
        if (brokenWorlds.contains(name)) return null;
        // Paper rejects a name whose key belongs to another loaded world
        if (Set.of("overworld", "the_nether", "the_end").contains(name)) {
            throw new IllegalArgumentException("Cannot create a world with key minecraft:" + name);
        }
        DiskWorld world = new DiskWorld(name, dimension(name));
        addWorld(world);
        return world;
    }

    @Override
    public boolean unloadWorld(World world, boolean save) {
        if (!world.getPlayers().isEmpty()) return false;
        if (save) world.save();
        return removeWorld((WorldMock) world);
    }

    public static class DiskWorld extends WorldMock {
        private final Path folder;

        DiskWorld(String name, Path folder) {
            super(new WorldCreator(name));
            this.folder = folder;
            try {
                Files.createDirectories(folder);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override public File getWorldFolder() { return folder.toFile(); }
        @Override public void setSpawnFlags(boolean monsters, boolean animals) {}

        @Override
        public void save() {
            Path region = folder.resolve("region/r.0.0.mca");
            try {
                Files.createDirectories(region.getParent());
                if (!Files.exists(region)) Files.writeString(region, "empty");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
