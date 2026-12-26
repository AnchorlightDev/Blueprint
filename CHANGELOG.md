# Changelog

## 0.2.2 - 2026-12-26

### Fixed
- Importing an empty world no longer freezes the server for several seconds. Blueprint now spends about half a second at most looking for a safe spawn, then uses the glass platform.

## 0.2.1 - 2026-12-26

### Fixed
- Importing a world without its spawn data no longer leaves players falling through empty space, or stuck inside the ground. The spawn is moved onto the build, or onto a small glass platform if no ground is found. Spawns that are already safe are not changed.

## 0.2.0 - 2026-12-26

**Back up your server before upgrading.** This version supports Paper 26.3 only, which needs Java 25.

### Changed
- `/bp delete`, `/bp rename`, `/bp import` and `/bp snapshot` are now op only by default. To let other players use them, grant the matching `blueprint.command.<name>` permission.
- World names that are not plain folder names are always rejected, even with a custom name rule.

### Added
- Players who fall below a Blueprint world are returned to its spawn. Turn this off with `worlds.void-teleport.enabled`.
- Blueprint checks for updates, and `/bp version` shows more detail.

### Fixed
- Upgrading from older Paper versions no longer loses Blueprint's world list and snapshots.
- Cloned worlds load alongside the original. Existing clones that would not load are repaired when opened.
- Importing a folder without `level.dat` no longer creates a blank world, and a failed import can be retried.
- A failed clone, rename or snapshot restore no longer leaves a world half changed.
- Snapshots taken in the same second are kept separate.
- Locked worlds also protect item frames, signs, boats, minecarts, end crystals, flower pots and lecterns.
- One broken world no longer stops the others from loading at startup.
- Tab completion only suggests what matches your input and what you have permission to use.

### Known limits
- Closing a locked world and opening it again removes the lock.
- Players can still use chests, levers and doors in locked worlds.
