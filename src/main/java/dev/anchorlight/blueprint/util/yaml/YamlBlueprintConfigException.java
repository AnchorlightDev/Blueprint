package dev.anchorlight.blueprint.util.yaml;

import dev.anchorlight.blueprint.database.StorageException;

/**
 * Runtime exception for Blueprint YAML configuration errors.
 * Extends {@link StorageException} so callers that handle storage failures also handle these.
 */
public class YamlBlueprintConfigException extends StorageException {
    public YamlBlueprintConfigException(String message) {
        super(message);
    }

    public YamlBlueprintConfigException(String message, Throwable cause) {
        super(message, cause);
    }
}
