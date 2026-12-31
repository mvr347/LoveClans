package me.lovelace.loveclans.service;

import me.lovelace.loveclans.util.NpcTax;
import dev.lovelace.lovecore.api.LoveCore;
import dev.lovelace.lovecore.api.economy.LoveEconomy;
import dev.lovelace.lovecore.api.economy.MoneyConfig;
import me.lovelace.loveclans.LoveClansPlugin;
import me.lovelace.loveclans.model.Clan;
import me.lovelace.loveclans.util.CoinFormat;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Guildmaster sells the Guild Shield and the Relocation Seal. Same order as the recognition: check (a refusal
 * never costs coins) -> room in the inventory -> charge -> give; if giving fails the coins are returned. Everything
 * runs on the main thread, so the only guard needed is against a double click inside one tick burst.
 */
public final class GuildmasterShop {
    /** What can be bought; {@code configKey} sits under {@code clans.guildmaster.prices}. */
    public enum Offer {
        SHIELD("shield", 10_000L),
        RELOCATION("relocation", 2_000L);

        public final String configKey;
        public final long defaultPrice;

        Offer(String configKey, long defaultPrice) {
            this.configKey = configKey;
            this.defaultPrice = defaultPrice;
        }
    }

    public enum Verdict { OK, DENIED, NO_ECONOMY, NO_SPACE, NO_FUNDS }

    /** A refusal: a lang key (lore text or {@code deny.*}) with its placeholders. */
    public record Denial(String key, Map<String, String> placeholders) {
    }

    private final LoveClansPlugin plugin;
    private final Set<UUID> inProgress = ConcurrentHashMap.newKeySet();

    public GuildmasterShop(LoveClansPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Pure decision, in the order that never charges for a refusal: the clan-side check first, then room, then money.
     * A free offer (price 0, bypass mode) needs no economy at all.
     */
    public static Verdict decide(boolean denied, long price, boolean economyPresent, long balance, boolean fits) {
        if (denied) return Verdict.DENIED;
        if (!fits) return Verdict.NO_SPACE;
        if (price <= 0) return Verdict.OK;
        if (!economyPresent) return Verdict.NO_ECONOMY;
        if (balance < price) return Verdict.NO_FUNDS;
        return Verdict.OK;
    }

    /** Bypass mode lifts the price, never raises it. */
    public static long effectivePrice(long configured, boolean bypass) {
        return bypass ? 0L : Math.max(0L, configured);
    }

    /** Price from the config, scaled by the economy's price index (same as every other clan price). */
    public long configuredPrice(Offer offer) {
        return Math.max(0L, MoneyConfig.getScaled(plugin.getConfig(), "clans.guildmaster.prices." + offer.configKey, offer.defaultPrice));
    }

    public long price(Offer offer, Player player) {
        return NpcTax.apply(player.getUniqueId(), effectivePrice(configuredPrice(offer), LoveCore.bypassing(player)));
    }

    /** Why the offer cannot be bought right now (the same rules as using the item), or empty. */
    public Optional<Denial> check(Offer offer, Clan clan, Player player) {
        return switch (offer) {
            case SHIELD -> plugin.getGuildShieldService().check(clan, player.getUniqueId())
                    .map(b -> new Denial(b.key(), b.placeholders()));
            case RELOCATION -> plugin.getCapitalRelocationService().check(clan, player.getUniqueId())
                    .map(b -> new Denial(b.key(), b.placeholders()));
        };
    }

    /** A fresh copy of the sold item, used as the shop button icon. */
    public ItemStack icon(Offer offer) {
        ItemStack item = createItem(offer);
        var meta = item.getItemMeta();
        if (meta != null) { // the button writes its own lore; the item's own lines would be doubled
            meta.lore(null);
            item.setItemMeta(meta);
        }
        return item;
    }

    private ItemStack createItem(Offer offer) {
        return switch (offer) {
            case SHIELD -> plugin.getItemFactory().createGuildShieldItem();
            case RELOCATION -> plugin.getItemFactory().createRelocationSeal();
        };
    }

    /** Whether the item would fit into the main inventory without dropping on the floor. */
    static boolean hasRoom(ItemStack[] storage, ItemStack item) {
        for (ItemStack slot : storage) {
            if (slot == null || slot.getType() == Material.AIR) return true;
            if (slot.isSimilar(item) && slot.getAmount() < slot.getMaxStackSize()) return true;
        }
        return false;
    }

    /** Main thread only. Returns true when the item was handed over. */
    public boolean buy(Player player, Clan clan, Offer offer) {
        UUID id = player.getUniqueId();
        if (!inProgress.add(id)) return false;
        var messages = plugin.getMessages();
        try {
            Optional<Denial> denial = check(offer, clan, player);
            ItemStack item = createItem(offer);
            long price = price(offer, player);
            Optional<LoveEconomy> economy = price > 0 ? LoveCore.service(LoveEconomy.class) : Optional.empty();
            long balance = economy.map(e -> e.balance(player)).orElse(0L);
            Verdict verdict = decide(denial.isPresent(), price, economy.isPresent(), balance,
                    hasRoom(player.getInventory().getStorageContents(), item));
            switch (verdict) {
                case DENIED -> {
                    messages.sendDeny(player, denial.get().key(), denial.get().placeholders());
                    return false;
                }
                case NO_SPACE -> {
                    messages.sendDeny(player, "gui.guildmaster.message.no-space", Map.of());
                    return false;
                }
                case NO_ECONOMY -> {
                    messages.send(player, "clan.creation-economy-unavailable");
                    return false;
                }
                case NO_FUNDS -> {
                    messages.sendDeny(player, "gui.guildmaster.message.no-funds",
                            Map.of("missing", CoinFormat.format(price - balance)));
                    return false;
                }
                case OK -> { }
            }
            // charge() is the authority (has() can be stale): no item unless the coins were really taken.
            if (price > 0 && !economy.get().charge(player, price)) {
                messages.sendDeny(player, "gui.guildmaster.message.no-funds", Map.of("missing", CoinFormat.format(price)));
                return false;
            }
            boolean given;
            try {
                given = player.getInventory().addItem(item).isEmpty();
            } catch (RuntimeException e) {
                plugin.getLogger().warning("Guildmaster could not hand over " + offer + ": " + e.getMessage());
                given = false;
            }
            if (!given) {
                if (price > 0) economy.get().give(player, price);
                messages.sendDeny(player, "gui.guildmaster.message.failed-refunded", Map.of());
                return false;
            }
            messages.send(player, "gui.guildmaster.message.bought-" + offer.configKey,
                    Map.of("cost", CoinFormat.format(price)));
            return true;
        } finally {
            inProgress.remove(id);
        }
    }
}
