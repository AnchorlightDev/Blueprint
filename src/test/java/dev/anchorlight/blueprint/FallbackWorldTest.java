package dev.anchorlight.blueprint;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.*;

/** The fallback world is a Blueprint world here, not the server's main world. */
class FallbackWorldTest extends PluginTestBase {

    @Override
    protected YamlConfiguration config() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("worlds.fallback-world", "lobby");
        return config;
    }

    @Test
    void closedWorldsAreStillFoundOnDisk() throws IOException {
        create("lobby");
        create("castle");
        build("castle", "towers");
        run("close castle", "closed.");
        assertEquals("lobby", admin.getWorld().getName());

        snapshot("castle");
        run("delete castle confirm", "deleted.");
        assertFalse(Files.exists(server.dimension("castle")));
    }

    @Test
    void closingTheFallbackWorldMovesPlayersToTheMainWorld() {
        create("lobby");
        run("close lobby", "closed.");
        assertEquals("world", admin.getWorld().getName());
    }
}
