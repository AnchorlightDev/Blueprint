# Blueprint

**Every build gets its own world, and every world gets an undo button.**

Blueprint is a plugin for [Paper](https://papermc.io/) Minecraft servers used for building. Create a clean world, copy it, protect it, or roll it back, each with one command and no server restart.

## What you get

- **A new world in one command.** Each starts empty, with a small glass platform to stand on, permanent daytime and no mobs.
- **Snapshots.** Save a copy of a world before a risky change and restore it later. Blueprint also backs up the world before each restore, so you can undo that too.
- **Locks.** Protect a finished build from changes while people look around.
- **Clones.** Copy a world to try a different version.
- **A history.** Blueprint records what was done to each world, and usually who did it.

> **Use it on a build server, not a survival server.** Blueprint turns off all portals across the whole server, including in your main world.

## Requirements

- Paper 26.3 (the only version Blueprint is tested on)
- Java 25 or newer

## Install

**Back up your server first.** You will be moving your main world.

1. Stop the server.
2. In `bukkit.yml`, add `world-container` under `settings`:

   ```yaml
   settings:
     world-container: blueprint
   ```

3. Create a folder called `blueprint/` next to your server jar. Move your `world/` folder into it, along with `world_nether/` and `world_the_end/` if you have them.
4. Put `Blueprint-0.2.1.jar` in `plugins/`.
5. Start the server. If the console says `SETUP REQUIRED`, check steps 2 and 3.

## Try it

```text
/bp create castle             make a world and go to it
/bp snapshot create castle    save a copy
/bp snapshot list castle      find the snapshot's ID
/bp snapshot restore castle <id>
```

Snapshots, restores, clones and renames briefly unload the world, so anyone inside is moved to the main world. Use `/bp tp castle` to go back.

## Commands

`/bp` is short for `/blueprint`.

| Command | What it does | Who can use it by default |
|---------|--------------|---------------------------|
| `/bp help` | List the commands you can use | Everyone |
| `/bp version` | Show the version and any update | Everyone |
| `/bp create <world>` | Create an empty world | Everyone |
| `/bp list [page]` | List worlds | Everyone |
| `/bp tp <world>` | Go to a world | Everyone |
| `/bp hub` | Go to the hub world | Everyone |
| `/bp open <world>` | Load a closed world | Everyone |
| `/bp close <world>` | Save and unload a world | Everyone |
| `/bp lock <world>` | Stop players changing a world | Everyone |
| `/bp unlock <world>` | Allow changes again | Everyone |
| `/bp clone <source> <target>` | Copy a world | Everyone |
| `/bp import <world>` | Add a world folder you already have | Ops |
| `/bp rename <world> <new-name>` | Rename a world | Ops |
| `/bp snapshot create [world]` | Save a snapshot | Ops |
| `/bp snapshot list [world]` | List snapshots | Ops |
| `/bp snapshot restore <world> <id>` | Go back to a snapshot | Ops |
| `/bp snapshot delete <world> <id>` | Delete a snapshot | Ops |
| `/bp delete <world> confirm` | Delete a world **and its snapshots** | Ops |

World names use 3 to 32 lowercase letters, numbers, hyphens or underscores.

### Import a world

1. Copy the world into `blueprint/<name>/`. It needs a `region/` folder. Include `entities/` and `poi/` if you have them, and `level.dat` (or the `data/` folder of a Paper 26 world) to keep its spawn point. If the spawn is missing or unsafe, Blueprint moves it onto the build.
2. Run `/bp import <name>`.

Areas that were never explored stay empty, because Blueprint does not generate new land.

### What a lock does

Players cannot place or break blocks, or change signs, item frames, armour stands, flower pots and similar things. They **can** still use chests, buttons, levers and doors. Ops can edit locked worlds.

Closing a locked world removes its lock, so run `/bp lock` again after opening it.

## Permissions

A permission controls who can use a command. Give `blueprint.admin` to staff for full access.

Each command also has its own permission, `blueprint.command.<name>`. The one for `/bp tp` is `blueprint.command.teleport`, and `blueprint.command.snapshot` covers all four snapshot commands. `blueprint.bypass.lock` lets a player edit locked worlds.

**Anyone can create, close, unlock and clone worlds by default.** If your server is public, turn those off with a permissions plugin such as LuckPerms.

## Settings

Edit `plugins/Blueprint/config.yml`, then restart the server. The most useful settings are:

| Setting | Default | What it does |
|---------|---------|--------------|
| `worlds.fallback-world` | `world` | Where players go when their world closes |
| `worlds.hub-world` | `world` | Where `/bp hub` goes |
| `worlds.close-on-restart` | `false` | Keep all worlds closed after a restart |
| `worlds.void-teleport.enabled` | `true` | Return players who fall out of a build world to its spawn |
| `snapshots.auto-backup-before-restore` | `true` | Back up a world before restoring it |
| `snapshots.max-per-world` | `25` | Oldest snapshots are deleted past this number (`0` = no limit) |
| `safety.require-delete-confirmation` | `true` | Ask for `confirm` when deleting a world |

The file explains the rest.

## Where your files are

Paper 26 keeps every world's files inside the main world's folder:

| What | Where |
|------|-------|
| A build | `blueprint/world/dimensions/minecraft/<name>/` |
| Its snapshots | `snapshots/` inside that folder |
| Blueprint's record of it | `blueprint/<name>/blueprint.yml` |
| The history | `plugins/Blueprint/audit.yml` |

If your main world is not called `world`, use its name instead. Each snapshot is a full copy, so large worlds use a lot of disk space.

## Updating from an older version

**Back up the whole server first.** When Paper 26 opens a world from an older Paper version, it moves the files to the new place. Blueprint keeps your world list and snapshots when that happens. See the [changelog](CHANGELOG.md) for what changed.

## More help

- [Full documentation](https://anchorlight.dev/docs/products/blueprint)
- [Troubleshooting](https://anchorlight.dev/docs/products/blueprint/troubleshooting)
- [Report a problem](https://github.com/AnchorlightDev/Blueprint/issues)

## Build it yourself

You need Java 25 and Maven.

```bash
mvn package
```

This runs the tests and creates `target/Blueprint-0.2.1.jar`. [TESTING.md](TESTING.md) has a checklist for testing on a real server.
