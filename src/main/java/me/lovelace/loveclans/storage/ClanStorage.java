package me.lovelace.loveclans.storage;

import me.lovelace.loveclans.model.Clan;
import me.lovelace.loveclans.model.ClanApplication;
import me.lovelace.loveclans.model.ClanMember;
import me.lovelace.loveclans.model.ClanDirection;
import me.lovelace.loveclans.model.ClanTerritory;
import me.lovelace.loveclans.model.ClanUpgrade;
import me.lovelace.loveclans.model.diplomacy.ClanPact;
import me.lovelace.loveclans.model.diplomacy.ClanRelationRecord;

import me.lovelace.loveclans.model.history.ConflictRecord;
import me.lovelace.loveclans.model.modifier.ClanModifier;
import me.lovelace.loveclans.model.quest.ClanQuestProgress;
import me.lovelace.loveclans.model.quest.ContractType;
import me.lovelace.loveclans.model.trade.ClanTrade;
import me.lovelace.loveclans.model.trade.ClanTradeDelivery;
import org.bukkit.Location;
import org.bukkit.Material;

import java.util.AbstractMap;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface ClanStorage {
    CompletableFuture<Collection<Clan>> loadAllClansAsync();

    CompletableFuture<Void> saveClanAsync(Clan clan);

    CompletableFuture<Void> deleteClanAsync(UUID clanId);

    CompletableFuture<Void> saveMemberAsync(UUID clanId, ClanMember member);

    CompletableFuture<Void> deleteMemberAsync(UUID clanId, UUID playerId);

    CompletableFuture<Void> saveTerritoryAsync(ClanTerritory territory);

    CompletableFuture<Void> deleteTerritoryAsync(UUID territoryId);

    /** Saves both mirrored relation rows of a clan pair in one transaction (the score is shared by the pair). */
    CompletableFuture<Void> saveRelationPairAsync(ClanRelationRecord first, ClanRelationRecord second);

    /** Removes every relation row, pact, embargo and blockade that involves the clan. */
    CompletableFuture<Void> purgeClanDiplomacyAsync(UUID clanId);

    /** Writes both treasury balances of a gift in one transaction. */
    CompletableFuture<Void> transferChestMoneyAsync(UUID fromClanId, long fromBalance, UUID toClanId, long toBalance);

    CompletableFuture<Void> saveUpgradeAsync(UUID clanId, ClanUpgrade upgrade, int level);

    CompletableFuture<Collection<ClanApplication>> loadAllApplicationsAsync();

    CompletableFuture<Void> saveApplicationAsync(ClanApplication application);

    CompletableFuture<Void> deleteApplicationAsync(UUID clanId, UUID applicantId);

    CompletableFuture<Void> deleteAllApplicationsForClanAsync(UUID clanId);

    // --- Lightweight, single-field clan updates (avoid re-persisting the whole clan
    // graph via saveClanAsync just to change one column). ---

    CompletableFuture<Void> updateClanName(UUID clanId, String name);

    CompletableFuture<Void> updateClanTag(UUID clanId, String tag);

    CompletableFuture<Void> updateClanTagColor(UUID clanId, String tagColor);

    CompletableFuture<Void> updateClanEmblem(UUID clanId, Material emblem);

    CompletableFuture<Void> updateClanOpenStatus(UUID clanId, boolean open);

    CompletableFuture<Void> updateClanUpgradePoints(UUID clanId, int upgradePoints);

    CompletableFuture<Void> updateClanHomeLocation(UUID clanId, Location homeLocation);


    CompletableFuture<Void> updateClanProgression(UUID clanId, int level, long experience, int upgradePoints, int spiritLevel);

    CompletableFuture<Void> updateClanInfluenceStats(UUID clanId, int warsWon, int warsLost, int siegesWon,
                                                       int siegesLost, int raidsWon, int raidsLost, long influence);

    CompletableFuture<Void> updateClanDirection(UUID clanId, ClanDirection direction, long chosenAt);

    // --- Клановый сундук: деньги и налог (§2; заменяет прежний отдельный /clan bank) ---

    CompletableFuture<Void> updateClanChestMoney(UUID clanId, long amount);

    CompletableFuture<Void> updateClanTaxState(UUID clanId, long lastTaxAt, boolean locked);

    CompletableFuture<Void> updateClanRecognized(UUID clanId, boolean recognized);

    CompletableFuture<Void> updateClanUnpaidTax(UUID clanId, long unpaidTaxSince);

    CompletableFuture<Void> updateClanServerTrade(UUID clanId, int stacks, int week);

    CompletableFuture<Long> migrateLegacyBankMoneyAsync(UUID clanId, String currencyItemId);

    // --- Clan chest (physical item storage) ---

    CompletableFuture<Void> updateClanChestRows(UUID clanId, int chestRows);

    CompletableFuture<Void> saveChestContentsAsync(UUID clanId, byte[] contents);

    CompletableFuture<byte[]> loadChestContentsAsync(UUID clanId);

    /** Atomically saves the post-penalty progression and removes the exact expired vow. */
    default CompletableFuture<Boolean> settleFailedContractAsync(ClanQuestProgress progress,
            int level, long experience, int upgradePoints, int spiritLevel) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("Atomic vow settlement is not supported"));
    }

    // --- Clan contracts: separate weekly/monthly slots, one active contract per clan in each (§1) ---

    CompletableFuture<Void> saveContractProgressAsync(ClanQuestProgress progress);

    CompletableFuture<Void> deleteContractProgressAsync(UUID clanId, ContractType type);

    CompletableFuture<Collection<ClanQuestProgress>> loadAllContractsAsync(ContractType type);

    // --- Дипломатия: эмбарго, блокада, письма (§5) ---

    CompletableFuture<Collection<AbstractMap.SimpleImmutableEntry<UUID, UUID>>> loadAllEmbargoesAsync();

    CompletableFuture<Void> saveEmbargoAsync(UUID clanA, UUID clanB);

    CompletableFuture<Void> deleteEmbargoAsync(UUID clanA, UUID clanB);

    CompletableFuture<Collection<AbstractMap.SimpleImmutableEntry<UUID, UUID>>> loadAllBlockadesAsync();

    CompletableFuture<Void> saveBlockadeAsync(UUID blockerClanId, UUID blockedClanId);

    CompletableFuture<Void> deleteBlockadeAsync(UUID blockerClanId, UUID blockedClanId);

    // --- Дипломатия v2: шкала отношений (score) и соглашения (§1, §5) ---

    CompletableFuture<Collection<ClanRelationRecord>> loadAllRelationsAsync();

    CompletableFuture<Void> saveRelationAsync(ClanRelationRecord record);

    CompletableFuture<Void> deleteRelationAsync(UUID sourceClanId, UUID targetClanId);

    CompletableFuture<Collection<ClanPact>> loadAllPactsAsync();

    CompletableFuture<Void> savePactAsync(ClanPact pact);

    CompletableFuture<Void> deletePactAsync(UUID pactId);



    // --- Торговля между кланами через сундук (§4.2) ---

    CompletableFuture<Void> saveTradeAsync(ClanTrade trade);

    CompletableFuture<Collection<ClanTrade>> loadPendingTradesAsync();

    // --- Отложенная доставка по завершённой сделке (§4.2) - переживает перезапуск, т.к. может
    // висеть неограниченно долго, если сундук клана-получателя заполнен. ---

    CompletableFuture<Void> saveTradeDeliveryAsync(ClanTradeDelivery delivery);

    CompletableFuture<Void> deleteTradeDeliveryAsync(UUID deliveryId);

    CompletableFuture<Collection<ClanTradeDelivery>> loadAllTradeDeliveriesAsync();

    // --- Items owed to offline players (e.g. a free capital banner after an orphan cleanup), given on join ---

    CompletableFuture<Void> savePendingItemAsync(PendingClanItem item);

    CompletableFuture<List<PendingClanItem>> loadPendingItemsAsync(UUID playerId);

    CompletableFuture<Void> deletePendingItemAsync(UUID id);

    // --- State orders (clans.trade.state-orders): the current order and each clan's share of it ---

    /** The most recently started state order with its per-clan contributions, if any order was ever opened. */
    CompletableFuture<java.util.Optional<StateOrderRow>> loadLatestStateOrderAsync();

    CompletableFuture<Void> saveStateOrderAsync(StateOrderRow order);

    /** Writes the order's absolute fill and one clan's absolute contribution to it. */
    CompletableFuture<Void> updateStateOrderProgressAsync(String orderId, int filled, UUID clanId, int clanAmount);

    /** A stored state order; {@code materials} is a comma-separated list of material names. */
    record StateOrderRow(String id, String category, String materials, int total, int filled,
                         long startsAt, long endsAt, Map<UUID, Integer> contributions) {}

    /** Kinds of {@link PendingClanItem}; the item itself is rebuilt on delivery from current clan data. */
    record PendingClanItem(UUID id, UUID playerId, UUID clanId, String kind, long createdAt) {
        public static final String CAPITAL_BANNER = "CAPITAL_BANNER";
        /** Clan creation fee refund owed to a player who was offline when the founding failed (kind is followed by ":" and the charged amount). */
        public static final String CREATION_REFUND = "CREATION_REFUND";
    }

    // --- Архив конфликтов: войны, осады и набеги переживают перезапуск ---

    CompletableFuture<Void> saveConflictAsync(ConflictRecord record);

    /** Все конфликты клана, новые первыми. */
    CompletableFuture<List<ConflictRecord>> loadConflictsForClanAsync(UUID clanId, int limit);

    /** Конфликты только между этими двумя кланами, новые первыми. */
    CompletableFuture<List<ConflictRecord>> loadConflictsBetweenAsync(UUID first, UUID second, int limit);

    // --- Модификаторы клана ---

    CompletableFuture<Void> saveModifierAsync(ClanModifier modifier);

    CompletableFuture<Void> deleteModifierAsync(UUID modifierId);

    CompletableFuture<List<ClanModifier>> loadModifiersForClanAsync(UUID clanId);

    CompletableFuture<List<ClanModifier>> loadAllModifiersAsync();
}