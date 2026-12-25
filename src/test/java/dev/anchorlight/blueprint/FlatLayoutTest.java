package dev.anchorlight.blueprint;

import dev.anchorlight.blueprint.model.WorldStatus;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** The main commands on Paper versions that keep a world, its record and its snapshots in one folder. */
class FlatLayoutTest extends PluginTestBase {

    @Override
    protected boolean flatLayout() {
        return true;
    }

    @Test
    void closeAndOpenKeepTheBuild() throws IOException {
        create("castle");
        build("castle", "walls");
        run("close castle", "closed.");
        run("open castle", "is now open");
        assertEquals("walls", built("castle"));
    }

    @Test
    void renameKeepsTheBuildTheRecordAndTheSnapshots() throws IOException {
        create("castle");
        build("castle", "walls");
        String snap = snapshot("castle");
        build("castle", "walls and tower");

        run("rename castle fort", "renamed");
        waitUntil(() -> server.getWorld("fort") != null);

        assertNull(storage.getWorld("castle"));
        assertFalse(Files.exists(container.resolve("castle")));
        assertEquals("walls and tower", built("fort"));
        run("snapshot restore fort " + snap, "restored successfully");
        assertEquals("walls", built("fort"));
        assertNotNull(storage.getWorld("fort"));
    }

    @Test
    void cloneIsASeparateWorld() throws IOException {
        create("castle");
        build("castle", "walls");
        snapshot("castle");

        run("clone castle fort", "Clone complete");

        assertEquals("walls", built("fort"));
        assertEquals(2, storage.listAllWorlds().size());
        assertTrue(storage.listSnapshots("fort").isEmpty());
        assertNotEquals(server.getWorld("castle").getUID(), server.getWorld("fort").getUID());
    }

    @Test
    void importLoadsTheFolderInPlace() throws IOException {
        Path region = container.resolve("fort/region");
        Files.createDirectories(region);
        Files.writeString(region.resolve("r.0.0.mca"), "fort");

        run("import fort", "imported and loaded");

        assertEquals(WorldStatus.OPEN, status("fort"));
        assertEquals("fort", built("fort"));
    }
}
