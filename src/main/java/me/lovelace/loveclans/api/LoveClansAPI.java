package me.lovelace.loveclans.api;

import me.lovelace.loveclans.LoveClansPlugin;
import me.lovelace.loveclans.model.Clan;
import me.lovelace.loveclans.model.ClanRank;
import me.lovelace.loveclans.model.ClanTerritory;
import me.lovelace.loveclans.model.DiplomacyRelation;
import me.lovelace.loveclans.model.TerritoryKey;
import me.lovelace.loveclans.model.artifact.ArtifactType;
import me.lovelace.loveclans.model.ritual.ClanRitual;
import me.lovelace.loveclans.model.ritual.RitualType;
import me.lovelace.loveclans.model.war.ClanWar;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Public integration surface for Clans.
 *
 * <p>The API mirrors the style of singleton Bukkit plugin APIs: cache reads are synchronous,
 * state-changing operations are asynchronous and return {@link CompletableFuture}.</p>
 */
public final class LoveClansAPI {
    private static LoveClansAPI instance;

    private final LoveClansPlugin plugin;

    private LoveClansAPI(LoveClansPlugin plugin) {
        this.plugin = plugin;
    }

    public static void init(LoveClansPlugin plugin) {
        instance = new LoveClansAPI(plugin);
    }

    public static void shutdown() {
        instance = null;
    }

    public static LoveClansAPI getInstance() {
        if (instance == null) {
            throw new IllegalStateException("LoveClansAPI is not initialized");
        }
        return instance;
    }

    public LoveClansPlugin getPlugin() {
        return plugin;
    }

    public Optional<Clan> getClanById(UUID clanId) {
        return plugin.getClanManager().getClanById(clanId);
    }

    public Optional<Clan> getClanByTag(String tag) {
        return plugin.getClanManager().getClanByTag(tag);
    }

    public Optional<Clan> getPlayerClan(UUID playerId) {
        return plugin.getClanManager().getPlayerClan(playerId);
    }

    public Optional<Clan> getPlayerClan(OfflinePlayer player) {
        return getPlayerClan(player.getUniqueId());
    }

    public Optional<Clan> getClanAt(Location location) {
        return plugin.getClanManager().getClanAt(location);
    }

    public Collection<Clan> getAllClans() {
        return plugin.getClanManager().getAllClans();
    }

    public boolean isInClan(UUID playerId) {
        return getPlayerClan(playerId).isPresent();
    }

    public boolean isInClan(OfflinePlayer player) {
        return isInClan(player.getUniqueId());
    }

    public CompletableFuture<Clan> createClanAsync(String name, String tag, Player founder) {
        return createClanAsync(name, tag, founder.getUniqueId(), true);
    }

    public CompletableFuture<Clan> createClanAsync(String name, String tag, UUID founderId) {
        return createClanAsync(name, tag, founderId, true);
    }

    public CompletableFuture<Clan> createClanAsync(String name, String tag, UUID founderId, boolean open) {
        return plugin.getClanManager().createClanAsync(name, tag, founderId, open);
    }

    public CompletableFuture<Void> disbandClanAsync(Clan clan, UUID actorId) {
        return plugin.getClanManager().disbandClanAsync(clan, actorId);
    }

    public CompletableFuture<Clan> invitePlayerAsync(Clan clan, UUID inviterId, UUID targetId) {
        return plugin.getClanManager().invitePlayerAsync(clan, inviterId, targetId).thenApply(invite -> clan);
    }

    public CompletableFuture<Clan> acceptInviteAsync(UUID playerId, String clanTag) {
        return plugin.getClanManager().acceptInviteAsync(playerId, clanTag);
    }

    public CompletableFuture<Clan> addMemberAsync(Clan clan, UUID playerId, ClanRank rank) {
        return plugin.getClanManager().addMemberAsync(clan, playerId, rank);
    }

    public CompletableFuture<Void> removeMemberAsync(Clan clan, UUID actorId, UUID playerId, boolean kicked) {
        return plugin.getClanManager().removeMemberAsync(clan, actorId, playerId, kicked);
    }

    public CompletableFuture<Clan> setRankAsync(Clan clan, UUID actorId, UUID playerId, ClanRank rank) {
        return plugin.getClanManager().setRankAsync(clan, actorId, playerId, rank);
    }

    public CompletableFuture<Boolean> claimTerritoryAsync(Clan clan, Location location, Player actor) {
        return plugin.getClanManager().claimTerritoryAsync(clan, location, actor, "TERRITORY");
    }

