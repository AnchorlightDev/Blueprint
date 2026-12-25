package dev.anchorlight.blueprint;

import org.bukkit.configuration.file.FileConfiguration;
import org.jetbrains.annotations.NotNull;

/** The real plugin with a config supplied by the test, minus the GitHub request it makes on startup. */
public class TestBlueprintPlugin extends BlueprintPlugin {

    static FileConfiguration testConfig;

    @Override
    public @NotNull FileConfiguration getConfig() {
        return testConfig;
    }

    @Override
    void checkForUpdates() {}
}
