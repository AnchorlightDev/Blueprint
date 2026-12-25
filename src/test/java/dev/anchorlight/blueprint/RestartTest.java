package dev.anchorlight.blueprint;

import dev.anchorlight.blueprint.database.YamlBlueprintStorage;
import dev.anchorlight.blueprint.model.WorldMetadata;
import dev.anchorlight.blueprint.model.WorldStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** Starts the plugin with worlds left over from a previous session, one of which is broken. */
class RestartTest extends PluginTestBase {

    @Override
    protected void prepare() {
        YamlBlueprintStorage previous = new YamlBlueprintStorage(container.toFile(), Logger.getAnonymousLogger());
        long age = 0;
        for (String name : new String[]{"castle", "overworld", "fort", "shut"}) {
            Instant created = Instant.now().minusSeconds(age++);
            previous.saveWorld(new WorldMetadata(name, name, null,
                    name.equals("shut") ? WorldStatus.CLOSED : WorldStatus.OPEN, created, created, null, null));
        }
    }

    @Test
    void oneBrokenWorldDoesNotStopTheOthersOrThePlugin() {
        assertTrue(plugin.isEnabled());
        assertNotNull(server.getWorld("castle"));
        assertNotNull(server.getWorld("fort"));
        assertNull(server.getWorld("shut"));
    }
}
