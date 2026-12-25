package dev.anchorlight.blueprint.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class BlueprintConfigTest {

    private static BlueprintConfig withNameRule(String regex) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("safety.allowed-world-name-regex", regex);
        return new BlueprintConfig(yaml);
    }

    /** World names become folder names, so even a loose rule must not let one point elsewhere. */
    @ParameterizedTest
    @ValueSource(strings = {"..", ".", "../world", "a/b", "a\\b", "..\\world", ".hidden"})
    void looseNameRuleStillRejectsPaths(String name) {
        assertFalse(withNameRule(".*").isValidWorldName(name));
    }

    @Test
    void customNameRuleIsUsed() {
        assertTrue(withNameRule("^[A-Z.]+$").isValidWorldName("CASTLE.V"));
        assertFalse(withNameRule("^[A-Z.]+$").isValidWorldName("castle"));
    }

    @Test
    void defaultNameRule() {
        BlueprintConfig config = new BlueprintConfig(new YamlConfiguration());
        assertTrue(config.isValidWorldName("castle_2-b"));
        assertFalse(config.isValidWorldName("ab"));
        assertFalse(config.isValidWorldName("Castle"));
    }
}
