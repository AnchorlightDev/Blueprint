package dev.anchorlight.blueprint.model;

/**
 * Lifecycle status of a Blueprint-managed world.
 */
public enum WorldStatus {
    /** World is loaded and editable. */
    OPEN,
    /** World is unloaded; no players can enter. */
    CLOSED,
    /** World is loaded but protected against modifications. */
    LOCKED,
    /** Reserved for later use: nothing sets this status yet. */
    ARCHIVED;

    /** Whether a world with this status should be loaded on the server. */
    public boolean isLoaded() {
        return this == OPEN || this == LOCKED;
    }
}
