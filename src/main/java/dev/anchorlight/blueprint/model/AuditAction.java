package dev.anchorlight.blueprint.model;

/**
 * The actions recorded in {@code plugins/Blueprint/audit.yml}.
 */
public enum AuditAction {
    CREATE_WORLD,
    IMPORT_WORLD,
    OPEN_WORLD,
    CLOSE_WORLD,
    LOCK_WORLD,
    UNLOCK_WORLD,
    CLONE_WORLD,
    RENAME_WORLD,
    CREATE_SNAPSHOT,
    RESTORE_SNAPSHOT,
    DELETE_SNAPSHOT,
    DELETE_WORLD
}
