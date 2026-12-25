package dev.anchorlight.blueprint;

import dev.anchorlight.blueprint.database.YamlBlueprintStorage;
import dev.anchorlight.blueprint.model.SnapshotMetadata;
import dev.anchorlight.blueprint.model.WorldMetadata;
import dev.anchorlight.blueprint.model.WorldStatus;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** Starts the plugin with worlds left over from a previous session, one of which is broken. */
class RestartTest extends PluginTestBase {

    @Override
    protected void prepare() {
        YamlBlueprintStorage previous = new YamlBlueprintStorage(container.toFile(), Logger.getAnonymousLogger());
        // "old" was last used on Paper 1.21, which kept everything in the flat folder
        try {
            Files.createDirectories(container.resolve("old/region"));
            Files.writeString(container.resolve("old/region/r.0.0.mca"), "old build");
            Files.writeString(container.resolve("old/level.dat"), "level");
            Files.createDirectories(container.resolve("old/snapshots/snap-1/region"));
            Files.writeString(container.resolve("old/snapshots/snap-1/region/r.0.0.mca"), "older build");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        long age = 0;
        for (String name : new String[]{"castle", "overworld", "fort", "shut", "old"}) {
            Instant created = Instant.now().minusSeconds(age++);
            previous.saveWorld(new WorldMetadata(name, name, null,
                    name.equals("shut") ? WorldStatus.CLOSED : WorldStatus.OPEN, created, created, null, null));
        }
        previous.saveSnapshot(new SnapshotMetadata("snap-1", "old", null, Instant.now(), null));
    }

    @Test
    void upgradingFromFlatFoldersKeepsTheRecordAndTheSnapshots() throws IOException {
        assertEquals("old build", built("old"));
        assertNotNull(storage.getSnapshot("old", "snap-1"));
        run("snapshot restore old snap-1", "restored successfully");
        assertEquals("older build", built("old"));
    }

    /** An earlier attempt to open the world moved its snapshots, then failed; another was taken since. */
    @Test
    void retryingAnInterruptedUpgradeKeepsEverySnapshot() throws IOException {
        Files.createDirectories(server.dimension("shut").resolve("snapshots/snap-1"));
        Files.createDirectories(container.resolve("shut/snapshots/snap-2"));
        Files.writeString(container.resolve("shut/level.dat"), "level");

        run("open shut", "is now open");

        assertTrue(Files.exists(server.dimension("shut").resolve("snapshots/snap-1")));
        assertTrue(Files.exists(server.dimension("shut").resolve("snapshots/snap-2")));
    }

    @Test
    void oneBrokenWorldDoesNotStopTheOthersOrThePlugin() {
        assertTrue(plugin.isEnabled());
        assertNotNull(server.getWorld("castle"));
        assertNotNull(server.getWorld("fort"));
        assertNull(server.getWorld("shut"));
    }
}
