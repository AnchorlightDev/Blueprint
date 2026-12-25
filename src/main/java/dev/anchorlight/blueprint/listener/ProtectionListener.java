package dev.anchorlight.blueprint.listener;

import dev.anchorlight.blueprint.database.BlueprintStorage;
import dev.anchorlight.blueprint.database.StorageException;
import dev.anchorlight.blueprint.model.WorldMetadata;
import dev.anchorlight.blueprint.model.WorldStatus;
import io.papermc.paper.event.player.PlayerFlowerPotManipulateEvent;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerTakeLecternBookEvent;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.logging.Logger;

/**
 * Enforces block/interaction protection for worlds in the {@link WorldStatus#LOCKED} state.
 * Players with {@code blueprint.bypass.lock} are exempt.
 */
public class ProtectionListener implements Listener {

    private static final String BYPASS_PERM = "blueprint.bypass.lock";
    private static final String LOCKED_MSG  =
            "<red>This world is <bold>locked</bold>. You cannot modify it.";

    private final BlueprintStorage storage;
    private final Logger logger;

    public ProtectionListener(@NotNull BlueprintStorage storage, @NotNull Logger logger) {
        this.storage = storage;
        this.logger  = logger;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (isLockedForPlayer(event.getBlock().getWorld(), event.getPlayer())) {
            event.setCancelled(true);
            sendLocked(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (isLockedForPlayer(event.getBlock().getWorld(), event.getPlayer())) {
            event.setCancelled(true);
            sendLocked(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        Player player = responsiblePlayer(event.getDamager());
        if (player == null) return;
        if (isLockedForPlayer(event.getEntity().getWorld(), player)) {
            event.setCancelled(true);
            sendLocked(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        if (isLockedForPlayer(event.getBlock().getWorld(), event.getPlayer())) {
            event.setCancelled(true);
            sendLocked(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        if (isLockedForPlayer(event.getBlock().getWorld(), event.getPlayer())) {
            event.setCancelled(true);
            sendLocked(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onExplosion(EntityExplodeEvent event) {
        if (isWorldLocked(event.getEntity().getWorld())) {
            event.blockList().clear(); // Explosion still happens but leaves no block damage
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplosion(BlockExplodeEvent event) { // beds and respawn anchors
        if (isWorldLocked(event.getBlock().getWorld())) {
            event.blockList().clear();
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingPlace(HangingPlaceEvent event) {
        if (event.getPlayer() != null) denyIfLocked(event, event.getEntity().getWorld(), event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakByEntityEvent event) {
        Player player = responsiblePlayer(event.getRemover());
        if (player != null) denyIfLocked(event, event.getEntity().getWorld(), player);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onItemFrameUse(PlayerInteractEntityEvent event) {
        if (event.getRightClicked() instanceof ItemFrame frame) {
            denyIfLocked(event, frame.getWorld(), event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onArmorStandUse(PlayerArmorStandManipulateEvent event) {
        denyIfLocked(event, event.getRightClicked().getWorld(), event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) {
        denyIfLocked(event, event.getBlock().getWorld(), event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFertilize(BlockFertilizeEvent event) {
        if (event.getPlayer() != null) denyIfLocked(event, event.getBlock().getWorld(), event.getPlayer());
    }

    /** Armour stands, boats, minecarts and end crystals. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityPlace(EntityPlaceEvent event) {
        if (event.getPlayer() != null) denyIfLocked(event, event.getEntity().getWorld(), event.getPlayer());
    }

    /** Boats and minecarts do not fire EntityDamageByEntityEvent. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onVehicleDamage(VehicleDamageEvent event) {
        Player player = responsiblePlayer(event.getAttacker());
        if (player != null) denyIfLocked(event, event.getVehicle().getWorld(), player);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFlowerPot(PlayerFlowerPotManipulateEvent event) {
        denyIfLocked(event, event.getFlowerpot().getWorld(), event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLecternTake(PlayerTakeLecternBookEvent event) {
        denyIfLocked(event, event.getLectern().getWorld(), event.getPlayer());
    }

    /** Covers tools that change a block in place, such as stripping logs, tilling and trampling. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (event.getEntity() instanceof Player player) {
            denyIfLocked(event, event.getBlock().getWorld(), player);
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private void denyIfLocked(@NotNull Cancellable event, @NotNull World world, @NotNull Player player) {
        if (isLockedForPlayer(world, player)) {
            event.setCancelled(true);
            sendLocked(player);
        }
    }

    /** The player behind an attack, whether they hit directly or fired a projectile. */
    private static @Nullable Player responsiblePlayer(@Nullable Entity attacker) {
        if (attacker instanceof Player player) return player;
        if (attacker instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter) return shooter;
        return null;
    }

    private boolean isLockedForPlayer(@NotNull World world, @NotNull Player player) {
        if (player.hasPermission(BYPASS_PERM)) return false;
        return isWorldLocked(world);
    }

    private boolean isWorldLocked(@NotNull World world) {
        try {
            // Try to match world folder name to a Blueprint world
            // In modern Paper, world.getName() usually returns the folder name relative to container
            String folderName = world.getName();

            // For worlds in a container, Paper might name them like "blueprint/worldname"
            // storage.getWorldByFolder(folderName) should handle this if folderName is "container/world"
            WorldMetadata meta = storage.getWorldByFolder(folderName);
            return meta != null && meta.getStatus() == WorldStatus.LOCKED;
        } catch (StorageException e) {
            logger.warning("[Blueprint] ProtectionListener storage error: " + e.getMessage());
            return false;
        }
    }

    private void sendLocked(@NotNull Player player) {
        player.sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                .deserialize(LOCKED_MSG));
    }
}
