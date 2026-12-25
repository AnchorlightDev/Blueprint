package dev.anchorlight.blueprint.listener;

import dev.anchorlight.blueprint.PluginTestBase;
import io.papermc.paper.event.player.PlayerFlowerPotManipulateEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Lectern;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.boat.OakBoat;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTakeLecternBookEvent;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ListenersTest extends PluginTestBase {

    private World castle;
    private PlayerMock guest;

    @BeforeEach
    void createWorld() {
        create("castle");
        castle = server.getWorld("castle");
        guest = server.addPlayer();
        guest.setLocation(castle.getSpawnLocation());
    }

    private static HangingBreakByEntityEvent hangingBreak(ItemFrame frame, Entity remover) {
        return new HangingBreakByEntityEvent(frame, remover, DamageSource.builder(DamageType.GENERIC).build());
    }

    private <E extends Event & Cancellable> boolean allowed(E event) {
        server.getPluginManager().callEvent(event);
        return !event.isCancelled();
    }

    // ── locked worlds ─────────────────────────────────────────────────────

    @Test
    void lockStopsGuestsButNotBypassers() {
        Block block = castle.getBlockAt(0, 64, 0);
        assertTrue(allowed(new BlockBreakEvent(block, guest)));
        run("lock castle", "locked");
        assertFalse(allowed(new BlockBreakEvent(block, guest)));
        assertTrue(allowed(new BlockBreakEvent(block, admin)));
    }

    @Test
    void lockCoversEditsOtherThanBreakingAndPlacing() {
        run("lock castle", "locked");
        Block block = castle.getBlockAt(0, 64, 0);
        ItemFrame frame = castle.spawn(castle.getSpawnLocation(), ItemFrame.class);

        assertFalse(allowed(new PlayerInteractEntityEvent(guest, frame)), "item frame use");
        assertFalse(allowed(hangingBreak(frame, guest)), "item frame break");
        assertFalse(allowed(new EntityChangeBlockEvent(guest, block, Material.AIR.createBlockData())), "tool use");
        assertFalse(allowed(new SignChangeEvent(block, guest, List.of(), org.bukkit.block.sign.Side.FRONT)), "sign edit");

        Boat boat = castle.spawn(castle.getSpawnLocation(), OakBoat.class);
        assertFalse(allowed(new EntityPlaceEvent(boat, guest, block, BlockFace.UP, EquipmentSlot.HAND)), "boat place");
        assertFalse(allowed(new VehicleDamageEvent(boat, DamageSource.builder(DamageType.GENERIC).build(), guest, 1)), "boat break");

        assertFalse(allowed(new PlayerFlowerPotManipulateEvent(guest, block, new ItemStack(Material.POPPY), true)), "flower pot");
        block.setType(Material.LECTERN);
        assertFalse(allowed(new PlayerTakeLecternBookEvent(guest, null, (Lectern) block.getState())), "lectern book");

        Arrow arrow = castle.spawn(castle.getSpawnLocation(), Arrow.class);
        arrow.setShooter(guest);
        assertFalse(allowed(hangingBreak(frame, arrow)), "shot item frame");
        assertTrue(allowed(new PlayerInteractEntityEvent(admin, frame)), "bypass");
    }

    // ── void teleport ─────────────────────────────────────────────────────

    private Location moveTo(World world, double y) {
        PlayerMoveEvent event = new PlayerMoveEvent(guest, world.getSpawnLocation(), new Location(world, 5, y, 5));
        server.getPluginManager().callEvent(event);
        return event.getTo();
    }

    @Test
    void fallingBelowTheWorldFloorReturnsThePlayerToSpawn() {
        guest.setFallDistance(50);
        assertEquals(castle.getSpawnLocation().getY(), moveTo(castle, castle.getMinHeight() - 1).getY());
        assertEquals(0, guest.getFallDistance());
    }

    @Test
    void buildingDownToTheWorldFloorIsNotInterrupted() {
        assertEquals(castle.getMinHeight(), moveTo(castle, castle.getMinHeight()).getY());
        assertEquals(castle.getMinHeight() + 0.5, moveTo(castle, castle.getMinHeight() + 0.5).getY());
    }

    @Test
    void otherWorldsHaveNoVoidTeleport() {
        World main = server.getWorld("world");
        assertEquals(main.getMinHeight() - 5, moveTo(main, main.getMinHeight() - 5).getY());
    }

    // ── session and portals ───────────────────────────────────────────────

    @Test
    void rejoiningInABlueprintWorldReturnsThePlayerToSpawn() {
        guest.disconnect();
        guest.setLocation(castle.getSpawnLocation());
        guest.reconnect();
        waitUntil(() -> guest.getWorld().getName().equals("world"));
    }

    @Test
    void portalsAreBlocked() {
        Location here = guest.getLocation();
        assertFalse(allowed(new PlayerPortalEvent(guest, here, here)));
    }
}
