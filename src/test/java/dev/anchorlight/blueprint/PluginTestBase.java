package dev.anchorlight.blueprint;

import dev.anchorlight.blueprint.database.BlueprintStorage;
import dev.anchorlight.blueprint.model.WorldStatus;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.fail;

/** Starts the whole plugin on a {@link DiskServer} for each test. */
public abstract class PluginTestBase {

    @TempDir protected Path container;
    protected DiskServer server;
    protected BlueprintPlugin plugin;
    protected BlueprintStorage storage;
    protected PlayerMock admin;

    @BeforeEach
    void startServer() {
        server = MockBukkit.mock(new DiskServer(container, flatLayout()));
        server.addMainWorld();
        prepare();
        TestBlueprintPlugin.testConfig = config();
        plugin = MockBukkit.loadWith(TestBlueprintPlugin.class, getClass().getResourceAsStream("/plugin.yml"));
        storage = plugin.getStorage();
        admin = server.addPlayer();
        admin.setOp(true);
    }

    @AfterEach
    void stopServer() {
        MockBukkit.unmock();
    }

    /** Whether to imitate the world folders of Paper versions before 26. */
    protected boolean flatLayout() {
        return false;
    }

    /** Runs before the plugin is enabled. */
    protected void prepare() {}

    protected YamlConfiguration config() {
        return new YamlConfiguration();
    }

    /** Runs a command and returns everything the player was told, once {@code reply} appears. */
    protected String run(PlayerMock player, String command, String reply) {
        drain(player);
        player.performCommand("bp " + command);
        StringBuilder seen = new StringBuilder();
        long deadline = System.nanoTime() + 4_000_000_000L;
        while (System.nanoTime() < deadline) {
            seen.append(drain(player));
            if (seen.toString().contains(reply)) return seen.toString();
            tick();
        }
        return fail("Expected '" + reply + "' from /bp " + command + " but got: " + seen);
    }

    protected String run(String command, String reply) {
        return run(admin, command, reply);
    }

    protected void waitUntil(BooleanSupplier condition) {
        long deadline = System.nanoTime() + 4_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) fail("Timed out");
            tick();
        }
    }

    protected void tick() {
        server.getScheduler().performOneTick();
        try {
            Thread.sleep(2);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    protected static String drain(PlayerMock player) {
        StringBuilder text = new StringBuilder();
        for (Component c = player.nextComponentMessage(); c != null; c = player.nextComponentMessage()) {
            text.append(PlainTextComponentSerializer.plainText().serialize(c)).append('\n');
        }
        return text.toString();
    }

    protected void create(String name) {
        run("create " + name, "created successfully");
    }

    /** Stands in for a build: the content of the world's only region file. */
    protected void build(String world, String content) throws IOException {
        Path region = server.dimension(world).resolve("region/r.0.0.mca");
        Files.createDirectories(region.getParent());
        Files.writeString(region, content);
    }

    protected String built(String world) throws IOException {
        return Files.readString(server.dimension(world).resolve("region/r.0.0.mca"));
    }

    protected WorldStatus status(String world) {
        return storage.getWorld(world).getStatus();
    }

    protected String snapshot(String world) {
        run("snapshot create " + world, "created.");
        return storage.listSnapshots(world).get(0).getSnapshotId();
    }
}