    public CompletableFuture<Void> unclaimChunkAsync(Clan clan, TerritoryKey key, UUID actorId) {
        return plugin.getClanManager().unclaimTerritoryAsync(clan, key, actorId);
    }

    public CompletableFuture<Clan> addExperienceAsync(Clan clan, long amount) {
        return plugin.getClanManager().addExperienceAsync(clan, amount);
    }

    public CompletableFuture<ClanWar> startWarAsync(Clan attacker, Clan defender, TerritoryKey contestedTerritory) {
        return plugin.getWarManager().startWarAsync(attacker, defender, contestedTerritory);
    }

    public boolean isAtWar(Clan first, Clan second) {
        return plugin.getWarManager().areAtWar(first.id(), second.id());
    }

    public CompletableFuture<ClanRitual> startRitualAsync(Clan clan, UUID actorId, RitualType type) {
        return plugin.getRitualManager().startRitualAsync(clan, actorId, type);
    }

    public CompletableFuture<Clan> setDiplomacyAsync(Clan source, Clan target, DiplomacyRelation relation, UUID actorId) {
        return plugin.getClanManager().setDiplomacyAsync(source, target, relation, actorId);
    }

    public DiplomacyRelation getRelation(Clan source, Clan target) {
        return source.relationTo(target.id());
    }

    public ItemStack createArtifact(ArtifactType type) {
        return plugin.getArtifactManager().createArtifact(type);
    }

    // --- Клановая казна: нужна соседним плагинам, оплачивающим действия из общих денег ---

    /** Сколько денег лежит в клановой казне. */
    public long getChestMoney(Clan clan) {
        return clan == null ? 0L : clan.chestMoney();
    }

    /**
     * Кладёт предметы в клановый сундук (только в открытые ряды), складывая на уже лежащие стопки.
     * Возвращает то, что не поместилось. Сундук занимается на всё время записи (как у меню), поэтому пока он
     * открыт у кого-то в меню или идёт другая запись, ничего не кладётся и возвращаются все предметы:
     * вызывающий решает, что с ними делать (например, отдать игроку).
     */
    public CompletableFuture<java.util.List<ItemStack>> depositItemsToChestAsync(Clan clan, java.util.List<ItemStack> items) {
        if (clan == null || items == null || items.isEmpty()) {
            return CompletableFuture.completedFuture(java.util.List.of());
        }
        var manager = plugin.getClanManager();
        // The chest is reserved for the whole deposit, not just checked once: a menu opened while the deposit still waits
        // for the database would load the old contents and wipe the deposit when it is closed.
        return plugin.supplySync(() -> manager.tryLockItemChest(clan.id())).thenCompose(acquired -> {
            if (!acquired) {
                return CompletableFuture.completedFuture(
                        items.stream().filter(item -> item != null && !item.getType().isAir()).toList());
            }
            var result = new CompletableFuture<java.util.List<ItemStack>>();
            CompletableFuture<java.util.List<ItemStack>> deposit;
            try {
                deposit = manager.depositItemsToChestAsync(clan, items);
            } catch (RuntimeException failure) {
                deposit = CompletableFuture.failedFuture(failure);
            }
            deposit.whenComplete((left, error) -> plugin.supplySync(() -> {
                manager.unlockItemChest(clan.id());
                return null;
            }).whenComplete((ignored, unlockFailure) -> {
                if (error != null) {
                    result.completeExceptionally(error);
                } else {
                    result.complete(left);
                }
            }));
            return result;
        });
    }

    /**
     * Списывает сумму из клановой казны, если её хватает. Возвращает false, когда денег
     * недостаточно, — вызывающему не нужно самому проверять баланс и ловить гонку между
     * проверкой и списанием.
     */
    public CompletableFuture<Boolean> spendChestMoneyAsync(Clan clan, long amount) {
        if (clan == null || amount <= 0) {
            return CompletableFuture.completedFuture(false);
        }
        return plugin.supplySync(() -> {
            if (clan.chestMoney() < amount) {
                return false;
            }
            clan.addChestMoney(-amount);
            return true;
        }).thenCompose(spent -> spent
                ? plugin.getStorage().updateClanChestMoney(clan.id(), clan.chestMoney()).thenApply(ignored -> true)
                : CompletableFuture.completedFuture(false));
    }

    /**
     * Why the clan banner desk would refuse the player now (codes: already-in-clan, has-banner, no-economy, no-funds,
     * unavailable), or null when they can buy. Main thread; called by LoveTweaks' craftsman hub through reflection.
     */
    public String bannerDeskBlock(org.bukkit.entity.Player player) {
        var listener = plugin.getBannerListener();
        return listener == null ? "unavailable" : listener.deskBlock(player);
    }
}
