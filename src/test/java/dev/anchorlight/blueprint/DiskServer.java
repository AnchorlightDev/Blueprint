package dev.anchorlight.blueprint;

import dev.anchorlight.blueprint.util.FileUtil;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * A mock server whose worlds have real folders, laid out the way Paper does it:
 * {@code <container>/world/dimensions/minecraft/<name>/}.
 */
public class DiskServer extends ServerMock {

    private final Path container;
    /** Older Paper versions keep each world directly in the container, with its ID in uid.dat. */
    private final boolean flatLayout;
    /** World names that fail to load, to simulate a broken world. */
    public final Set<String> brokenWorlds = new HashSet<>();
    /** Sets up the blocks and spawn of a world, by name, when it loads. */
    public final Map<String, Consumer<World>> terrain = new HashMap<>();

    public DiskServer(Path container, boolean flatLayout) {
        this.container = container;
        this.flatLayout = flatLayout;
    }

    /** Where the server keeps the world's files. */
    public Path dimension(String name) {
        if (flatLayout) return container.resolve(name);
        return container.resolve("world/dimensions/minecraft").resolve(name);
    }

    /** Adds the server's own main world, stored as "overworld" like Paper does. */
    public void addMainWorld() {
        addWorld(new DiskWorld("world", dimension(flatLayout ? "world" : "overworld"), idFile()));
    }

    private String idFile() {
        return flatLayout ? "uid.dat" : "data/paper/metadata.dat";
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
        if (!flatLayout) migrateFlatFolder(name);
        DiskWorld world = new DiskWorld(name, dimension(name), idFile());
        // Paper refuses a world whose stored ID belongs to another loaded world
        if (getWorlds().stream().anyMatch(other -> other.getUID().equals(world.getUID()))) return null;
        addWorld(world);
        terrain.getOrDefault(name, w -> {}).accept(world);
        return world;
    }

    /** Like Paper: only folders with a level.dat are migrated, and then the whole folder is deleted. */
    private void migrateFlatFolder(String name) {
        Path flat = container.resolve(name);
        if (!Files.exists(flat.resolve("level.dat"))) return;
        try {
            for (String part : List.of("region", "entities", "poi")) {
                if (Files.isDirectory(flat.resolve(part))) {
                    FileUtil.copyDirectory(flat.resolve(part), dimension(name).resolve(part));
                }
            }
            FileUtil.deleteDirectory(flat);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public boolean unloadWorld(World world, boolean save) {
        if (!world.getPlayers().isEmpty()) return false;
        if (save) world.save();
        return removeWorld((WorldMock) world);
    }

    public static class DiskWorld extends WorldMock {
        private final Path folder;
        private final Path idFile;
        private final UUID id;

        DiskWorld(String name, Path folder, String idFileName) {
            super(new WorldCreator(name));
            this.folder = folder;
            this.idFile = folder.resolve(idFileName);
            try {
                Files.createDirectories(folder);
                this.id = Files.exists(idFile) ? UUID.fromString(Files.readString(idFile)) : UUID.randomUUID();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override public UUID getUID() { return id == null ? super.getUID() : id; }
        @Override public File getWorldFolder() { return folder.toFile(); }
        @Override public void setSpawnFlags(boolean monsters, boolean animals) {}

        @Override
        public void save() {
            Path region = folder.resolve("region/r.0.0.mca");
            try {
                Files.createDirectories(region.getParent());
                if (!Files.exists(region)) Files.writeString(region, "empty");
                Files.createDirectories(idFile.getParent());
                Files.writeString(idFile, id.toString());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
