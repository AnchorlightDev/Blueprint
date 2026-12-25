# Blueprint

A world management plugin for [Paper](https://papermc.io/) build servers. Create, import, clone, snapshot, lock, rename, and delete build worlds with simple commands.

## Requirements

- Java 25+
- Paper 26.3 (the only version Blueprint is tested on)

## Setup

Blueprint keeps all worlds in a `blueprint/` folder. Add this to `bukkit.yml` before first use:

```yaml
settings:
  world-container: blueprint
```

Then stop the server, move your existing `world/` folder (and `world_nether/` and `world_the_end/`, if you have them) into a new `blueprint/` folder, drop `Blueprint-0.2.0.jar` into `plugins/`, and start it again.

### Where worlds are stored

Paper 26 keeps world files inside the main world's folder:

- Builds: `blueprint/world/dimensions/minecraft/<name>/`
- Blueprint's record of each world: `blueprint/<name>/blueprint.yml`

### Upgrading

**Back up the whole server first.** When Paper 26 loads a world from an older Paper version, it moves the files to the new location. Blueprint keeps your world list and snapshots when this happens. See [CHANGELOG.md](CHANGELOG.md) for what changed.

## Commands

All commands work with `/bp` too.

| Command | Description |
|---------|-------------|
| `/bp create <world>` | Create a new world |
| `/bp import <world>` | Import an existing world |
| `/bp list [page]` | List worlds |
| `/bp tp <world>` | Teleport to a world |
| `/bp hub` | Return to the hub world |
| `/bp open <world>` | Load a world |
| `/bp close <world>` | Unload a world |
| `/bp lock <world>` | Lock a world (no edits) |
| `/bp unlock <world>` | Unlock a world |
| `/bp clone <source> <target>` | Clone a world |
| `/bp rename <world> <new-name>` | Rename a world |
| `/bp snapshot create <world>` | Snapshot a world |
| `/bp snapshot list <world>` | List snapshots |
| `/bp snapshot restore <world> <id>` | Restore a snapshot |
| `/bp snapshot delete <world> <id>` | Delete a snapshot |
| `/bp delete <world> confirm` | Delete a world |

**Importing:** copy a world folder into `blueprint/<name>/`, then run `/bp import <name>`. The folder needs at least `region/`; include `entities/` and `poi/` if you have them.

## Permissions

Give `blueprint.admin` for full access. Each command also has its own node (`blueprint.command.<name>`); most are enabled for everyone. These are op only by default:

- `blueprint.command.delete`
- `blueprint.command.rename`
- `blueprint.command.import`
- `blueprint.command.snapshot` (create, list, restore and delete)
- `blueprint.bypass.lock`

## Configuration

Edit `plugins/Blueprint/config.yml`:

```yaml
worlds:
  container-directory: "blueprint"   # must match world-container in bukkit.yml
  fallback-world: "world"            # where players go when a world unloads
  hub-world: "world"                 # where /bp hub sends players
  auto-open-created-worlds: true
  auto-open-clones: true
  void-teleport:
    enabled: true                    # return players who fall out of a build world to its spawn

snapshots:
  enabled: true
  auto-backup-before-restore: true   # safety snapshot before each restore
  max-per-world: 25                  # 0 = unlimited

safety:
  require-delete-confirmation: true
```

Snapshots are stored inside each world at `blueprint/world/dimensions/minecraft/<world>/snapshots/<id>/`.
