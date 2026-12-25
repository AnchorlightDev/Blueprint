package dev.anchorlight.blueprint.command;

import dev.anchorlight.blueprint.PluginTestBase;
import dev.anchorlight.blueprint.model.WorldMetadata;
import dev.anchorlight.blueprint.model.WorldStatus;
import org.bukkit.Material;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class WorldCommandsTest extends PluginTestBase {

    // ── create ────────────────────────────────────────────────────────────

    @Test
    void createLoadsTheWorldAndMovesThePlayerThere() {
        create("castle");
        assertEquals(WorldStatus.OPEN, status("castle"));
        assertEquals("castle", admin.getWorld().getName());
        assertEquals(Material.GLASS, server.getWorld("castle").getBlockAt(0, 64, 0).getType());
    }

    @Test
    void createRejectsBadAndTakenNames() {
        create("castle");
        run("create castle", "already exists");
        run("create ab", "Invalid world name");
        run("create", "Usage");
    }

    @ParameterizedTest
    @ValueSource(strings = {"overworld", "the_nether", "the_end", "world", "world_nether"})
    void createRejectsTheServersOwnWorldNames(String name) {
        run("create " + name, "reserved");
        assertNull(storage.getWorld(name));
    }

    @Test
    void failedCreateLeavesNoRecordBehind() {
        server.brokenWorlds.add("castle");
        run("create castle", "could not be loaded");
        assertNull(storage.getWorld("castle"));
        server.brokenWorlds.clear();
        create("castle");
    }

    // ── delete ────────────────────────────────────────────────────────────

    @Test
    void deleteNeedsConfirmationThenRemovesEverything() {
        create("castle");
        run("delete castle", "to confirm");
        assertNotNull(storage.getWorld("castle"));

        run("delete castle confirm", "deleted.");
        assertNull(storage.getWorld("castle"));
        assertFalse(Files.exists(server.dimension("castle")));
        assertEquals("world", admin.getWorld().getName());
        run("delete castle confirm", "not found");
    }

    /** Records like this were left behind by /bp create overworld before names were reserved. */
    @Test
    void deletingARecordForTheMainWorldKeepsItsFiles() throws IOException {
        build("overworld", "the whole server");
        record("overworld", WorldStatus.OPEN);

        run("delete overworld confirm", "deleted.");

        assertNull(storage.getWorld("overworld"));
        assertEquals("the whole server", built("overworld"));
    }

    @Test
    void failedUnloadIsReportedWithoutWaitingForTheTimeout() {
        create("castle");
        // A player who cannot be moved out keeps the world loaded
        PlayerMock stuck = new PlayerMock(server, "stuck") {
            @Override
            public boolean teleport(org.bukkit.Location to, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause) {
                return !to.getWorld().getName().equals("world") && super.teleport(to, cause);
            }
        };
        server.addPlayer(stuck);
        stuck.setLocation(server.getWorld("castle").getSpawnLocation());

        run("delete castle confirm", "Failed to unload"); // run() gives up long before 30s
        assertTrue(Files.exists(server.dimension("castle")));
    }

    // ── open / close / lock / unlock ──────────────────────────────────────

    @Test
    void closeAndOpen() {
        create("castle");
        run("close castle", "closed.");
        assertEquals(WorldStatus.CLOSED, status("castle"));
        assertNull(server.getWorld("castle"));
        run("close castle", "already closed");
        run("tp castle", "is closed");
        run("open castle", "is now open");
        assertNotNull(server.getWorld("castle"));
        run("open castle", "already open");
        run("open missing", "not found");
    }

    @Test
    void lockAndUnlock() {
        create("castle");
        run("lock castle", "locked");
        assertEquals(WorldStatus.LOCKED, status("castle"));
        run("lock castle", "already locked");
        run("unlock castle", "unlocked");
        assertEquals(WorldStatus.OPEN, status("castle"));
        run("unlock castle", "is not locked");
    }

    @Test
    void openDoesNotClearALock() {
        create("castle");
        run("lock castle", "locked");
        run("open castle", "already open and locked");
        assertEquals(WorldStatus.LOCKED, status("castle"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"tp castle", "open castle", "close castle", "lock castle", "unlock castle"})
    void commandsWaitForARunningOperation(String command) {
        create("castle");
        plugin.getOpLocks().tryLock("castle");
        run(command, "busy");
    }

    // ── tp / hub / list / help / version ──────────────────────────────────

    @Test
    void tpAndHub() {
        create("castle");
        run("hub", "Teleported to the hub");
        assertEquals("world", admin.getWorld().getName());
        run("tp castle", "Teleported to");
        assertEquals("castle", admin.getWorld().getName());
        run("tp missing", "not found");
    }

    @Test
    void tpReloadsAnOpenWorldThatIsNotLoaded() {
        create("castle");
        run("hub", "Teleported");
        server.unloadWorld(server.getWorld("castle"), true);
        run("tp castle", "Teleported to");
        assertEquals("castle", admin.getWorld().getName());
    }

    @Test
    void listShowsWorldsAndSurvivesOddPages() {
        run("list", "No worlds found");
        create("castle");
        assertTrue(run("list", "castle").contains("OPEN"));
        run("list 2", "No worlds found on page 2");
        run("list 2147483647", "No worlds found on page 2147483647");
        run("list 429496731", "No worlds found on page"); // (page - 1) * 10 used to overflow
        run("list abc", "Invalid page number");
    }

    @Test
    void helpVersionAndUnknownCommands() {
        assertTrue(run("help", "Available commands").contains("Available commands"));
        run("version", "Blueprint v");
        run("nonsense", "Unknown sub-command");
    }

    @Test
    void everyCommandChecksItsPermission() {
        create("castle");
        PlayerMock guest = server.addPlayer();
        guest.addAttachment(plugin, "blueprint.command.help", true); // needed to use /bp at all
        for (SubCommandCase c : List.of(
                new SubCommandCase("create", "create fort"), new SubCommandCase("import", "import fort"),
                new SubCommandCase("list", "list"), new SubCommandCase("teleport", "tp castle"),
                new SubCommandCase("hub", "hub"), new SubCommandCase("open", "open castle"),
                new SubCommandCase("close", "close castle"), new SubCommandCase("lock", "lock castle"),
                new SubCommandCase("unlock", "unlock castle"), new SubCommandCase("clone", "clone castle fort"),
                new SubCommandCase("snapshot", "snapshot create castle"), new SubCommandCase("version", "version"),
                new SubCommandCase("rename", "rename castle fort"), new SubCommandCase("delete", "delete castle confirm"))) {
            guest.addAttachment(plugin, "blueprint.command." + c.node, false);
            run(guest, c.command, "don't have permission");
        }
        assertEquals(WorldStatus.OPEN, status("castle"));
    }

    @Test
    void riskyCommandsAreOpOnlyByDefault() {
        Set<String> opOnly = plugin.getDescription().getPermissions().stream()
                .filter(p -> p.getDefault() != PermissionDefault.TRUE)
                .peek(p -> assertEquals(PermissionDefault.OP, p.getDefault(), p.getName()))
                .map(Permission::getName)
                .collect(Collectors.toSet());
        assertEquals(Set.of("blueprint.admin", "blueprint.bypass.lock", "blueprint.command.delete",
                "blueprint.command.rename", "blueprint.command.import", "blueprint.command.snapshot"), opOnly);
    }

    private record SubCommandCase(String node, String command) {}

    @Test
    void tabCompletionOffersCommandsAndWorlds() {
        create("castle");
        assertEquals(List.of("lock"), server.getCommandTabComplete(admin, "bp loc"));
        create("fort");
        assertEquals(List.of("castle", "fort"), server.getCommandTabComplete(admin, "bp tp "));
        assertEquals(List.of("fort"), server.getCommandTabComplete(admin, "bp tp fo"));
    }

    @Test
    void tabCompletionDoesNotRevealWhatACommandWouldRefuse() {
        create("castle");
        snapshot("castle");
        PlayerMock guest = server.addPlayer();
        guest.addAttachment(plugin, "blueprint.command.help", true);
        guest.addAttachment(plugin, "blueprint.command.snapshot", false);
        assertEquals(List.of(), server.getCommandTabComplete(guest, "bp snapshot restore castle "));
    }

    // ── import ────────────────────────────────────────────────────────────

    private void upload(String folder, String content, boolean withLevelDat) throws IOException {
        Path region = container.resolve(folder).resolve("region");
        Files.createDirectories(region);
        Files.writeString(region.resolve("r.0.0.mca"), content);
        if (withLevelDat) Files.writeString(container.resolve(folder).resolve("level.dat"), "level");
    }

    /** Blueprint tells users to copy region/, entities/ and poi/, which Paper will not migrate itself. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void importKeepsTheBuildWithOrWithoutLevelDat(boolean withLevelDat) throws IOException {
        upload("fort", "fort", withLevelDat);

        run("import fort", "imported and loaded");

        assertEquals(WorldStatus.OPEN, status("fort"));
        assertEquals("fort", built("fort"));
        run("import fort", "already registered");
        run("import missing", "No world data found");
    }

    @Test
    void importOfAHandCopiedBlueprintWorldLeavesTheOriginalAlone() throws IOException {
        create("castle");
        String snap = snapshot("castle");
        upload("fort", "copy", false);
        Files.copy(container.resolve("castle/blueprint.yml"), container.resolve("fort/blueprint.yml"));
        assertEquals(1, storage.listAllWorlds().size(), "the copy must not show up as a second castle");

        run("import fort", "imported and loaded");

        assertEquals("copy", built("fort"));
        assertTrue(storage.listSnapshots("fort").isEmpty());
        assertNotNull(storage.getSnapshot("castle", snap));
    }

    @Test
    void failedImportCanBeRetried() throws IOException {
        upload("fort", "fort", false);
        server.brokenWorlds.add("fort");
        run("import fort", "could not be loaded");
        assertNull(storage.getWorld("fort"));

        server.brokenWorlds.clear();
        run("import fort", "imported and loaded");
        assertEquals("fort", built("fort"));
    }

    @Test
    void importNeverOverwritesAnotherWorldsFiles() throws IOException {
        build("fort", "already here");
        upload("fort", "upload", false);
        run("import fort", "already exists on disk");
        assertEquals("already here", built("fort"));
    }

    @Test
    void importRejectsTheMainWorld() throws IOException {
        Files.createDirectories(container.resolve("world/region"));
        Files.writeString(container.resolve("world/region/r.0.0.mca"), "main");
        run("import world", "reserved");
        assertNull(storage.getWorld("world"));
    }

    // ── rename ────────────────────────────────────────────────────────────

    @Test
    void renameKeepsTheBuildTheLockAndTheSnapshots() throws IOException {
        create("castle");
        build("castle", "towers");
        String snap = snapshot("castle");
        run("lock castle", "locked");

        run("rename castle fort", "renamed to");

        assertNull(storage.getWorld("castle"));
        assertEquals(WorldStatus.LOCKED, status("fort"));
        assertEquals("towers", built("fort"));
        assertNotNull(storage.getSnapshot("fort", snap));
        waitUntil(() -> server.getWorld("fort") != null);
    }

    @Test
    void renameRejectsBadTargets() throws IOException {
        create("castle");
        create("fort");
        Files.createDirectories(container.resolve("uploaded"));
        run("rename castle fort", "already exists");
        run("rename castle uploaded", "already exists on disk");
        run("rename castle the_end", "reserved");
        run("rename castle castle", "must be different");
        run("rename missing other", "not found");
        plugin.getOpLocks().tryLock("target");
        run("rename castle target", "busy");
        assertFalse(plugin.getOpLocks().isLocked("castle"));
    }

    @Test
    void renameWorksForAWorldThatWasNeverOpened() {
        record("castle", WorldStatus.CLOSED);
        run("rename castle fort", "renamed to");
        assertNotNull(storage.getWorld("fort"));
        assertNull(storage.getWorld("castle"));
    }

    private void record(String name, WorldStatus status) {
        storage.saveWorld(new WorldMetadata(name, name, null, status, Instant.now(), Instant.now(), null, null));
    }
}
