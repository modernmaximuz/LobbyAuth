package dev.lobbyauth;

import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.*;

import java.util.List;
import java.util.Locale;

public class AuthListener implements Listener {
    private final LobbyAuth pl;

    public AuthListener(LobbyAuth pl) { this.pl = pl; }

    private boolean locked(Player p) { return !pl.authed.contains(p.getUniqueId()); }

    private void deny(Player p, Cancellable e) {
        if (locked(p) && pl.cfgBool("restrictions.block-interaction", true)) e.setCancelled(true);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) { pl.handleJoin(e.getPlayer()); }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) { pl.handleQuit(e.getPlayer()); }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        if (!locked(p) || !pl.cfgBool("restrictions.freeze-movement", true)) return;
        Location f = e.getFrom(), t = e.getTo();
        if (t == null) return;
        if (f.getX() != t.getX() || f.getY() != t.getY() || f.getZ() != t.getZ()) {
            // keep position, still allow looking around
            e.setTo(new Location(f.getWorld(), f.getX(), f.getY(), f.getZ(), t.getYaw(), t.getPitch()));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        if (locked(e.getPlayer()) && pl.cfgBool("restrictions.block-chat", true)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (!locked(p)) return;
        String cmd = e.getMessage().substring(1).split(" ")[0].toLowerCase(Locale.ROOT);
        if (cmd.contains(":")) cmd = cmd.substring(cmd.indexOf(':') + 1);
        List<String> allowed = pl.getConfig().getStringList("restrictions.allowed-commands");
        if (allowed.stream().noneMatch(cmd::equalsIgnoreCase)) {
            e.setCancelled(true);
            pl.send(p, "command-blocked");
        }
    }

    @EventHandler(ignoreCancelled = true) public void onBreak(BlockBreakEvent e) { deny(e.getPlayer(), e); }
    @EventHandler(ignoreCancelled = true) public void onPlace(BlockPlaceEvent e) { deny(e.getPlayer(), e); }
    @EventHandler(ignoreCancelled = true) public void onInteract(PlayerInteractEvent e) { deny(e.getPlayer(), e); }
    @EventHandler(ignoreCancelled = true) public void onInteractEntity(PlayerInteractEntityEvent e) { deny(e.getPlayer(), e); }
    @EventHandler(ignoreCancelled = true) public void onDrop(PlayerDropItemEvent e) { deny(e.getPlayer(), e); }
    @EventHandler(ignoreCancelled = true) public void onSwap(PlayerSwapHandItemsEvent e) { deny(e.getPlayer(), e); }

    @EventHandler(ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p) deny(p, e);
    }

    @EventHandler(ignoreCancelled = true)
    public void onInvClick(InventoryClickEvent e) {
        if (e.getWhoClicked() instanceof Player p) deny(p, e);
    }

    @EventHandler(ignoreCancelled = true)
    public void onInvOpen(InventoryOpenEvent e) {
        if (e.getPlayer() instanceof Player p) deny(p, e);
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && locked(p)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamageBy(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof Player p && locked(p)) e.setCancelled(true);
    }
}
