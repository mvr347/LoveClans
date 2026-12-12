package me.lovelace.loveclans.listener;

import me.lovelace.loveclans.LoveClansPlugin;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;

public final class GuildShieldListener implements Listener {
    private final LoveClansPlugin plugin;

    public GuildShieldListener(LoveClansPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onUse(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        ItemStack item = event.getItem();
        if (item == null || !plugin.getItemFactory().isGuildShieldItem(item)) {
            return;
        }

        event.setCancelled(true);
        Player player = event.getPlayer();
        // Owner decision 2026-12-12: the emblem is activated by dropping it on the capital in the capital menu,
        // not by a right click, so a stray click can no longer burn it.
        plugin.getMessages().send(player, "item.guild-shield.use-in-menu");
    }
}
