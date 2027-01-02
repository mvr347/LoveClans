package me.lovelace.loveclans.manager;

import me.lovelace.loveclans.util.NpcTax;
import dev.lovelace.lovecore.api.economy.MoneyConfig;
import me.lovelace.loveclans.util.CoinFormat;
import dev.lovelace.lovecore.api.LoveCore;
import dev.lovelace.lovecore.api.economy.Denomination;
import dev.lovelace.lovecore.api.economy.LoveEconomy;
import dev.lovelace.lovecore.api.economy.TaxOracle;
import me.lovelace.loveclans.LoveClansPlugin;
import me.lovelace.loveclans.api.events.ClanClaimEvent;
import me.lovelace.loveclans.api.events.ClanCreateEvent;
import me.lovelace.loveclans.api.events.ClanDisbandEvent;
import me.lovelace.loveclans.api.events.ClanLevelUpEvent;
import me.lovelace.loveclans.api.events.ClanMemberJoinEvent;
import me.lovelace.loveclans.api.events.ClanMemberLeaveEvent;
import me.lovelace.loveclans.api.events.ClanRankChangeEvent;
import me.lovelace.loveclans.api.events.ClanUnclaimEvent;
import me.lovelace.loveclans.integration.AdvancedClaimsHook;
import me.lovelace.loveclans.manager.upgrade.ExperienceMath;
import me.lovelace.loveclans.model.Clan;
import me.lovelace.loveclans.model.ClanApplication;
import me.lovelace.loveclans.model.ClanInvite;
import me.lovelace.loveclans.model.ClanMember;
import me.lovelace.loveclans.model.ClanPermission;
import me.lovelace.loveclans.model.ClanRank;
import me.lovelace.loveclans.model.ClanTerritory;
import me.lovelace.loveclans.model.ClanUpgrade;
import me.lovelace.loveclans.model.DiplomacyRelation;
import me.lovelace.loveclans.model.TerritoryKey;
import me.lovelace.loveclans.storage.ClanStorage;
import me.lovelace.loveclans.util.BukkitBlockView;
import me.lovelace.loveclans.util.ClanItemFactory;
import me.lovelace.loveclans.util.InventorySerialization;
import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.BoundingBox;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public final class ClanManager {
    private final LoveClansPlugin plugin;
    private final ClanStorage storage;
    private final ClanItemFactory clanItemFactory;
    private final Map<UUID, Clan> clansById = new ConcurrentHashMap<>();
    private final Map<String, UUID> clanByTag = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> clanByPlayer = new ConcurrentHashMap<>();
    private final Map<TerritoryKey, UUID> clanByTerritory = new ConcurrentHashMap<>();
    private final Map<UUID, List<ClanInvite>> invitesByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, List<ClanApplication>> applicationsByClan = new ConcurrentHashMap<>();
    private final Map<UUID, PendingClaim> pendingClaims = new ConcurrentHashMap<>();
    private final Map<UUID, Map<UUID, Long>> rejoinCooldowns = new ConcurrentHashMap<>();
    // Отметки времени последнего создания клана каждым игроком, для clans.creation-cooldown-seconds.
    private final Map<UUID, Long> creationCooldowns = new ConcurrentHashMap<>();
    // Founders whose clan price was lifted by bypass mode: their failed founding refunds nothing (main thread only).
    private final java.util.Set<UUID> bypassedCreations = ConcurrentHashMap.newKeySet();
    /** What the latest founding attempt really charged (tax included): a failed founding returns exactly that. */
    private final Map<UUID, Long> chargedCreations = new ConcurrentHashMap<>();
    // Активные сессии основания клана (Шаг A -> Шаг B -> Шаг C)
    private final Map<UUID, FoundationSession> foundationSessions = new ConcurrentHashMap<>();
    private final Map<UUID, ItemStack[]> chestCache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> chestCacheVersion = new ConcurrentHashMap<>();
    // Клан, чей физический сундук сейчас открыт в ClanChestMenu или RaidLootMenu (общий ключ -
    // обе GUI грузят снимок ItemStack[] в свой собственный Inventory и перезаписывают всё
    // содержимое при закрытии). Без этой блокировки два одновременных открытия (два офицера
    // клана, или офицер и атакующий во время набега) грузят один и тот же снимок, каждый
    // забирает предмет из своей копии, и оба close() персистят "пустой" сундук - предмет
    // задваивается у обоих игроков. См. CLAUDE.md про дублирование через гонку.
    private final Set<UUID> chestSessionLocks = ConcurrentHashMap.newKeySet();
    // Активные прогревы телепорта "/clan home" — отменяются движением игрока или повторным
    // вызовом команды (см. ClanProtectionListener#onPlayerMove и #home ниже).
    private final Map<UUID, HomeTeleportWarmup> pendingHomeTeleports = new ConcurrentHashMap<>();

    private record HomeTeleportWarmup(BukkitTask task, BossBar bossBar, long endsAt, long durationMillis) {}

    public ClanStorage storage() {
        return storage;
    }

    public ClanManager(LoveClansPlugin plugin, ClanStorage storage) {
        this.plugin = plugin;
        this.storage = storage;
        this.clanItemFactory = new ClanItemFactory(plugin);
    }

    public CompletableFuture<Void> loadAsync() {
        return storage.loadAllClansAsync().thenAccept(clans -> {
            clansById.clear();
            clanByTag.clear();
            clanByPlayer.clear();
            clanByTerritory.clear();
            invitesByPlayer.clear();
            applicationsByClan.clear();
            for (Clan clan : clans) {
                indexClan(clan);
            }
            plugin.getLogger().info("Loaded " + clans.size() + " clans.");
        }).thenCompose(v -> storage.loadAllApplicationsAsync().thenAccept(applications -> {
            for (ClanApplication application : applications) {
                applicationsByClan.computeIfAbsent(application.clanId(), k -> new ArrayList<>()).add(application);
            }
            plugin.getLogger().info("Loaded " + applications.size() + " clan applications.");
        })).thenCompose(v -> migrateLegacyBankMoneyAsync());
    }

    /**
     * One-time startup migration (§2): the old /clan bank ledger is gone, replaced by the chest's
     * money slot. For every loaded clan that hasn't already been migrated (chestMoney still 0),
     * pulls whatever balance the old bank had for the configured currency item into chestMoney.
     * Safe to run on every startup — migrateLegacyBankMoneyAsync clears the legacy row once read,
     * so there is nothing left to migrate on subsequent restarts.
     */
    private CompletableFuture<Void> migrateLegacyBankMoneyAsync() {
        String currencyItem = chestCurrencyItem();
        if (currencyItem == null || currencyItem.isBlank()) {
            return CompletableFuture.completedFuture(null);
        }

        // The legacy /clan bank ledger counted currencyItem items 1:1 as "money" — the old,
        // now-removed flat ItemsAdderEconomyService had no denominations. Chest money is now
        // expressed in LoveEconomy value units instead, so a migrated balance must be multiplied
        // by that coin's current value, or it silently deflates: e.g. 500 legacy gold_coin (worth
        // 500 under the old flat economy) would otherwise land as 500 value units — only 10 gold
        // coins' worth — since gold_coin is denominated at 50, not 1.
        long coinValue = LoveCore.service(LoveEconomy.class)
                .map(economy -> economy.denominations().stream()
                        .filter(d -> matchesCurrencyItem(d.itemId(), currencyItem))
                        .mapToLong(Denomination::value)
                        .findFirst()
                        .orElse(1L))
                .orElse(1L);

        List<CompletableFuture<Void>> migrations = new ArrayList<>();
        for (Clan clan : clansById.values()) {
            if (clan.chestMoney() > 0) {
                continue;
            }
            migrations.add(storage.migrateLegacyBankMoneyAsync(clan.id(), currencyItem).thenCompose(rawAmount -> {
                if (rawAmount <= 0) {
                    return CompletableFuture.completedFuture(null);
                }
                long temp;
                try {
                    temp = Math.multiplyExact(rawAmount, coinValue);
                } catch (ArithmeticException overflow) {
                    plugin.getLogger().warning("Legacy bank migration overflow for clan " + clan.id()
                            + " (" + rawAmount + "x " + currencyItem + " at " + coinValue + "/coin). Capped to Long.MAX_VALUE.");
                    temp = Long.MAX_VALUE;
                }
                long convertedAmount = temp;
                return plugin.supplySync(() -> {
                    clan.addChestMoney(convertedAmount);
                    plugin.getLogger().info("Migrated " + rawAmount + "x " + currencyItem + " (" + convertedAmount
                            + " value units at " + coinValue + "/coin) from the old clan bank into the chest for clan " + clan.id());
                    return null;
                }).thenCompose(v2 -> storage.updateClanChestMoney(clan.id(), clan.chestMoney()));
            }).exceptionally(t -> {
                plugin.getLogger().warning("Failed to migrate legacy bank money for clan " + clan.id() + ": " + t.getMessage());
                return null;
            }));
        }
        return CompletableFuture.allOf(migrations.toArray(new CompletableFuture[0]));
    }

    private boolean matchesCurrencyItem(String denominationItemId, String currencyItemId) {
        return shortItemId(denominationItemId).equalsIgnoreCase(shortItemId(currencyItemId));
    }

    private String shortItemId(String id) {
        int idx = id.indexOf(':');
        return idx >= 0 ? id.substring(idx + 1) : id;
    }

    /**
     * One-time startup migration: территории, заведённые до того, как LoveClaims стал
     * обязательным для клановых территорий (интеграция была выключена или недоступна на момент
     * захвата), не имеют {@code advancedClaimId} — а значит, и геометрии. Пытается довести
     * каждую такую территорию до нормального состояния тем же вызовом, которым обычно
     * заводится приват при захвате.
     *
     * <p>Если LoveClaims отказывает (например, участок с тех пор перекрыт чужим приватом) —
     * территория остаётся неиндексированной и предупреждение попадает в лог; клан её не теряет,
     * но она не участвует в войнах/осадах/защите, пока админ не разберётся вручную.</p>
     */
    public void migrateTerritoriesWithoutClaim() {
        if (!plugin.getAdvancedClaimsHook().enabled()) {
            return;
        }
        int migrated = 0;
        int failed = 0;
        for (Clan clan : clansById.values()) {
            for (ClanTerritory territory : List.copyOf(clan.territories())) {
                if (territory.advancedClaimId() != null) {
                    continue;
                }
                var attachment = plugin.getAdvancedClaimsHook().createOrAttachClaim(clan, territory);
                if (attachment.result() != AdvancedClaimsHook.AttachResult.CREATED) {
                    failed++;
                    plugin.getLogger().warning("Territory " + territory.id() + " of clan " + clan.id()
                            + " still has no LoveClaims claim after migration attempt (result: " + attachment.result() + ").");
                    continue;
                }
                ClanTerritory updated = territory.withAdvancedClaimId(attachment.claimId());
                clan.addTerritory(updated);
                indexTerritory(updated, clan.id());
                storage.saveTerritoryAsync(updated).exceptionally(t -> {
                    plugin.getLogger().warning("Failed to persist migrated territory " + updated.id() + ": " + t.getMessage());
                    return null;
                });
                migrated++;
            }
        }
        if (migrated > 0 || failed > 0) {
            plugin.getLogger().info("Territory-claim migration: " + migrated + " attached, " + failed + " still without a claim.");
        }
    }

    public Optional<Clan> getClanById(UUID clanId) {
        return Optional.ofNullable(clansById.get(clanId));
    }

    public Optional<Clan> getClanByTag(String tag) {
        if (tag == null) {
            return Optional.empty();
        }
        UUID id = clanByTag.get(normalizeTag(tag));
        return id == null ? Optional.empty() : getClanById(id);
    }

    public Optional<Clan> getPlayerClan(UUID playerId) {
        if (playerId == null) return Optional.empty();
        UUID clanId = clanByPlayer.get(playerId);
        return clanId == null ? Optional.empty() : getClanById(clanId);
    }

    public Optional<Clan> getClanAt(Location location) {
        if (location == null || location.getWorld() == null) {
            return Optional.empty();
        }

        if (plugin.getAdvancedClaimsHook().enabled()) {
            Optional<UUID> ownerId = plugin.getAdvancedClaimsHook().getClaimOwner(location);
            if (ownerId.isPresent()) {
                return getClanById(ownerId.get());
            }
        }

        return getClanAt(TerritoryKey.fromLocation(location));
    }

    public Optional<Clan> getClanAt(TerritoryKey key) {
        if (key == null) return Optional.empty();
        UUID clanId = clanByTerritory.get(key);
        return clanId == null ? Optional.empty() : getClanById(clanId);
    }

    public Collection<Clan> getAllClans() {
        return List.copyOf(clansById.values());
    }

    public List<ClanApplication> getClanApplications(UUID clanId) {
        if (clanId == null) return List.of();
        return List.copyOf(applicationsByClan.getOrDefault(clanId, List.of()));
    }

    public List<ClanInvite> getClanInvites(UUID clanId) {
        if (clanId == null) return List.of();
        long now = System.currentTimeMillis();
        return invitesByPlayer.values().stream()
                .flatMap(List::stream)
                .filter(invite -> invite.clanId().equals(clanId) && !invite.expired(now))
                .toList();
    }

    public List<ClanInvite> getPlayerInvites(UUID playerId) {
        if (playerId == null) return List.of();
        long now = System.currentTimeMillis();
        return invitesByPlayer.getOrDefault(playerId, List.of()).stream()
                .filter(invite -> !invite.expired(now))
                .toList();
    }

    public void removeInvite(UUID playerId, UUID clanId) {
        if (playerId == null || clanId == null) return;
        List<ClanInvite> invites = invitesByPlayer.get(playerId);
        if (invites != null) invites.removeIf(inv -> inv.clanId().equals(clanId));
    }

    /**
     * Withdraws a pending invitation of this clan before the invited player answers. Needs the same right as sending
     * invitations; fails with {@code clan.invite-missing} when it was answered or expired in the meantime.
     */
    public CompletableFuture<ClanInvite> cancelInviteAsync(Clan clan, UUID actorId, UUID invitedPlayerId) {
        if (clan == null || actorId == null || invitedPlayerId == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan, actor and invited player IDs cannot be null."));
        return plugin.supplySync(() -> {
            if (!clan.hasPermission(actorId, ClanPermission.INVITE)) {
                throw new IllegalStateException("general.no-permission");
            }
            long now = System.currentTimeMillis();
            List<ClanInvite> invites = invitesByPlayer.get(invitedPlayerId);
            ClanInvite invite = invites == null ? null : invites.stream()
                    .filter(inv -> inv.clanId().equals(clan.id()) && !inv.expired(now))
                    .findFirst()
                    .orElse(null);
            if (invite == null) {
                throw new IllegalStateException("clan.invite-missing");
            }
            invites.remove(invite);
            return invite;
        });
    }

    public CompletableFuture<Void> rejectApplicationSelfAsync(UUID clanId, UUID applicantId) {
        if (clanId == null || applicantId == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan ID and Applicant ID cannot be null."));
        return plugin.supplySync(() -> {
            List<ClanApplication> applications = applicationsByClan.computeIfAbsent(clanId, k -> new ArrayList<>());
            applications.removeIf(app -> app.applicantId().equals(applicantId));
            return null;
        }).thenCompose(v -> storage.deleteApplicationAsync(clanId, applicantId));
    }

    public Optional<Player> getOnlineLeader(Clan clan) {
        if (clan == null) return Optional.empty();
        return clan.leaderId().flatMap(id -> Optional.ofNullable(Bukkit.getPlayer(id)));
    }

    public Optional<Player> getOnlineGuardianOrLeader(Clan clan) {
        if (clan == null) return Optional.empty();
        Optional<Player> leader = getOnlineLeader(clan);
        if (leader.isPresent()) return leader;

        return clan.members().values().stream()
                .filter(member -> member.rank() == ClanRank.GUARDIAN)
                .map(member -> Bukkit.getPlayer(member.playerId()))
                .filter(Objects::nonNull)
                .findFirst();
    }

    // Возвращает всех онлайн-участников клана, у которых есть указанное право
    // (например, INVITE) — используется для рассылки уведомлений о заявках в клан.
    public List<Player> getOnlineMembersWithPermission(Clan clan, ClanPermission permission) {
        if (clan == null) return List.of();
        return clan.members().values().stream()
                .filter(member -> clan.hasPermission(member.playerId(), permission))
                .map(member -> Bukkit.getPlayer(member.playerId()))
                .filter(Objects::nonNull)
                .toList();
    }

    public ItemStack getClanHomeBanner(Clan clan) {
        if (clan == null) return new ItemStack(Material.AIR);
        return clanItemFactory.createCapitalBanner(clan.id(), clan.name());
    }

    public CompletableFuture<Clan> createClanAsync(String name, String tag, UUID founderId, boolean open) {
        return createClanAsync(name, tag, founderId, open, true);
    }

    public CompletableFuture<Clan> createClanAsync(String name, String tag, UUID founderId, boolean open, boolean giveCapitalBanner) {
        if (founderId == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Founder ID cannot be null."));
        return plugin.supplySync(() -> {
            validateName(name);
            validateTag(tag);
            if (getPlayerClan(founderId).isPresent()) {
                throw new IllegalStateException("clan.already-in-clan");
            }
            if (getClanByTag(tag).isPresent()) {
                throw new IllegalStateException("clan.tag-exists");
            }
            if (LoveCore.service(TaxOracle.class)
                    .map(oracle -> oracle.isGatedAction(founderId, TaxOracle.GatedAction.CLAN_CREATION))
                    .orElse(false)) {
                throw new IllegalStateException("clan.creation-blocked-politeness");
            }

            // Bypass mode lifts the founder's own creation cooldown and price (checked on the main thread, see supplySync).
            boolean founderBypass = LoveCore.bypassing(Bukkit.getPlayer(founderId));
            bypassedCreations.remove(founderId); // only the latest attempt counts
            chargedCreations.remove(founderId);
            long cooldownSeconds = plugin.getConfig().getLong("clans.creation-cooldown-seconds", 0L);
            if (cooldownSeconds > 0 && !founderBypass) {
                Long lastCreatedAt = creationCooldowns.get(founderId);
                if (lastCreatedAt != null) {
                    long remaining = (lastCreatedAt + cooldownSeconds * 1000L) - System.currentTimeMillis();
                    if (remaining > 0) {
                        throw new CreationCooldownException(remaining);
                    }
                }
            }

            Player founder = Bukkit.getPlayer(founderId);
            if (giveCapitalBanner && founder != null && clanItemFactory.hasExistingBanner(founder, "CAPITAL", null)) {
                throw new IllegalStateException("clan.founder-has-capital-banner");
            }

            // Плата за создание клана взимается в единой валюте экосистемы (LoveCore.LoveEconomy —
            // монеты ItemsAdder в инвентаре). creation-cost = 0 отключает плату. Проверяем наличие
            // средств до создания клана, списываем — уже после успешного создания, чтобы не забирать
            // предметы при отмене события/ошибке.
            long creationCost = MoneyConfig.getScaled(plugin.getConfig(), "clans.creation-cost", 0L);
            if (founderBypass && creationCost > 0) {
                // Remember that nothing was charged: a failed founding must not "refund" coins that were never taken.
                bypassedCreations.add(founderId);
                creationCost = 0L;
            }
            creationCost = NpcTax.apply(founderId, creationCost);
            boolean chargeCreationCost = creationCost > 0;
            Optional<LoveEconomy> creationEconomy = Optional.empty();
            if (chargeCreationCost) {
                if (founder == null) {
                    throw new IllegalStateException("general.players-only");
                }
                creationEconomy = LoveCore.service(LoveEconomy.class);
                if (creationEconomy.isEmpty()) {
                    throw new IllegalStateException("clan.creation-economy-unavailable");
                }
                if (!creationEconomy.get().has(founder, creationCost)) {
                    throw new IllegalStateException("clan.creation-insufficient-funds");
                }
            }

            Material emblem = Material.matchMaterial(plugin.getConfig().getString("clans.default-emblem", "WHITE_BANNER"));
            if (emblem == null) {
                emblem = Material.WHITE_BANNER;
            }
            Clan clan = Clan.create(UUID.randomUUID(), name, tag, plugin.getConfig().getString("clans.default-tag-color", "<gold>"), emblem,
                    founderId, plugin.getConfig().getInt("limits.base-chest-rows", 3), open);
            ClanCreateEvent event = new ClanCreateEvent(clan, founderId);
            Bukkit.getPluginManager().callEvent(event);
            if (event.isCancelled()) {
                throw new IllegalStateException("general.error");
            }

            // charge() is the authority, not the has() check above: ClanCreateEvent is synchronous, so a
            // listener may have spent the founder's coins since then. Charging before indexClan means a
            // failed charge leaves no clan behind that was created for free.
            if (chargeCreationCost && !creationEconomy.get().charge(founder, creationCost)) {
                throw new IllegalStateException("clan.creation-insufficient-funds");
            }
            if (chargeCreationCost) {
                chargedCreations.put(founderId, creationCost);
            }
            indexClan(clan);
            me.lovelace.loveclans.integration.AchievementsHook.unlock(founderId, "clan_founder");

            if (giveCapitalBanner && founder != null) {
                founder.getInventory().addItem(clanItemFactory.createCapitalBanner(clan.id(), clan.name()));
                plugin.getMessages().send(founder, "territory.banner-given");
            }

            return clan;
        }).thenCompose(clan -> storage.saveClanAsync(clan).thenApply(ignored -> {
            plugin.getHistoryManager().add(clan.id(), me.lovelace.loveclans.history.HistoryType.CLAN_CREATED,
                    clan.leaderId().orElse(null), Map.of("name", clan.name()));
            if (giveCapitalBanner) {
                markClanCreated(founderId);
            }
            return clan;
        }));
    }

    public CompletableFuture<Void> disbandClanAsync(Clan clan, UUID actorId) {
        if (clan == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Clan cannot be null."));
        return plugin.supplySync(() -> {
            if (actorId != null && !clan.hasPermission(actorId, ClanPermission.SETTINGS)) {
                throw new IllegalStateException("general.no-permission");
            }
            // Dissolving mid-conflict pays the opponent and wipes cooldowns; admins (actorId == null) may still do it.
            if (actorId != null && inAnyConflict(clan.id())) {
                throw new IllegalStateException("clan.disband-in-conflict");
            }
            plugin.getPeaceService().forget(clan.id());
            ClanDisbandEvent event = new ClanDisbandEvent(clan, actorId);
            Bukkit.getPluginManager().callEvent(event);
            if (event.isCancelled()) {
                throw new IllegalStateException("general.error");
            }
            for (UUID memberId : clan.members().keySet()) {
                Player player = Bukkit.getPlayer(memberId);
                if (player != null) {
                    player.closeInventory();
                    // important: the clan is gone. The title text (with subtitle) is duplicated to chat by LoveNotify.
                    plugin.getMessages().sendImportantTitle(player, "notification.disbanded-title", "notification.disbanded-subtitle",
                            Map.of("tag", clan.tag(), "color", clan.tagColor()));
                }
            }
            // Must run before unindexClan: it still needs to resolve this clan (and messages
            // its war/siege opponents) while it's a member of ClanManager's lookup maps.
            plugin.getWarManager().endActiveWarsInvolvingClan(clan.id());
            plugin.getSiegeManager().endActiveSiegesInvolvingClan(clan.id());
            plugin.getRaidManager().endActiveRaidsInvolvingClan(clan.id());
            // Unindex first: it reads the geometry from the claims deleted right below.
            unindexClan(clan);
            for (ClanTerritory territory : clan.territories()) {
                if (territory.advancedClaimId() != null) {
                    plugin.getAdvancedClaimsHook().deleteClaim(territory.advancedClaimId());
                }
            }
            applicationsByClan.remove(clan.id());
            plugin.getWarManager().purgeClan(clan.id());
            plugin.getSiegeManager().purgeClan(clan.id());
            plugin.getRaidManager().purgeClan(clan.id());
            plugin.getModifierManager().purgeClan(clan.id());
            plugin.getActivityManager().purgeClan(clan.id());
            plugin.getHistoryManager().purgeClan(clan.id());
            plugin.getRitualManager().purgeClan(clan.id());
            plugin.getContractManager().purgeClan(clan.id());
            plugin.getSpiritManager().purgeClan(clan.id());
            return null;
        }).thenCompose(ignored -> deleteClanRecords(clan.id()).thenCompose(v -> storage.deleteAllApplicationsForClanAsync(clan.id())));
    }

    public CompletableFuture<ClanInvite> invitePlayerAsync(Clan clan, UUID inviterId, UUID invitedPlayerId) {
        if (clan == null || inviterId == null || invitedPlayerId == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan and player IDs cannot be null."));
        return plugin.supplySync(() -> {
            if (!clan.hasPermission(inviterId, ClanPermission.INVITE)) {
                throw new IllegalStateException("general.no-permission");
            }
            if (inAnyConflict(clan.id())) {
                throw new IllegalStateException("gui.capital.war-blocked");
            }
            if (clan.hasMember(invitedPlayerId) || getPlayerClan(invitedPlayerId).isPresent()) {
                throw new IllegalStateException("clan.already-in-clan");
            }
            if (isClanFull(clan)) {
                throw new IllegalStateException("clan.member-limit-reached");
            }
            if (!plugin.getPlayerPreferencesManager().isInvitesEnabled(invitedPlayerId)) {
                throw new IllegalStateException("clan.invites-disabled");
            }
            long expiresAt = System.currentTimeMillis() + plugin.getConfig().getLong("clans.invite-expire-seconds", 120L) * 1000L;
            ClanInvite invite = new ClanInvite(clan.id(), invitedPlayerId, inviterId, expiresAt);
            invitesByPlayer.computeIfAbsent(invitedPlayerId, ignored -> new ArrayList<>()).removeIf(old -> old.clanId().equals(clan.id()) || old.expired(System.currentTimeMillis()));
            invitesByPlayer.computeIfAbsent(invitedPlayerId, ignored -> new ArrayList<>()).add(invite);
            return invite;
        });
    }

    public List<ClanInvite> getPendingInvitesForPlayer(UUID playerId) {
        if (playerId == null) return List.of();
        long now = System.currentTimeMillis();
        List<ClanInvite> invites = invitesByPlayer.getOrDefault(playerId, List.of());
        return invites.stream().filter(i -> !i.expired(now)).toList();
    }

    public CompletableFuture<Clan> acceptInviteAsync(UUID playerId, String tag) {
        if (playerId == null || tag == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Player ID and tag cannot be null."));
        return plugin.supplySync(() -> {
            Clan clan = getClanByTag(tag).orElseThrow(() -> new IllegalStateException("clan.invite-missing"));
            if (clan.isRecognized() && isPolitenessTooLowForRecognizedClan(playerId)) {
                throw new IllegalStateException("clan.recognized-join-blocked-politeness");
            }
            List<ClanInvite> invites = invitesByPlayer.getOrDefault(playerId, List.of());
            long now = System.currentTimeMillis();
            ClanInvite invite = invites.stream()
                    .filter(candidate -> candidate.clanId().equals(clan.id()) && !candidate.expired(now))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("clan.invite-missing"));
            invites.remove(invite);
            return clan;
        }).thenCompose(clan -> addMemberAsync(clan, playerId, ClanRank.RECRUIT));
    }

    public CompletableFuture<ClanApplication> applyToClanAsync(Clan clan, UUID applicantId) {
        if (clan == null || applicantId == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan and applicant ID cannot be null."));
        return plugin.supplySync(() -> {
            if (getPlayerClan(applicantId).isPresent()) {
                throw new IllegalStateException("clan.already-in-clan");
            }
            if (isClanFull(clan)) {
                throw new IllegalStateException("clan.member-limit-reached");
            }
            List<ClanApplication> applications = applicationsByClan.computeIfAbsent(clan.id(), ignored -> new ArrayList<>());
            boolean alreadyApplied = applications.stream().anyMatch(app -> app.applicantId().equals(applicantId));
            if (alreadyApplied) {
                throw new IllegalStateException("clan.already-applied");
            }

            ClanApplication application = new ClanApplication(clan.id(), applicantId, System.currentTimeMillis());
            applications.add(application);
            return application;
        }).thenCompose(application -> storage.saveApplicationAsync(application).thenApply(ignored -> application));
    }

    public CompletableFuture<Clan> acceptApplicationAsync(Clan clan, UUID actorId, UUID applicantId) {
        if (clan == null || actorId == null || applicantId == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan, actor and applicant IDs cannot be null."));
        return plugin.supplySync(() -> {
            if (!clan.hasPermission(actorId, ClanPermission.INVITE)) {
                throw new IllegalStateException("general.no-permission");
            }
            if (inAnyConflict(clan.id())) {
                throw new IllegalStateException("gui.capital.war-blocked");
            }
            if (clan.isRecognized() && isPolitenessTooLowForRecognizedClan(applicantId)) {
                throw new IllegalStateException("clan.recognized-join-blocked-politeness");
            }
            List<ClanApplication> applications = applicationsByClan.computeIfAbsent(clan.id(), ignored -> new ArrayList<>());
            ClanApplication application = applications.stream()
                    .filter(app -> app.applicantId().equals(applicantId))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("clan.application-not-found"));
            if (getPlayerClan(applicantId).isPresent()) {
                // 2026-10-20: the applicant joined a clan some other way while the application was pending. Such a
                // leftover can never be accepted, so drop it (memory and DB) instead of keeping it in the list forever.
                applications.remove(application);
                storage.deleteApplicationAsync(clan.id(), applicantId);
                throw new IllegalStateException("clan.application-stale");
            }
            applications.remove(application);
            return clan;
        }).thenCompose(c -> addMemberAsync(c, applicantId, ClanRank.RECRUIT)
                .thenCompose(updatedClan -> storage.deleteApplicationAsync(c.id(), applicantId).thenApply(v -> updatedClan)));
    }

    public CompletableFuture<Void> rejectApplicationAsync(Clan clan, UUID actorId, UUID applicantId) {
        if (clan == null || actorId == null || applicantId == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan, actor and applicant IDs cannot be null."));
        return plugin.supplySync(() -> {
            if (!clan.hasPermission(actorId, ClanPermission.INVITE)) {
                throw new IllegalStateException("general.no-permission");
            }
            List<ClanApplication> applications = applicationsByClan.computeIfAbsent(clan.id(), ignored -> new ArrayList<>());
            ClanApplication application = applications.stream()
                    .filter(app -> app.applicantId().equals(applicantId))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("clan.application-not-found"));
            applications.remove(application);
            return null;
        }).thenCompose(v -> storage.deleteApplicationAsync(clan.id(), applicantId));
    }

    public CompletableFuture<Clan> addMemberAsync(Clan clan, UUID playerId, ClanRank rank) {
        if (clan == null || playerId == null || rank == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan, player ID and rank cannot be null."));
        return plugin.supplySync(() -> {
            if (getPlayerClan(playerId).isPresent()) {
                throw new IllegalStateException("clan.already-in-clan");
            }
            if (isClanFull(clan)) {
                throw new IllegalStateException("clan.member-limit-reached");
            }
            Long cooldownEnd = rejoinCooldowns.getOrDefault(playerId, Map.of()).get(clan.id());
            if (cooldownEnd != null && cooldownEnd > System.currentTimeMillis()
                    && !LoveCore.bypassing(Bukkit.getPlayer(playerId))) {
                throw new IllegalStateException("clan.rejoin-cooldown");
            }
            clan.addMember(playerId, rank);
            ClanMember member = clan.member(playerId).orElseThrow();
            clanByPlayer.put(playerId, clan.id());
            // A member has no use for pending applications or invitations; left behind they only fail later with
            // "already in a clan" when someone tries to accept them.
            invitesByPlayer.remove(playerId);
            for (var entry : applicationsByClan.entrySet()) {
                if (entry.getValue().removeIf(app -> app.applicantId().equals(playerId))) {
                    storage.deleteApplicationAsync(entry.getKey(), playerId);
                }
            }
            Bukkit.getPluginManager().callEvent(new ClanMemberJoinEvent(clan, member));

            OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayer(playerId);
            for (ClanTerritory territory : clan.territories()) {
                if (territory.advancedClaimId() != null) {
                    plugin.getAdvancedClaimsHook().findClaim(territory.advancedClaimId()).ifPresent(claimObject ->
                            plugin.getAdvancedClaimsHook().updatePlayerTrust(claimObject, offlinePlayer, rank));
                }
            }

            String playerName = Bukkit.getOfflinePlayer(playerId).getName();
            if (playerName == null) playerName = playerId.toString();
            for (UUID memberId : clan.members().keySet()) {
                Player clanMember = Bukkit.getPlayer(memberId);
                if (clanMember != null) {
                    plugin.getMessages().send(clanMember, "clan.joined-broadcast", Map.of("player", playerName, "rank", member.rank().displayName()));
                }
            }

            return clan;
        }).thenCompose(saved -> storage.saveMemberAsync(saved.id(), saved.member(playerId).orElseThrow())
                .thenCompose(ignored -> recalculateInfluenceAsync(saved)));
    }

    public CompletableFuture<Void> removeMemberAsync(Clan clan, UUID actorId, UUID playerId, boolean kicked) {
        if (clan == null || playerId == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan and player ID cannot be null."));
        return plugin.supplySync(() -> {
            if (kicked && (actorId == null || !clan.hasPermission(actorId, ClanPermission.KICK))) {
                throw new IllegalStateException("general.no-permission");
            }
            ClanMember target = clan.member(playerId).orElseThrow(() -> new IllegalStateException("clan.not-in-clan"));
            if (kicked) {
                ClanMember actor = clan.member(actorId).orElseThrow(() -> new IllegalStateException("clan.not-in-clan"));
                if (!actor.rank().canManage(target.rank())) {
                    throw new IllegalStateException("clan.rank-too-low");
                }
            }
            if (target.rank() == ClanRank.LEADER && clan.members().size() > 1) {
                throw new IllegalStateException("clan.not-leader");
            }
            long cooldownSeconds = plugin.getConfig().getLong("clans.rejoin-cooldown-seconds", 3600L);
            if (cooldownSeconds > 0) {
                long now = System.currentTimeMillis();
                // Drop expired cooldowns so the map does not keep an entry for every player who ever left a clan.
                rejoinCooldowns.values().removeIf(perClan -> {
                    perClan.values().removeIf(until -> until <= now);
                    return perClan.isEmpty();
                });
                rejoinCooldowns.computeIfAbsent(playerId, ignored -> new ConcurrentHashMap<>())
                        .put(clan.id(), now + cooldownSeconds * 1000L);
            }
            ClanRank departedRank = target.rank();
            String departedName = Bukkit.getOfflinePlayer(playerId).getName();
            if (departedName == null) departedName = playerId.toString();
            clan.removeMember(playerId);
            clanByPlayer.remove(playerId);
            Player leaver = Bukkit.getPlayer(playerId);
            if (leaver != null) {
                // A former member must not keep the raid bar or the raid compass of the clan he just left
                plugin.getRaidManager().detachPlayer(leaver);
            }

            OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayer(playerId);
            for (ClanTerritory territory : clan.territories()) {
                if (territory.advancedClaimId() != null) {
                    plugin.getAdvancedClaimsHook().findClaim(territory.advancedClaimId()).ifPresent(claimObject ->
                            plugin.getAdvancedClaimsHook().removePlayerTrust(claimObject, offlinePlayer));
                }
            }

            // Симметрично clan.joined-broadcast — оповещаем оставшихся участников об уходе
            // (добровольном или по кику), с тем же форматом "Роль Ник вошёл/вышел".
            for (UUID memberId : clan.members().keySet()) {
                Player clanMember = Bukkit.getPlayer(memberId);
                if (clanMember != null) {
                    plugin.getMessages().send(clanMember, "clan.left-broadcast", Map.of("player", departedName, "rank", departedRank.displayName()));
                }
            }

            Bukkit.getPluginManager().callEvent(new ClanMemberLeaveEvent(clan, playerId, kicked));
            if (kicked) {
                Player targetPlayer = Bukkit.getPlayer(playerId);
                if (targetPlayer != null) {
                    // important: loss of membership. The title text (with subtitle) is duplicated to chat by LoveNotify.
                    plugin.getMessages().sendImportantTitle(targetPlayer, "notification.kicked-title", "notification.kicked-subtitle",
                            Map.of("tag", clan.tag(), "color", clan.tagColor()));
                }
            }
            if (clan.members().isEmpty()) {
                unindexClan(clan);
                for (ClanTerritory territory : clan.territories()) {
                    plugin.getAdvancedClaimsHook().deleteClaim(territory.advancedClaimId());
                }
                applicationsByClan.remove(clan.id());
            }
            return clan.members().isEmpty();
        }).thenCompose(empty -> {
            if (empty) {
                return deleteClanRecords(clan.id()).thenCompose(v -> storage.deleteAllApplicationsForClanAsync(clan.id()));
            }
            return storage.deleteMemberAsync(clan.id(), playerId)
                    .thenCompose(ignored -> recalculateInfluenceAsync(clan))
                    .<Void>thenApply(ignored -> null);
        });
    }

    public CompletableFuture<Clan> setRankAsync(Clan clan, UUID actorId, UUID playerId, ClanRank rank) {
        if (clan == null || actorId == null || playerId == null || rank == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan, actor, player and rank cannot be null."));
        return plugin.supplySync(() -> {
            if (!clan.hasPermission(actorId, ClanPermission.KICK)) {
                throw new IllegalStateException("general.no-permission");
            }
            ClanMember target = clan.member(playerId).orElseThrow(() -> new IllegalStateException("clan.not-in-clan"));
            if (target.rank() == ClanRank.LEADER || rank == ClanRank.LEADER) {
                throw new IllegalStateException("clan.not-leader");
            }
            ClanRank oldRank = target.rank();
            clan.setRank(playerId, rank);
            Bukkit.getPluginManager().callEvent(new ClanRankChangeEvent(clan, playerId, oldRank, rank));

            OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayer(playerId);
            for (ClanTerritory territory : clan.territories()) {
                if (territory.advancedClaimId() != null) {
                    plugin.getAdvancedClaimsHook().findClaim(territory.advancedClaimId()).ifPresent(claimObject ->
                            plugin.getAdvancedClaimsHook().updatePlayerTrust(claimObject, offlinePlayer, rank));
                }
            }

            String playerName = Bukkit.getOfflinePlayer(playerId).getName();
            if (playerName == null) playerName = playerId.toString();
            for (UUID memberId : clan.members().keySet()) {
                Player clanMember = Bukkit.getPlayer(memberId);
                if (clanMember != null) {
                    plugin.getMessages().send(clanMember, "clan.rank-changed-broadcast", Map.of("player", playerName, "rank", rank.displayName()));
                }
            }

            return clan;
        }).thenCompose(saved -> storage.saveMemberAsync(saved.id(), saved.member(playerId).orElseThrow()).thenApply(ignored -> saved));
    }

    public CompletableFuture<Void> transferLeadershipAsync(Clan clan, UUID actorId, UUID newLeaderId) {
        if (clan == null || actorId == null || newLeaderId == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan, actor and new leader IDs cannot be null."));
        return plugin.supplySync(() -> {
            if (!clan.hasPermission(actorId, ClanPermission.SETTINGS)) {
                throw new IllegalStateException("general.no-permission");
            }
            // Передача лидерства запрещена, если у клана ещё не установлена клановая территория —
            // без неё клан считается не до конца сформированным.
            if (clan.getCapitalTerritory().isEmpty()) {
                throw new IllegalStateException("clan.transfer-requires-capital");
            }
            clan.member(newLeaderId).orElseThrow(() -> new IllegalStateException("clan.not-in-clan"));
            clan.setRank(actorId, ClanRank.GUARDIAN);
            clan.setRank(newLeaderId, ClanRank.LEADER);
            Bukkit.getPluginManager().callEvent(new ClanRankChangeEvent(clan, newLeaderId, ClanRank.RECRUIT, ClanRank.LEADER));
            Bukkit.getPluginManager().callEvent(new me.lovelace.loveclans.api.events.ClanLeaderChangeEvent(clan, actorId, newLeaderId));

            OfflinePlayer oldLeaderPlayer = Bukkit.getOfflinePlayer(actorId);
            OfflinePlayer newLeaderPlayer = Bukkit.getOfflinePlayer(newLeaderId);
            for (ClanTerritory territory : clan.territories()) {
                if (territory.advancedClaimId() != null) {
                    plugin.getAdvancedClaimsHook().findClaim(territory.advancedClaimId()).ifPresent(claimObject -> {
                        plugin.getAdvancedClaimsHook().updatePlayerTrust(claimObject, oldLeaderPlayer, ClanRank.GUARDIAN);
                        plugin.getAdvancedClaimsHook().updatePlayerTrust(claimObject, newLeaderPlayer, ClanRank.LEADER);
                    });
                }
            }

            String newLeaderName = Bukkit.getOfflinePlayer(newLeaderId).getName();
            if (newLeaderName == null) newLeaderName = newLeaderId.toString();
            for (UUID memberId : clan.members().keySet()) {
                Player clanMember = Bukkit.getPlayer(memberId);
                if (clanMember != null) {
                    plugin.getMessages().send(clanMember, "clan.leadership-transferred-broadcast", Map.of("player", newLeaderName));
                }
            }

            return null;
        }).thenCompose(c -> storage.saveMemberAsync(clan.id(), clan.member(actorId).orElseThrow())
                .thenCompose(v -> storage.saveMemberAsync(clan.id(), clan.member(newLeaderId).orElseThrow())));
    }

    public CompletableFuture<Clan> changeTagColorAsync(Clan clan, UUID actorId, String colorTag) {
        if (clan == null || actorId == null || colorTag == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan, actor ID and color tag cannot be null."));
        return plugin.supplySync(() -> {
            if (!clan.hasPermission(actorId, ClanPermission.SETTINGS)) {
                throw new IllegalStateException("general.no-permission");
            }
            clan.setTagColor(colorTag);
            return clan;
        }).thenCompose(updatedClan -> storage.updateClanTagColor(updatedClan.id(), updatedClan.tagColor()).thenApply(ignored -> updatedClan))
                .thenCompose(this::refreshClanClaimOwnerName);
    }

    /**
     * Обновляет отображаемое имя клана-владельца в LoveClaims после любого изменения, влияющего
     * на него (имя, тег, цвет тега). storage.updateClan* завершается на потоке экзекьютора БД,
     * а не на основном - поэтому здесь явный переход через runSync перед обращением к интеграции.
     */
    private CompletableFuture<Clan> refreshClanClaimOwnerName(Clan updatedClan) {
        return plugin.runSync(() -> plugin.getAdvancedClaimsHook().updateClanOwnerDisplayName(updatedClan))
                .thenApply(ignored -> updatedClan);
    }

    public CompletableFuture<Clan> renameClanAsync(Clan clan, UUID actorId, String newName) {
        if (clan == null || actorId == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan and actor ID cannot be null."));
        return plugin.supplySync(() -> {
            if (!clan.hasPermission(actorId, ClanPermission.SETTINGS)) {
                throw new IllegalStateException("general.no-permission");
            }
            validateName(newName);
            clan.setName(newName);
            return clan;
        }).thenCompose(updatedClan -> storage.updateClanName(updatedClan.id(), updatedClan.name()).thenApply(ignored -> updatedClan))
                .thenCompose(this::refreshClanClaimOwnerName);
    }

    public CompletableFuture<Clan> changeClanTagAsync(Clan clan, UUID actorId, String newTag) {
        if (clan == null || actorId == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan and actor ID cannot be null."));
        return plugin.supplySync(() -> {
            if (!clan.hasPermission(actorId, ClanPermission.SETTINGS)) {
                throw new IllegalStateException("general.no-permission");
            }
            validateTag(newTag);
            Optional<Clan> existing = getClanByTag(newTag);
            if (existing.isPresent() && !existing.get().id().equals(clan.id())) {
                throw new IllegalStateException("clan.tag-exists");
            }
            String oldTag = normalizeTag(clan.tag());
            clan.setTag(newTag);
            clanByTag.remove(oldTag);
            clanByTag.put(normalizeTag(clan.tag()), clan.id());
            return clan;
        }).thenCompose(updatedClan -> storage.updateClanTag(updatedClan.id(), updatedClan.tag()).thenApply(ignored -> updatedClan))
                .thenCompose(this::refreshClanClaimOwnerName);
    }

    /**
     * Recolours a placed banner block. setType() alone drops the tile entity, and with it the clan PDC tags
     * (clan id, banner type...) that make the block protected: the recoloured banner became an ordinary,
     * breakable one. The tags and the rotation are carried over to the new block.
     */
    private void swapBannerKeepingClanData(org.bukkit.block.Block block, Material newEmblem) {
        org.bukkit.persistence.PersistentDataContainer saved = null;
        if (block.getState() instanceof org.bukkit.block.Banner oldBanner) {
            saved = oldBanner.getPersistentDataContainer().getAdapterContext().newPersistentDataContainer();
            oldBanner.getPersistentDataContainer().copyTo(saved, true);
        }
        org.bukkit.block.data.BlockData old = block.getBlockData();
        block.setType(newEmblem, false);
        if (old instanceof org.bukkit.block.data.Rotatable oldRot
                && block.getBlockData() instanceof org.bukkit.block.data.Rotatable newRot) {
            newRot.setRotation(oldRot.getRotation());
            block.setBlockData(newRot, false);
        }
        if (saved != null && block.getState() instanceof org.bukkit.block.Banner newBanner) {
            saved.copyTo(newBanner.getPersistentDataContainer(), true);
            newBanner.update(true, false);
        }
    }

    public CompletableFuture<Clan> changeClanEmblemAsync(Clan clan, UUID actorId, Material newEmblem) {
        if (clan == null || actorId == null || newEmblem == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan, actor ID and emblem cannot be null."));
        return plugin.supplySync(() -> {
            if (!clan.hasPermission(actorId, ClanPermission.SETTINGS)) {
                throw new IllegalStateException("gui.settings.change-banner.invalid-item");
            }
            if (!newEmblem.toString().endsWith("_BANNER")) {
                throw new IllegalStateException("gui.settings.change-banner.invalid-item");
            }
            clan.setEmblem(newEmblem);

            plugin.getServer().getScheduler().runTask(plugin, () -> {
                for (ClanTerritory territory : clan.territories()) {
                    if (territory.bannerX() != null && territory.bannerY() != null && territory.bannerZ() != null) {
                        World world = Bukkit.getWorld(territory.key().world());
                        if (world != null) {
                            org.bukkit.block.Block block = world.getBlockAt(territory.bannerX(), territory.bannerY(), territory.bannerZ());
                            if (block.getType().toString().endsWith("_BANNER")) {
                                swapBannerKeepingClanData(block, newEmblem);
                            }
                        }
                    }
                }
            });

            return clan;
        }).thenCompose(updatedClan -> storage.updateClanEmblem(updatedClan.id(), updatedClan.emblem()).thenApply(ignored -> updatedClan));
    }

    public CompletableFuture<Clan> setClanOpenStatusAsync(Clan clan, UUID actorId, boolean open) {
        if (clan == null || actorId == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan and actor ID cannot be null."));
        return plugin.supplySync(() -> {
            if (!clan.hasPermission(actorId, ClanPermission.SETTINGS)) {
                throw new IllegalStateException("general.no-permission");
            }
            clan.setOpen(open);
            return clan;
        }).thenCompose(updatedClan -> storage.updateClanOpenStatus(updatedClan.id(), updatedClan.isOpen()).thenApply(ignored -> updatedClan));
    }

    public CompletableFuture<ClanTerritory> updateTerritoryAsync(Clan clan, ClanTerritory territory) {
        if (clan == null || territory == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan and territory cannot be null."));
        return plugin.supplySync(() -> {
            clan.addTerritory(territory);
            return territory;
        }).thenCompose(updated -> storage.saveTerritoryAsync(updated).thenApply(ignored -> updated));
    }

    public CompletableFuture<Boolean> claimTerritoryAsync(Clan clan, Location location, Player actor, String bannerType) {
        if (clan == null || location == null || actor == null || bannerType == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan, location, actor and banner type cannot be null."));
        return plugin.supplySync(() -> {
            if (!clan.hasPermission(actor.getUniqueId(), ClanPermission.CLAIM)) {
                throw new IllegalStateException("general.no-permission");
            }

            if (pendingClaims.containsKey(actor.getUniqueId())) {
                confirmPendingClaim(actor, location);
                return true;
            } else {
                return initiateClaimConfirmation(actor, clan, location, bannerType);
            }
        });
    }

    public boolean initiateClaimConfirmation(Player player, Clan clan, Location location, String bannerType) {
        if (!plugin.getAdvancedClaimsHook().enabled()) {
            plugin.getMessages().send(player, "territory.advancedclaims-disabled");
            return false;
        }

        if (location.getWorld().getEnvironment() != World.Environment.NORMAL) {
            plugin.getMessages().send(player, "territory.invalid-world");
            return false;
        }

        Location spawnLoc = location.getWorld().getSpawnLocation();
        int spawnProtectionRadius = plugin.getConfig().getInt("limits.spawn-protection-radius", 500);
        if (spawnLoc.distance(location) < spawnProtectionRadius) {
            plugin.getMessages().send(player, "territory.too-close-to-spawn");
            return false;
        }

        if (clan.territories().size() >= maxTerritories(clan)) {
            plugin.getMessages().send(player, "territory.limit-reached");
            return false;
        }

        TerritoryKey key = TerritoryKey.fromLocation(location);

        if (getClanAt(key).isPresent()) {
            plugin.getMessages().send(player, "territory.already-claimed");
            return false;
        }

        if (plugin.getAdvancedClaimsHook().isClaimed(location)) {
            plugin.getMessages().send(player, "territory.already-claimed-by-advancedclaims");
            return false;
        }

        BoundingBox visualizationBox = AdvancedClaimsHook.computeTerritoryBounds(
                plugin, location.getBlockX(), location.getBlockY(), location.getBlockZ(), location.getWorld());

        PendingClaim pendingClaim = new PendingClaim(player.getUniqueId(), clan, location, bannerType, visualizationBox);
        pendingClaims.put(player.getUniqueId(), pendingClaim);

        long borderDuration = plugin.getConfig().getLong("integration.advanced-claims.border-display-ticks", 100L);
        plugin.getAdvancedClaimsHook().showClaimBorder(player, visualizationBox, borderDuration);

        plugin.getMessages().send(player, "territory.claim-confirm-chat");
        plugin.getMessages().sendTitle(player, "territory.claim-confirm-title", "territory.claim-confirm-subtitle", Map.of());

        return true;
    }

    public CompletableFuture<ClanTerritory> confirmPendingClaim(Player player, Location location) {
        PendingClaim pendingClaim = pendingClaims.remove(player.getUniqueId());
        if (pendingClaim == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("territory.claim-no-pending"));
        }

        if (!pendingClaim.location().getBlock().equals(location.getBlock())) {
            plugin.getAdvancedClaimsHook().hideClaimBorder(player);
            return CompletableFuture.failedFuture(new IllegalStateException("territory.claim-location-mismatch"));
        }

        Clan clan = pendingClaim.clan();
        String bannerType = pendingClaim.bannerType();
        ItemStack bannerItem = clanItemFactory.createBannerByType(bannerType, clan.id(), clan.name());

        return claimTerritoryNow(clan, location, player, bannerType).thenApply(savedTerritory -> {
            plugin.runSync(() -> {
                placeClanBannerBlock(location, bannerItem.getType(), bannerType, clan.id());
                consumeBannerFromInventory(player, bannerType, clan.id(), bannerItem);
                plugin.getAdvancedClaimsHook().hideClaimBorder(player);
                plugin.getMessages().send(player, "territory.claimed-success", Map.of("clan", clan.name(), "tag", clan.tag(), "color", clan.tagColor()));
                addExperienceAsync(clan, plugin.getConfig().getLong("leveling.territory-claim-exp", 150L));
            });
            return savedTerritory;
        }).exceptionally(ex -> {
            plugin.runSync(() -> {
                plugin.sendOperationError(player, ex);
                plugin.getAdvancedClaimsHook().hideClaimBorder(player);
            });
            return null;
        });
    }

    public PendingClaim getPendingClaim(UUID playerId) {
        return pendingClaims.get(playerId);
    }

    public void clearCreationCooldown(UUID playerId) {
        if (playerId != null) {
            creationCooldowns.remove(playerId);
        }
    }

    public void markClanCreated(UUID founderId) {
        long cooldownSeconds = plugin.getConfig().getLong("clans.creation-cooldown-seconds", 0L);
        if (cooldownSeconds <= 0L || founderId == null) {
            return;
        }
        long now = System.currentTimeMillis();
        long windowMs = cooldownSeconds * 1000L;
        creationCooldowns.values().removeIf(createdAt -> now - createdAt >= windowMs);
        creationCooldowns.put(founderId, now);
    }

    public Optional<Long> getCreationCooldownRemaining(UUID founderId) {
        if (founderId == null) return Optional.empty();
        if (LoveCore.bypassing(Bukkit.getPlayer(founderId))) return Optional.empty();
        long cooldownSeconds = plugin.getConfig().getLong("clans.creation-cooldown-seconds", 0L);
        if (cooldownSeconds <= 0) return Optional.empty();
        Long lastCreatedAt = creationCooldowns.get(founderId);
        if (lastCreatedAt == null) return Optional.empty();
        long remaining = (lastCreatedAt + cooldownSeconds * 1000L) - System.currentTimeMillis();
        return remaining > 0 ? Optional.of(remaining) : Optional.empty();
    }

    public Optional<FoundationSession> getFoundationSession(UUID playerId) {
        if (playerId == null) return Optional.empty();
        FoundationSession session = foundationSessions.get(playerId);
        if (session != null && session.isExpired(10 * 60 * 1000L)) {
            foundationSessions.remove(playerId);
            return Optional.empty();
        }
        return Optional.ofNullable(session);
    }

    public void startFoundationData(UUID playerId, String name, String tag, boolean open) {
        foundationSessions.put(playerId, new FoundationSession(playerId, name, tag, open, null, FoundationPhase.DATA_READY, System.currentTimeMillis()));
    }

    public void updateFoundationSession(FoundationSession session) {
        if (session != null) {
            foundationSessions.put(session.playerId(), session);
        }
    }

    public void clearFoundationSession(UUID playerId) {
        if (playerId != null) {
            foundationSessions.remove(playerId);
        }
    }

    public boolean hasFoundationSession(UUID playerId) {
        return getFoundationSession(playerId).isPresent();
    }

    public boolean isCreationBanner(ItemStack stack) {
        return stack != null && clanItemFactory.isClanCreationBanner(stack);
    }

    public boolean takeCreationBanner(Player player) {
        if (player == null) return false;
        ItemStack mainHand = player.getInventory().getItemInMainHand();
        if (clanItemFactory.isClanCreationBanner(mainHand)) {
            int amount = mainHand.getAmount();
            if (amount > 1) {
                mainHand.setAmount(amount - 1);
            } else {
                player.getInventory().setItemInMainHand(null);
            }
            return true;
        }
        ItemStack offHand = player.getInventory().getItemInOffHand();
        if (clanItemFactory.isClanCreationBanner(offHand)) {
            int amount = offHand.getAmount();
            if (amount > 1) {
                offHand.setAmount(amount - 1);
            } else {
                player.getInventory().setItemInOffHand(null);
            }
            return true;
        }
        ItemStack[] contents = player.getInventory().getContents();
        for (int i = 0; i < contents.length; i++) {
            ItemStack stack = contents[i];
            if (stack != null && clanItemFactory.isClanCreationBanner(stack)) {
                int amount = stack.getAmount();
                if (amount > 1) {
                    stack.setAmount(amount - 1);
                } else {
                    player.getInventory().setItem(i, null);
                }
                return true;
            }
        }
        return false;
    }

    /**
     * Выполняет финальное основание клана: создание клана, регистрация привата столицы в LoveClaims,
     * установка спавна и баннера, начисление опыта. При любой ошибке выполняется бесшумный откат,
     * снятие cooldown, возврат знамени и отображение границ чужого привата.
     */
    public CompletableFuture<Void> commitFoundation(Player player, FoundationSession session, Location bannerLocation) {
        java.util.concurrent.atomic.AtomicReference<Clan> createdRef = new java.util.concurrent.atomic.AtomicReference<>();
        return createClanAsync(session.name(), session.tag(), player.getUniqueId(), session.open(), false)
                .thenCompose(created -> {
                    createdRef.set(created);
                    return plugin.supplySync(() -> created)
                            .thenCompose(clan -> claimCapitalNow(clan, bannerLocation, player));
                })
                .whenComplete((territory, error) -> plugin.runSync(() -> {
                    try {
                        Clan created = createdRef.get();
                        if (error == null && territory != null && created != null) {
                            placeClanBannerBlock(bannerLocation, Material.RED_BANNER, "CAPITAL", created.id());
                            addExperienceAsync(created,
                                    plugin.getConfig().getLong("leveling.territory-claim-exp", 150L));
                            markClanCreated(player.getUniqueId());
                            bypassedCreations.remove(player.getUniqueId());
                            clearFoundationSession(player.getUniqueId());
                            plugin.getAdvancedClaimsHook().hideClaimBorder(player);
                            plugin.getMessages().send(player, "gui.banner-create.success",
                                    Map.of("tag", created.tag(), "name", created.name(), "color", created.tagColor()));
                            plugin.getGuiManager().openMain(player, created);
                            return;
                        }
                        if (created != null) {
                            deleteClanSilentlyAsync(created).exceptionally(t -> {
                                plugin.getLogger().warning("Failed to roll back clan " + created.id() + ": " + t.getMessage());
                                return null;
                            });
                            clearCreationCooldown(player.getUniqueId());
                            refundCreationCost(player);
                        }
                        for (ItemStack extra : player.getInventory()
                                .addItem(clanItemFactory.createClanCreationBanner()).values()) {
                            player.getWorld().dropItemNaturally(player.getLocation(), extra);
                        }
                        World world = bannerLocation.getWorld();
                        BoundingBox box = AdvancedClaimsHook.computeTerritoryBounds(plugin, bannerLocation.getBlockX(), bannerLocation.getBlockY(), bannerLocation.getBlockZ(), world);
                        long previewTicks = plugin.getConfig().getLong("integration.advanced-claims.preview-display-ticks", 300L);
                        plugin.getAdvancedClaimsHook().showClaimBorder(player, box, previewTicks);
                        plugin.getAdvancedClaimsHook().findOverlappingClaim(world, box).ifPresent(c -> {
                            plugin.getAdvancedClaimsHook().showClaimBorder(player, c.getBoundingBox(), previewTicks, c.getId());
                        });
                        Throwable root = error != null ? (error.getCause() != null ? error.getCause() : error) : null;
                        plugin.sendOperationError(player, root != null ? root : new IllegalStateException("territory.overlaps-claim"));
                    } finally {
                        endCreation(player.getUniqueId());
                    }
                })).thenApply(territory -> null);
    }

    /** A queued refund carries the charged amount after a colon; rows queued before that fall back to the current fee. */
    private void refundQueuedCreationCost(Player player, String kind) {
        int colon = kind.indexOf(':');
        if (colon < 0) {
            refundCreationCost(player);
        } else {
            refundCreationCost(player, Long.parseLong(kind.substring(colon + 1)));
        }
    }

    private void refundCreationCost(Player player) {
        if (player == null) return;
        Long charged = chargedCreations.remove(player.getUniqueId());
        refundCreationCost(player, charged != null ? charged
                : MoneyConfig.getScaled(plugin.getConfig(), "clans.creation-cost", 0L));
    }

    private void refundCreationCost(Player player, long cost) {
        if (cost <= 0) return;
        // Nothing was charged when bypass mode lifted the price: refunding would print coins.
        if (bypassedCreations.remove(player.getUniqueId())) return;
        if (!player.isOnline()) {
            // Coins are inventory items, so an offline player cannot be paid now: queue the refund
            // and deliver it on the next join (see deliverPendingItems).
            storage.savePendingItemAsync(new ClanStorage.PendingClanItem(UUID.randomUUID(), player.getUniqueId(),
                    player.getUniqueId(), ClanStorage.PendingClanItem.CREATION_REFUND + ":" + cost, System.currentTimeMillis()))
                    .exceptionally(t -> {
                        plugin.getLogger().warning("Could not queue creation refund for " + player.getUniqueId() + ": " + t.getMessage());
                        return null;
                    });
            return;
        }
        LoveCore.service(LoveEconomy.class).ifPresent(economy -> economy.give(player, cost));
    }

    public void consumeBannerFromInventory(Player player, String bannerType, UUID clanId, ItemStack bannerItem) {
        var leftover = player.getInventory().removeItem(bannerItem);
        if (!leftover.isEmpty()) {
            ItemStack[] contents = player.getInventory().getContents();
            for (int i = 0; i < contents.length; i++) {
                ItemStack stack = contents[i];
                if (stack == null || !stack.getType().name().endsWith("_BANNER") || !stack.hasItemMeta()) continue;
                var pdc = stack.getItemMeta().getPersistentDataContainer();
                String type = pdc.get(ClanItemFactory.BANNER_TYPE_KEY, org.bukkit.persistence.PersistentDataType.STRING);
                String id = pdc.get(ClanItemFactory.CLAN_ID_KEY, org.bukkit.persistence.PersistentDataType.STRING);
                if (bannerType.equals(type) && clanId.toString().equals(id)) {
                    stack.setAmount(stack.getAmount() - 1);
                    if (stack.getAmount() <= 0) {
                        player.getInventory().setItem(i, null);
                    }
                    break;
                }
            }
        }
    }

    /**
     * Creates the capital territory around {@code location} right away, without the pending
     * "place again to confirm" step - used when a clan is founded with the creation banner, where
     * the player already confirmed everything in ClanBannerCreationMenu. Main thread only. Does NOT
     * place the banner block: the caller does that only after this future succeeds.
     */
    public CompletableFuture<ClanTerritory> claimCapitalNow(Clan clan, Location location, Player player) {
        return claimTerritoryNow(clan, location, player, "CAPITAL");
    }

    /**
     * Same checks as {@link #initiateClaimConfirmation} that do not need an existing clan, run
     * BEFORE anything is spent on founding a clan. Returns the lang key of the refusal, or null.
     */
    public String checkCapitalClaim(Player player, Location location) {
        if (!plugin.getAdvancedClaimsHook().enabled()) {
            return "territory.advancedclaims-disabled";
        }
        if (location.getWorld() == null || location.getWorld().getEnvironment() != World.Environment.NORMAL) {
            return "territory.invalid-world";
        }
        Location spawnLoc = location.getWorld().getSpawnLocation();
        int spawnProtectionRadius = plugin.getConfig().getInt("limits.spawn-protection-radius", 500);
        if (spawnLoc.distance(location) < spawnProtectionRadius) {
            return "territory.too-close-to-spawn";
        }
        if (getClanAt(TerritoryKey.fromLocation(location)).isPresent()) {
            return "territory.already-claimed";
        }
        if (plugin.getAdvancedClaimsHook().isClaimed(location)) {
            return "territory.already-claimed-by-advancedclaims";
        }
        BoundingBox box = AdvancedClaimsHook.computeTerritoryBounds(plugin, location.getBlockX(), location.getBlockY(), location.getBlockZ(), location.getWorld());
        if (plugin.getAdvancedClaimsHook().overlapsAnyClaim(location.getWorld(), box)) {
            return "territory.overlaps-claim";
        }
        return null;
    }

    /** Shared core of a confirmed claim: event, LoveClaims claim, index, spawn (capital), persist. */
    private CompletableFuture<ClanTerritory> claimTerritoryNow(Clan clan, Location location, Player player, String bannerType) {
        ClanTerritory territory = new ClanTerritory(clan.id(), location.getWorld().getName(), player.getUniqueId(), System.currentTimeMillis())
                .withBannerCoords(location.getBlockX(), location.getBlockY(), location.getBlockZ())
                .withCapital(bannerType.equals("CAPITAL"));

        ClanClaimEvent event = new ClanClaimEvent(clan, territory, player.getUniqueId());
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            plugin.getAdvancedClaimsHook().hideClaimBorder(player);
            return CompletableFuture.failedFuture(new IllegalStateException("general.error"));
        }

        return plugin.supplySync(() -> {
            var attachment = plugin.getAdvancedClaimsHook().createOrAttachClaim(clan, territory);
            if (attachment.result() != AdvancedClaimsHook.AttachResult.CREATED) {
                // Клановая территория без привата LoveClaims не существует — геометрия
                // территории (война/осада/защита) теперь берётся только оттуда. REFUSED —
                // земля занята чужим приватом (приваты клана и игрока не вкладываются друг в
                // друга); SKIPPED — LoveClaims недоступен прямо сейчас. Раньше в обоих случаях
                // территория всё равно записывалась клану без геометрии.
                throw new IllegalStateException(attachment.result() == AdvancedClaimsHook.AttachResult.REFUSED
                        ? "territory.overlaps-claim"
                        : "territory.advancedclaims-disabled");
            }
            ClanTerritory attached = territory.withAdvancedClaimId(attachment.claimId());
            clan.addTerritory(attached);
            indexTerritory(attached, clan.id());
            Location homeLocation = null;
            if (bannerType.equals("CAPITAL")) {
                // The clan spawn is a checked safe spot next to the banner, facing it - not wherever
                // the player happened to stand (that could be mid-air, in water or inside the banner).
                homeLocation = BukkitBlockView.spawnNear(location.getWorld(),
                                location.getBlockX(), location.getBlockY(), location.getBlockZ())
                        .orElseGet(() -> BukkitBlockView.highestNear(location.getWorld(),
                                location.getBlockX(), location.getBlockY(), location.getBlockZ()));
                clan.setHomeLocation(homeLocation);
            }
            return new Object[]{attached, homeLocation};
        }).thenCompose(pair -> {
            ClanTerritory savedTerritory = (ClanTerritory) pair[0];
            Location homeLocation = (Location) pair[1];
            if (homeLocation != null) {
                return storage.updateClanHomeLocation(clan.id(), homeLocation)
                        .thenCompose(v -> storage.saveTerritoryAsync(savedTerritory)).thenApply(v -> savedTerritory);
            }
            return storage.saveTerritoryAsync(savedTerritory).thenApply(v -> savedTerritory);
        });
    }

    /** Places a clan banner block carrying the clan PDC tags (type + clan id). Main thread only. */
    public void placeClanBannerBlock(Location location, Material material, String bannerType, UUID clanId) {
        org.bukkit.block.Block placedBlock = location.getBlock();
        placedBlock.setType(material);
        // Без PDC блок-баннер не опознаётся как клановый, и меню клановой территории
        // не открывается при правом клике (ClanProtectionListener читает PDC блока).
        if (placedBlock.getState() instanceof org.bukkit.block.Banner bannerState) {
            org.bukkit.persistence.PersistentDataContainer blockPdc = bannerState.getPersistentDataContainer();
            blockPdc.set(ClanItemFactory.BANNER_TYPE_KEY, org.bukkit.persistence.PersistentDataType.STRING, bannerType);
            blockPdc.set(ClanItemFactory.CLAN_ID_KEY, org.bukkit.persistence.PersistentDataType.STRING, clanId.toString());
            bannerState.update(true, false);
        }
    }

    /**
     * True if {@code block} is a clan banner standing exactly where one of its clan's territories
     * has its banner. Only such banners are protected; a stray tagged banner (e.g. left behind by
     * a failed claim) is an orphan and is not.
     */
    public boolean isRegisteredBanner(org.bukkit.block.Block block) {
        if (block == null || !block.getType().name().endsWith("_BANNER")
                || !(block.getState() instanceof org.bukkit.block.Banner banner)) {
            return false;
        }
        String clanIdString = banner.getPersistentDataContainer().get(ClanItemFactory.CLAN_ID_KEY, org.bukkit.persistence.PersistentDataType.STRING);
        if (clanIdString == null) {
            return false;
        }
        Clan clan;
        try {
            clan = clansById.get(UUID.fromString(clanIdString));
        } catch (IllegalArgumentException ignored) {
            return false;
        }
        if (clan == null) {
            return false;
        }
        String worldName = block.getWorld().getName();
        for (ClanTerritory territory : clan.territories()) {
            if (worldName.equals(territory.world()) && territory.bannerX() == null) {
                return true; // legacy territory without stored banner coordinates: can't tell, keep protecting
            }
            if (worldName.equals(territory.world())
                    && Integer.valueOf(block.getX()).equals(territory.bannerX())
                    && Integer.valueOf(block.getY()).equals(territory.bannerY())
                    && Integer.valueOf(block.getZ()).equals(territory.bannerZ())) {
                return true;
            }
        }
        return false;
    }

    public Optional<PendingClaim> cancelPendingClaim(UUID playerId) {
        PendingClaim cancelledClaim = pendingClaims.remove(playerId);
        if (cancelledClaim != null) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null) {
                plugin.getAdvancedClaimsHook().hideClaimBorder(player);
                plugin.getMessages().send(player, "territory.claim-cancelled");
            }
        }
        return Optional.ofNullable(cancelledClaim);
    }

    public boolean hasPendingClaim(UUID playerId) {
        return pendingClaims.containsKey(playerId);
    }

    public boolean hasPendingHomeTeleport(UUID playerId) {
        return pendingHomeTeleports.containsKey(playerId);
    }

    /**
     * Starts (or, if one is already running, cancels) the "/clan home" teleport warmup: a
     * bossbar countdown that must finish uninterrupted before the player is actually moved.
     * Movement during the warmup cancels it (see ClanProtectionListener#onPlayerMove) — the
     * same vanilla-style behaviour as other delayed actions in this plugin (war/siege/raid
     * pending phases use the same BossBar-driven pattern).
     */
    public void requestHomeTeleport(Player player, Location homeLocation) {
        UUID playerId = player.getUniqueId();
        if (pendingHomeTeleports.containsKey(playerId)) {
            cancelHomeTeleport(playerId, "territory.home-teleport.cancelled-manual");
            return;
        }

        long warmupSeconds = plugin.getConfig().getLong("clans.home-teleport-warmup-seconds", 60L);
        if (warmupSeconds <= 0) {
            teleportHomeNow(player, homeLocation);
            return;
        }

        long durationMillis = warmupSeconds * 1000L;
        long endsAt = System.currentTimeMillis() + durationMillis;
        BossBar bossBar = BossBar.bossBar(
                plugin.getMessages().component("territory.home-teleport.bossbar", Map.of("time", String.valueOf(warmupSeconds)), player),
                1.0f, BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
        player.showBossBar(bossBar);
        plugin.getMessages().send(player, "territory.home-teleport.started", Map.of("seconds", String.valueOf(warmupSeconds)));

        BukkitTask task = Bukkit.getScheduler().runTaskTimer(plugin, () -> tickHomeTeleport(player, homeLocation, playerId), 20L, 20L);
        pendingHomeTeleports.put(playerId, new HomeTeleportWarmup(task, bossBar, endsAt, durationMillis));
    }

    private void tickHomeTeleport(Player player, Location homeLocation, UUID playerId) {
        HomeTeleportWarmup warmup = pendingHomeTeleports.get(playerId);
        if (warmup == null) return;

        long remainingMillis = warmup.endsAt() - System.currentTimeMillis();
        if (remainingMillis <= 0) {
            pendingHomeTeleports.remove(playerId);
            warmup.task().cancel();
            player.hideBossBar(warmup.bossBar());
            teleportHomeNow(player, homeLocation);
            return;
        }

        long remainingSeconds = (remainingMillis + 999) / 1000;
        warmup.bossBar().progress(Math.max(0f, Math.min(1f, remainingMillis / (float) warmup.durationMillis())));
        warmup.bossBar().name(plugin.getMessages().component("territory.home-teleport.bossbar", Map.of("time", String.valueOf(remainingSeconds)), player));
    }

    private void teleportHomeNow(Player player, Location homeLocation) {
        Location target = safeHomeTarget(player, homeLocation);
        player.teleportAsync(target)
                .thenRun(() -> plugin.getMessages().send(player, "territory.teleported"))
                .exceptionally(throwable -> {
                    plugin.sendOperationError(player, throwable);
                    return null;
                });
    }

    /**
     * Self-heal for a clan whose home was lost (old builds stored comma-formatted coordinates that
     * failed to parse): rebuild it from the capital banner. Main thread only (reads world blocks).
     *
     * @return the home location, empty when the clan has no capital banner or its world is not loaded
     */
    public Optional<Location> ensureHome(Clan clan) {
        Optional<Location> existing = clan.getHomeLocation();
        if (existing.isPresent() && existing.get().getWorld() != null) return existing;
        Optional<ClanTerritory> capital = clan.getCapitalTerritory();
        if (capital.isEmpty()) return Optional.empty();
        ClanTerritory t = capital.get();
        if (t.bannerX() == null || t.bannerY() == null || t.bannerZ() == null) return Optional.empty();
        World world = Bukkit.getWorld(t.world());
        if (world == null) return Optional.empty();
        Location home = BukkitBlockView.spawnNear(world, t.bannerX(), t.bannerY(), t.bannerZ())
                .orElseGet(() -> BukkitBlockView.highestNear(world, t.bannerX(), t.bannerY(), t.bannerZ()));
        if (home == null) return Optional.empty();
        clan.setHomeLocation(home);
        storage.updateClanHomeLocation(clan.id(), home);
        return Optional.of(home);
    }

    /** Runs {@link #ensureHome} for every loaded clan; call on the main thread after load. */
    public void healMissingHomes() {
        for (Clan clan : getAllClans()) {
            if (clan.getHomeLocation().isEmpty() && ensureHome(clan).isPresent()) {
                plugin.getLogger().info("Restored missing home of clan " + clan.name() + " from its capital banner.");
            }
        }
    }

    /**
     * Re-validates the stored spawn right before teleporting: the area may have changed since it was
     * set (lava poured, blocks placed). Falls back to a fresh search around the capital banner and,
     * failing that, to the top of the column next to it.
     */
    private Location safeHomeTarget(Player player, Location homeLocation) {
        if (BukkitBlockView.isStillSafe(homeLocation)) {
            return homeLocation;
        }
        Optional<ClanTerritory> capital = getPlayerClan(player.getUniqueId()).flatMap(Clan::getCapitalTerritory);
        if (capital.isEmpty() || capital.get().bannerX() == null || capital.get().bannerY() == null || capital.get().bannerZ() == null) {
            return homeLocation;
        }
        ClanTerritory territory = capital.get();
        World world = Bukkit.getWorld(territory.world());
        if (world == null) {
            return homeLocation;
        }
        return BukkitBlockView.spawnNear(world, territory.bannerX(), territory.bannerY(), territory.bannerZ())
                .orElseGet(() -> BukkitBlockView.highestNear(world, territory.bannerX(), territory.bannerY(), territory.bannerZ()));
    }

    // --- Clan founding with the creation banner (ClanBannerCreationMenu) ---

    private final Set<UUID> creatingPlayers = ConcurrentHashMap.newKeySet();

    /** Reserves the founding flow for this player; false while another founding attempt is in flight. */
    public boolean tryBeginCreation(UUID playerId) {
        return creatingPlayers.add(playerId);
    }

    public void endCreation(UUID playerId) {
        creatingPlayers.remove(playerId);
    }

    public boolean isCreating(UUID playerId) {
        return creatingPlayers.contains(playerId);
    }

    /**
     * Rolls back a clan whose founding failed half-way (e.g. the capital territory could not be
     * created): removes it from memory and storage without the disband event, rewards, messages or
     * conflict handling - for everyone else the clan never existed.
     */
    public CompletableFuture<Void> deleteClanSilentlyAsync(Clan clan) {
        if (clan == null) return CompletableFuture.completedFuture(null);
        return plugin.supplySync(() -> {
            for (ClanTerritory territory : List.copyOf(clan.territories())) {
                unindexTerritory(territory);
                if (territory.advancedClaimId() != null) {
                    plugin.getAdvancedClaimsHook().deleteClaim(territory.advancedClaimId());
                }
                clan.removeTerritory(territory.id());
            }
            unindexClan(clan);
            applicationsByClan.remove(clan.id());
            return null;
        }).thenCompose(ignored -> deleteClanRecords(clan.id()));
    }

    // --- Orphan clan banners and items owed to offline leaders ---

    /**
     * Removes CAPITAL/TERRITORY clan banner blocks in {@code chunk} that no territory points at
     * (left behind by the old founding bug or a lost claim). If the banner's clan has no capital
     * at all, its leader receives a free capital banner. Clans in a conflict are skipped: a banner
     * may legitimately be in flux there. Main thread only.
     */
    public void cleanOrphanBanners(org.bukkit.Chunk chunk) {
        if (clansById.isEmpty()) return;
        // Banner-only filter and no snapshot: copying every tile entity of every loaded chunk was the hot spot.
        // Chunks without a territory are deliberately NOT skipped: an orphan banner is exactly one that no
        // territory points at, so such chunks are where orphans live.
        for (org.bukkit.block.BlockState state : chunk.getTileEntities(b -> org.bukkit.Tag.BANNERS.isTagged(b.getType()), false)) {
            if (!(state instanceof org.bukkit.block.Banner banner)) continue;
            org.bukkit.persistence.PersistentDataContainer pdc = banner.getPersistentDataContainer();
            String type = pdc.get(ClanItemFactory.BANNER_TYPE_KEY, org.bukkit.persistence.PersistentDataType.STRING);
            String clanIdString = pdc.get(ClanItemFactory.CLAN_ID_KEY, org.bukkit.persistence.PersistentDataType.STRING);
            if (clanIdString == null || !("CAPITAL".equals(type) || "TERRITORY".equals(type))) continue;
            UUID clanId;
            try {
                clanId = UUID.fromString(clanIdString);
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            Clan clan = clansById.get(clanId);
            if (clan != null && inAnyConflict(clanId)) continue;
            org.bukkit.block.Block block = state.getBlock();
            if (isRegisteredBanner(block)) continue;
            block.setType(Material.AIR, false);
            plugin.getLogger().info("Removed orphan clan banner " + type + " of clan " + clanId + " at "
                    + block.getWorld().getName() + " " + block.getX() + " " + block.getY() + " " + block.getZ());
            if (clan != null && !clan.hasCapital()) {
                grantCapitalBannerToLeader(clan);
            }
        }
    }

    /** Gives the clan leader a free capital banner, or queues it until they log in. */
    private void grantCapitalBannerToLeader(Clan clan) {
        UUID leaderId = clan.members().values().stream()
                .filter(m -> m.rank() == ClanRank.LEADER)
                .map(ClanMember::playerId)
                .findFirst().orElse(null);
        if (leaderId == null) return;
        Player leader = Bukkit.getPlayer(leaderId);
        if (leader != null) {
            if (clanItemFactory.hasExistingBanner(leader, "CAPITAL", clan.id())) return;
            giveOrDrop(leader, clanItemFactory.createCapitalBanner(clan.id(), clan.name()));
            plugin.getMessages().send(leader, "territory.orphan-banner-returned");
            return;
        }
        String guard = leaderId + ":" + clan.id();
        if (!queuedCapitalBanners.add(guard)) return; // one queued banner per leader/clan is enough
        storage.savePendingItemAsync(new ClanStorage.PendingClanItem(UUID.randomUUID(), leaderId, clan.id(),
                        ClanStorage.PendingClanItem.CAPITAL_BANNER, System.currentTimeMillis()))
                .exceptionally(t -> {
                    queuedCapitalBanners.remove(guard);
                    plugin.getLogger().warning("Failed to queue capital banner for " + leaderId + ": " + t.getMessage());
                    return null;
                });
    }

    private final Set<String> queuedCapitalBanners = ConcurrentHashMap.newKeySet();

    /** Delivers items queued for {@code player} while they were offline. */
    public void deliverPendingItems(Player player) {
        storage.loadPendingItemsAsync(player.getUniqueId()).thenAccept(items -> plugin.runSync(() -> {
            if (!player.isOnline()) return;
            for (ClanStorage.PendingClanItem item : items) {
                storage.deletePendingItemAsync(item.id());
                queuedCapitalBanners.remove(item.playerId() + ":" + item.clanId());
                if (item.kind().startsWith(ClanStorage.PendingClanItem.CREATION_REFUND)) {
                    refundQueuedCreationCost(player, item.kind());
                    continue;
                }
                if (!ClanStorage.PendingClanItem.CAPITAL_BANNER.equals(item.kind())) continue;
                Clan clan = clansById.get(item.clanId());
                // Only still useful if the player still leads a clan that still has no capital.
                if (clan == null || clan.hasCapital()
                        || clan.member(player.getUniqueId()).map(m -> m.rank() != ClanRank.LEADER).orElse(true)
                        || clanItemFactory.hasExistingBanner(player, "CAPITAL", clan.id())) {
                    continue;
                }
                giveOrDrop(player, clanItemFactory.createCapitalBanner(clan.id(), clan.name()));
                plugin.getMessages().send(player, "territory.orphan-banner-returned");
            }
        })).exceptionally(t -> {
            plugin.getLogger().warning("Failed to load pending items for " + player.getName() + ": " + t.getMessage());
            return null;
        });
    }

    private static void giveOrDrop(Player player, ItemStack item) {
        for (ItemStack extra : player.getInventory().addItem(item).values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), extra);
        }
    }

    /** Cancels a pending "/clan home" warmup, if any, hiding its bossbar and messaging the player. */
    public void cancelHomeTeleport(UUID playerId, String messageKey) {
        HomeTeleportWarmup warmup = pendingHomeTeleports.remove(playerId);
        if (warmup == null) return;
        warmup.task().cancel();
        Player player = Bukkit.getPlayer(playerId);
        if (player != null) {
            player.hideBossBar(warmup.bossBar());
            if (messageKey != null) {
                plugin.getMessages().send(player, messageKey);
            }
        }
    }

    /**
     * Физически ли ещё стоит блок баннера территории и корректно ли он помечен клановыми PDC-
     * тегами. Баннер может исчезнуть в обход обычных путей плагина (взрыв, поджог, чужой плагин,
     * админ-редактирование) — ни один из них сейчас не идёт через {@code onBlockBreak} в
     * {@code ClanProtectionListener}, который защищает баннер только от прямой поломки игроком.
     * "Отсутствует" — это отсутствующий мир, блок не баннер, либо PDC не совпадает с этой
     * территорией; все эти случаи трактуются одинаково — баннер нужно выдавать заново.
     */
    public boolean isBannerPresent(ClanTerritory territory) {
        if (territory == null || territory.bannerX() == null || territory.bannerY() == null || territory.bannerZ() == null) {
            return false;
        }
        World world = Bukkit.getWorld(territory.world());
        if (world == null) {
            return false;
        }
        org.bukkit.block.Block block = world.getBlockAt(territory.bannerX(), territory.bannerY(), territory.bannerZ());
        if (!block.getType().toString().endsWith("_BANNER")) {
            return false;
        }
        if (!(block.getState() instanceof org.bukkit.block.Banner bannerState)) {
            return false;
        }
        org.bukkit.persistence.PersistentDataContainer pdc = bannerState.getPersistentDataContainer();
        boolean hasType = pdc.has(ClanItemFactory.BANNER_TYPE_KEY, org.bukkit.persistence.PersistentDataType.STRING);
        String clanIdString = pdc.get(ClanItemFactory.CLAN_ID_KEY, org.bukkit.persistence.PersistentDataType.STRING);
        return hasType && clanIdString != null && clanIdString.equals(territory.clanId().toString());
    }

    /**
     * Without a territory a clan is limited to its own affairs: diplomacy, trade and conflicts need a base on
     * both sides. Throws the lang key of the missing side; cancelling things (embargo, blockade) never calls this.
     */
    public static void requireTerritory(Clan own, Clan other) {
        if (own != null && !own.hasCapital()) throw new IllegalStateException("clan.no-territory");
        if (other != null && !other.hasCapital()) throw new IllegalStateException("clan.target-no-territory");
    }

    public CompletableFuture<Clan> relocateHomeAsync(Clan clan, UUID actorId, Location location) {
        if (clan == null || actorId == null || location == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan, actor and location cannot be null."));
        return plugin.supplySync(() -> {
            boolean canManage = clan.member(actorId)
                    .map(m -> m.rank() == ClanRank.LEADER || m.rank() == ClanRank.GUARDIAN)
                    .orElse(false);
            if (!canManage) {
                throw new IllegalStateException("gui.capital.no-permission");
            }
            clan.setHomeLocation(location);
            return clan;
        }).thenCompose(c -> storage.updateClanHomeLocation(c.id(), location).thenApply(ignored -> c));
    }

    public CompletableFuture<Void> relocateCapitalTerritoryAsync(Clan clan, UUID actorId) {
        return relocateCapitalTerritoryAsync(clan, actorId, false);
    }

    /** {@code bannerToHand}: put the returned capital banner into the actor's main hand when it is free. */
    public CompletableFuture<Void> relocateCapitalTerritoryAsync(Clan clan, UUID actorId, boolean bannerToHand) {
        if (clan == null || actorId == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan and actor cannot be null."));
        return plugin.supplySync(() -> {
            boolean canManage = clan.member(actorId)
                    .map(m -> m.rank() == ClanRank.LEADER || m.rank() == ClanRank.GUARDIAN)
                    .orElse(false);
            if (!canManage) {
                throw new IllegalStateException("gui.capital.no-permission");
            }
            if (inAnyConflict(clan.id())) {
                throw new IllegalStateException("gui.capital.war-blocked");
            }
            ClanTerritory territory = clan.getCapitalTerritory()
                    .orElseThrow(() -> new IllegalStateException("territory.capital.not-found"));

            unindexTerritory(territory);
            if (territory.advancedClaimId() != null) {
                plugin.getAdvancedClaimsHook().deleteClaim(territory.advancedClaimId());
            }
            clan.removeTerritory(territory.id());
            clan.setHomeLocation(null);

            if (territory.bannerX() != null && territory.bannerY() != null && territory.bannerZ() != null) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    World world = Bukkit.getWorld(territory.key().world());
                    if (world != null) {
                        org.bukkit.block.Block block = world.getBlockAt(territory.bannerX(), territory.bannerY(), territory.bannerZ());
                        if (block.getType().toString().endsWith("_BANNER")) {
                            block.setType(Material.AIR);
                        }
                    }
                });
            }

            Player actor = Bukkit.getPlayer(actorId);
            if (actor != null) {
                ItemStack bannerItem = clanItemFactory.createCapitalBanner(clan.id(), clan.name());
                ItemStack inHand = actor.getInventory().getItemInMainHand();
                if (bannerToHand && (inHand == null || inHand.getType().isAir())) {
                    actor.getInventory().setItemInMainHand(bannerItem);
                } else if (actor.getInventory().addItem(bannerItem).size() > 0) {
                    actor.getWorld().dropItemNaturally(actor.getLocation(), bannerItem);
                }
            }

            Bukkit.getPluginManager().callEvent(new ClanUnclaimEvent(clan, territory, actorId));
            return territory;
        }).thenCompose(territory -> storage.deleteTerritoryAsync(territory.id())
                .thenCompose(v -> storage.updateClanHomeLocation(clan.id(), null)).thenApply(v -> null));
    }

    public CompletableFuture<Void> unclaimTerritoryAsync(Clan clan, TerritoryKey key, UUID actorId) {
        if (clan == null || key == null || actorId == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan, key and actor ID cannot be null."));
        return plugin.supplySync(() -> {
            if (!clan.hasPermission(actorId, ClanPermission.CLAIM)) {
                throw new IllegalStateException("general.no-permission");
            }
            if (inAnyConflict(clan.id())) {
                throw new IllegalStateException("war.cannot-unclaim");
            }
            // Ищем территорию, любой из чанков которой совпадает с переданным ключом.
            // Разные вызывающие передают ключ по-разному (чанк баннера, чанк угла области
            // через territory.key(), либо чанк текущей позиции игрока), поэтому сравнивать
            // строго по одному t.key() нельзя.
            ClanTerritory territory = clan.territories().stream()
                    .filter(t -> territoryChunks(t).contains(key))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("territory.not-claimed"));

            unindexTerritory(territory);
            if (territory.advancedClaimId() != null) {
                plugin.getAdvancedClaimsHook().deleteClaim(territory.advancedClaimId());
            } else if (territory.bannerX() != null && territory.bannerY() != null && territory.bannerZ() != null) {
                // advancedClaimId отсутствует (территория взята при выключенной интеграции
                // с LoveClaims) — ищем и удаляем приват LoveClaims по локации знамени,
                // иначе он останется висеть в кэше/БД и заблокирует повторный захват этой точки.
                World bannerWorld = Bukkit.getWorld(territory.key().world());
                if (bannerWorld != null) {
                    Location bannerLoc = new Location(bannerWorld, territory.bannerX(), territory.bannerY(), territory.bannerZ());
                    plugin.getAdvancedClaimsHook().getClaimAt(bannerLoc)
                            .ifPresent(claim -> plugin.getAdvancedClaimsHook().deleteClaim(claim.getId()));
                }
            }
            clan.removeTerritory(territory.id());

            if (territory.bannerX() != null && territory.bannerY() != null && territory.bannerZ() != null) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    World world = Bukkit.getWorld(territory.key().world());
                    if (world != null) {
                        org.bukkit.block.Block block = world.getBlockAt(territory.bannerX(), territory.bannerY(), territory.bannerZ());
                        if (block.getType().toString().endsWith("_BANNER")) {
                            block.setType(Material.AIR);
                        }
                    }
                });
            }

            Player actor = Bukkit.getPlayer(actorId);
            if (actor != null) {
                String bannerType = territory.isCapital() ? "CAPITAL" : "TERRITORY";
                ItemStack returnedBanner = clanItemFactory.createBannerByType(bannerType, clan.id(), clan.name());
                if (actor.getInventory().addItem(returnedBanner).size() > 0) {
                    actor.getWorld().dropItemNaturally(actor.getLocation(), returnedBanner);
                }
            }

            Bukkit.getPluginManager().callEvent(new ClanUnclaimEvent(clan, territory, actorId));
            return territory;
        }).thenCompose(territory -> storage.deleteTerritoryAsync(territory.id()));
    }

    /**
     * Compatibility entry point for the API and the admin command. A relation is no longer a switch: ALLY, ENEMY and
     * NEUTRAL are expressed through the shared relation score and the alliance pact (see DiplomacyManager).
     */
    public CompletableFuture<Clan> setDiplomacyAsync(Clan source, Clan target, DiplomacyRelation relation, UUID actorId) {
        if (source == null || target == null || relation == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Source, target and relation cannot be null."));
        return plugin.getDiplomacyManager().adminSetRelationAsync(source, target, relation, actorId);
    }

    /** Deletes the clan row together with every diplomacy trace that points at it (pacts, embargoes, relation rows of others). */
    private CompletableFuture<Void> deleteClanRecords(UUID clanId) {
        CompletableFuture<Void> purge = plugin.getDiplomacyManager() == null
                ? CompletableFuture.completedFuture(null)
                : plugin.getDiplomacyManager().purgeClan(clanId);
        return purge.thenCompose(v -> storage.deleteClanAsync(clanId));
    }

    public CompletableFuture<Clan> addExperienceAsync(Clan clan, long amount) {
        return addExperienceAsync(clan, amount, false);
    }

    /** @param raw true for admin grants: no upgrade/reward bonuses and no experience tax */
    public CompletableFuture<Clan> addExperienceAsync(Clan clan, long amount, boolean raw) {
        if (clan == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Clan cannot be null."));
        java.util.concurrent.atomic.AtomicBoolean leveledUp = new java.util.concurrent.atomic.AtomicBoolean(false);
        return plugin.supplySync(() -> {
            int maxLevel = plugin.getConfig().getInt("limits.max-level", 20);
            int oldLevel = clan.level();
            long boostedAmount = raw ? amount : ExperienceMath.apply(amount, plugin.getClanBonuses().experiencePercent(clan), experienceTaxFactor(clan));
            clan.addExperience(boostedAmount);
            while (clan.level() < maxLevel && clan.experience() >= experienceForLevel(clan.level() + 1)) {
                clan.levelUp();
                Bukkit.getPluginManager().callEvent(new ClanLevelUpEvent(clan, oldLevel, clan.level()));
                oldLevel = clan.level();
                leveledUp.set(true);
            }
            return clan;
        }).thenCompose(c -> storage.updateClanProgression(c.id(), c.level(), c.experience(), c.upgradePoints(), c.spirit().level()).thenApply(ignored -> c))
                .thenCompose(c -> leveledUp.get() ? recalculateInfluenceAsync(c) : CompletableFuture.completedFuture(c))
                .thenCompose(c -> plugin.runSync(() -> plugin.getSpiritManager().addSpiritExperience(c, Math.max(0L, amount / 4), "Опыт клана")).thenApply(ignored -> c));
    }

    /** Subtracts clan XP without the reward-bonus multiplier or level-up checks - used for contract failure penalties (§1.3). */
    public CompletableFuture<Clan> removeExperienceAsync(Clan clan, long amount) {
        if (clan == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Clan cannot be null."));
        return plugin.supplySync(() -> {
            clan.removeExperience(amount);
            return clan;
        }).thenCompose(c -> storage.updateClanProgression(c.id(), c.level(), c.experience(), c.upgradePoints(), c.spirit().level()).thenApply(ignored -> c));
    }

    /** True if the clan is currently in a war (any phase), a siege, or a raid - used to block clan actions during conflicts. */
    public boolean inAnyConflict(UUID clanId) {
        return plugin.getWarManager().isAtWar(clanId) || plugin.getSiegeManager().isInSiege(clanId) || plugin.getRaidManager().isInRaid(clanId);
    }

    /** True if these two specific clans are at war/siege/raid with each other (as opposed to either being in a conflict with a third clan). */
    public boolean inConflictWith(UUID clanA, UUID clanB) {
        return plugin.getWarManager().areAtWar(clanA, clanB)
                || plugin.getSiegeManager().areInSiege(clanA, clanB)
                || plugin.getRaidManager().areInRaid(clanA, clanB);
    }

    // --- Влияние клана (§8) ---

    /**
     * Суммарное число уровней, вложенных во все категории улучшений — это и есть
     * "УпраддеПункты" из формулы влияния (не путать с {@link Clan#upgradePoints()},
     * которые уменьшаются при трате).
     */
    private int totalUpgradeLevelsInvested(Clan clan) {
        return clan.upgrades().values().stream().mapToInt(Integer::intValue).sum();
    }

    public long computeInfluence(Clan clan) {
        return influenceBreakdown(clan).value();
    }

    /** Gathers the inputs on the calling (main) thread and runs the pure {@link InfluenceFormula}. */
    public InfluenceFormula.Result influenceBreakdown(Clan clan) {
        if (clan == null) return new InfluenceFormula.Result(0L, 0L, 0L, 1.0, 1.0);
        var cfg = plugin.getConfig();
        int active = activeMemberCount(clan);
        long monthlyActivity = plugin.getActivityManager() == null ? 0L
                : plugin.getActivityManager().getClanActivity(clan.id(), me.lovelace.loveclans.activity.ActivityPeriod.MONTHLY).total();
        var archive = plugin.getConflictArchive();
        int[] form = archive.recentFormOf(clan.id());
        var inputs = new InfluenceFormula.Inputs(clan.members().size(), active, clan.level(),
                totalUpgradeLevelsInvested(clan), clan.territories().size(), clan.spirit().level(), clan.chestMoney(),
                monthlyActivity, clan.allianceCount(),
                clan.warsWon(), clan.warsLost(), clan.siegesWon(), clan.siegesLost(), clan.raidsWon(), clan.raidsLost(),
                archive.freshnessOf(clan.id()), archive.lossFreshnessOf(clan.id()), form[0], form[1]);
        InfluenceFormula.Result computed = InfluenceFormula.compute(inputs, cfg.getConfigurationSection("influence"));
        double bonus = plugin.getClanBonuses().influencePercent(clan);
        if (bonus <= 0.0D) {
            return computed;
        }
        return new InfluenceFormula.Result(Math.round(computed.value() * (1.0D + bonus / 100.0D)),
                computed.base(), computed.battle(), computed.form(), computed.activeShare());
    }

    /** Recomputes and persists {@code clan}'s cached influence value. */
    public CompletableFuture<Clan> recalculateInfluenceAsync(Clan clan) {
        if (clan == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Clan cannot be null."));
        return plugin.supplySync(() -> {
            clan.setInfluence(computeInfluence(clan));
            return clan;
        }).thenCompose(c -> storage.updateClanInfluenceStats(c.id(), c.warsWon(), c.warsLost(), c.siegesWon(),
                        c.siegesLost(), c.raidsWon(), c.raidsLost(), c.influence())
                .thenApply(ignored -> c))
                .thenApply(c -> {
                    reportClanStateToCore(c);
                    return c;
                });
    }

    /**
     * Сообщает ядру текущее состояние клана для топов LoveLeaderboards, если LoveCore
     * установлен. {@code recalculateInfluenceAsync} — единственная точка, где влияние клана
     * пересчитывается (и по событиям, и в периодическом распаде из
     * {@code refreshConflictFreshness}), поэтому здесь же удобно отчитаться и об остальных
     * метриках состояния — они всё равно меняются вместе с влиянием чаще, чем стоит заводить
     * под каждую отдельную точку вызова.
     */
    private void reportClanStateToCore(Clan clan) {
        if (Bukkit.getPluginManager().getPlugin("LoveCore") == null) {
            return;
        }
        try {
            dev.lovelace.lovecore.api.LoveCore.service(dev.lovelace.lovecore.api.stats.StatBus.class).ifPresent(bus -> {
                bus.setClan(clan.id(), dev.lovelace.lovecore.api.stats.Metrics.CLAN_INFLUENCE, clan.influence());
                bus.setClan(clan.id(), dev.lovelace.lovecore.api.stats.Metrics.CLAN_WEALTH, clan.chestMoney());
                bus.setClan(clan.id(), dev.lovelace.lovecore.api.stats.Metrics.CLAN_TERRITORIES, clan.territories().size());
            });
        } catch (Throwable t) {
            plugin.getLogger().warning("Не удалось отчитаться перед LoveCore о состоянии клана: " + t.getMessage());
        }
    }

    public CompletableFuture<Clan> recordWarResultAsync(Clan clan, boolean won) {
        if (clan == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Clan cannot be null."));
        return plugin.supplySync(() -> {
            clan.addWarResult(won);
            return clan;
        }).thenCompose(this::recalculateInfluenceAsync);
    }

    public CompletableFuture<Clan> recordSiegeResultAsync(Clan clan, boolean won) {
        if (clan == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Clan cannot be null."));
        return plugin.supplySync(() -> {
            clan.addSiegeResult(won);
            return clan;
        }).thenCompose(this::recalculateInfluenceAsync);
    }

    public CompletableFuture<Clan> recordRaidResultAsync(Clan clan, boolean won) {
        if (clan == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Clan cannot be null."));
        return plugin.supplySync(() -> {
            clan.addRaidResult(won);
            return clan;
        }).thenCompose(this::recalculateInfluenceAsync);
    }

    // --- Клановый сундук: деньги (§2) — заменяет прежний отдельный /clan bank ---

    public String chestCurrencyItem() {
        return plugin.getConfig().getString("clans.chest.currency-item", "");
    }

    /**
     * Deposits {@code amount} of the chest currency from the player's inventory into their
     * clan's chest money slot. The item is physically removed from the player, so this is
     * guarded by an explicit inventory check before anything is persisted.
     */
    public CompletableFuture<Long> depositChestMoneyAsync(Clan clan, UUID actorId, Player player, long amount) {
        if (clan == null || actorId == null || player == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan, actor and player cannot be null."));
    return plugin
        .supplySync(
            () -> {
              if (plugin.getSiegeManager().isSettling(clan.id()))
                throw new IllegalStateException("siege.models.settling");
              if (!clan.hasPermission(actorId, ClanPermission.BANK)) {
                throw new IllegalStateException("general.no-permission");
              }
              if (amount <= 0) {
                throw new IllegalStateException("chest.invalid-amount");
              }
              LoveEconomy economy =
                  LoveCore.service(LoveEconomy.class)
                      .orElseThrow(
                          () -> new IllegalStateException("clan.creation-economy-unavailable"));
              if (!economy.has(player, amount)) {
                throw new IllegalStateException("chest.insufficient-items");
              }
              // The clan is credited below, so a failed charge must abort here instead of minting
              // clan money.
              if (!economy.charge(player, amount)) {
                throw new IllegalStateException("chest.insufficient-items");
              }
              return null;
            })
        .thenCompose(
            ignored -> {
              long newBalance = clan.addChestMoney(amount);
              return storage
                  .updateClanChestMoney(clan.id(), newBalance)
                  .thenCompose(v -> maybeUnlockChestAsync(clan))
                  .thenApply(v -> newBalance);
            });
    }

    /**
     * Withdraws {@code amount} of the chest currency from the clan's chest and gives it to the
     * player. Blocked while the chest is tax-locked, same as the items side of the chest.
     */
    public CompletableFuture<Void> withdrawChestMoneyAsync(Clan clan, UUID actorId, Player player, long amount) {
        if (clan == null || actorId == null || player == null)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clan, actor and player cannot be null."));
    return plugin
        .supplySync(
            () -> {
              if (!clan.hasPermission(actorId, ClanPermission.BANK)) {
                throw new IllegalStateException("general.no-permission");
              }
              if (clan.isChestTaxLocked()) {
                throw new IllegalStateException("chest.tax-locked");
              }
              if (plugin.getSiegeManager().isSettling(clan.id()))
                throw new IllegalStateException("siege.models.settling");
              if (plugin.getRaidManager().isRaidDefender(clan.id())) {
                throw new IllegalStateException("raid.treasury-frozen");
              }
              if (amount <= 0) {
                throw new IllegalStateException("chest.invalid-amount");
              }
              if (clan.chestMoney() < amount) {
                throw new IllegalStateException("chest.insufficient-items");
              }
              LoveEconomy economy =
                  LoveCore.service(LoveEconomy.class)
                      .orElseThrow(
                          () -> new IllegalStateException("clan.creation-economy-unavailable"));
              clan.addChestMoney(-amount);
              economy.give(player, amount);
              return null;
            })
        .thenCompose(ignored -> storage.updateClanChestMoney(clan.id(), clan.chestMoney()));
    }

    /**
     * Treasury screen deposit: the caller has ALREADY removed the coins from the player (cursor or
     * inventory slot) on the main thread, so the balance changes here synchronously and only the
     * write is async - there is no window where the coins exist both in hand and in the treasury.
     */
    public long depositTreasuryCoins(Clan clan, long amount, UUID actorId) {
        long balance = depositTreasuryCoins(clan, amount);
        if (clan != null && amount > 0) {
            Bukkit.getPluginManager().callEvent(new me.lovelace.loveclans.api.events.ClanTreasuryDepositEvent(clan, actorId, amount));
        }
        return balance;
    }

    public long depositTreasuryCoins(Clan clan, long amount) {
        if (clan == null || amount <= 0) {
            return clan == null ? 0L : clan.chestMoney();
        }
        long newBalance = clan.addChestMoney(amount);
        storage.updateClanChestMoney(clan.id(), newBalance)
                .thenCompose(v -> maybeUnlockChestAsync(clan))
                .exceptionally(t -> {
                    plugin.getLogger().warning("Failed to persist treasury deposit for clan " + clan.id() + ": " + t.getMessage());
                    return null;
                });
        return newBalance;
    }

    /**
     * Treasury screen withdrawal check-and-debit on the main thread. Returns the message key of the
     * refusal, or {@code null} once {@code amount} has been debited - only then may the caller hand
     * the coins out (debit first, give second).
     */
    public String withdrawTreasuryCoins(Clan clan, UUID actorId, long amount) {
        if (clan == null || actorId == null || amount <= 0) {
            return "chest.invalid-amount";
        }
        if (!clan.hasPermission(actorId, ClanPermission.BANK)) {
            return "general.no-permission";
        }
        if (clan.isChestTaxLocked()) {
            return "chest.tax-locked";
        }
    if (plugin.getSiegeManager().isSettling(clan.id())) return "siege.models.settling";
        if (plugin.getRaidManager().isRaidDefender(clan.id())) {
            return "raid.treasury-frozen";
        }
        if (clan.chestMoney() < amount) {
            return "chest.insufficient-items";
        }
        long newBalance = clan.addChestMoney(-amount);
        storage.updateClanChestMoney(clan.id(), newBalance).exceptionally(t -> {
            plugin.getLogger().warning("Failed to persist treasury withdrawal for clan " + clan.id() + ": " + t.getMessage());
            return null;
        });
        return null;
    }

    /** System-granted currency reward (e.g. a completed clan contract) — not a player deposit. */
    public CompletableFuture<Long> depositRewardToChestAsync(Clan clan, long amount) {
        if (clan == null || amount <= 0) {
            return CompletableFuture.completedFuture(clan != null ? clan.chestMoney() : 0L);
        }
        long newBalance = clan.addChestMoney(amount);
        return storage.updateClanChestMoney(clan.id(), newBalance).thenApply(v -> newBalance);
    }

    /** System-side balance decrement (e.g. escrowing money into a clan trade offer, §4.2) — no physical item involved, unlike withdrawChestMoneyAsync. */
    public CompletableFuture<Long> removeChestMoneyAsync(Clan clan, long amount) {
        if (clan == null || amount <= 0) {
            return CompletableFuture.completedFuture(clan != null ? clan.chestMoney() : 0L);
        }
        long newBalance = clan.addChestMoney(-amount);
        return storage.updateClanChestMoney(clan.id(), newBalance).thenApply(v -> newBalance);
    }

    // --- Клановый сундук: налог (§2.2) ---

    /** Base tax is charged only for recognized clans. Unrecognized clans pay NO tax. */
    public boolean isTaxApplicable(Clan clan) {
        if (!clan.isRecognized()) {
            return false;
        }
        return clan.level() >= plugin.getConfig().getInt("clans.chest.tax.tax-free-until-level", 1);
    }

    public long weeklyChestTax(Clan clan) {
        if (!clan.isRecognized()) {
            return 0L;
        }
        double base = MoneyConfig.getScaled(plugin.getConfig(), "clans.chest.tax.base-amount", 5_000L);
        double perMember = plugin.getConfig().getDouble("clans.chest.tax.percent-per-member", 0.05);
        double perTerritory = plugin.getConfig().getDouble("clans.chest.tax.percent-per-territory", 0.15);
        double perRow = plugin.getConfig().getDouble("clans.chest.tax.percent-per-extra-row", 0.10);
        int baseRows = plugin.getConfig().getInt("limits.base-chest-rows", 3);
        double multiplier = 1.0 + Math.max(0, clan.members().size() - 1) * perMember
                + Math.max(0, clan.territories().size() - 1) * perTerritory
                + Math.max(0, clan.chestRows() - baseRows) * perRow;
        double discount = 1.0D - plugin.getClanBonuses().taxDiscountPercent(clan) / 100.0D;
        return Math.round(base * multiplier * leaderBehaviorTaxFactor(clan) * discount);
    }

    /**
     * Токсичным игрокам (низкая вежливость) закрыт вход в ПРИЗНАННЫЕ кланы — непризнанные
     * остаются открытыми для всех (LoveCore.BehaviorLevels, из LoveBehavior). false, если
     * LoveBehavior недоступен — гейт в этом случае не применяется.
     */
    private boolean isPolitenessTooLowForRecognizedClan(UUID playerId) {
        if (!plugin.getConfig().getBoolean("clans.recognized-join-gate.enabled", true)) {
            return false;
        }
        int maxTier = plugin.getConfig().getInt("clans.recognized-join-gate.max-politeness-level", 0);
        return LoveCore.service(dev.lovelace.lovecore.api.social.BehaviorLevels.class)
                .map(levels -> levels.politenessLevel(playerId) <= maxTier)
                .orElse(false);
    }

    /**
     * Скидка на налог, если глава клана вежлив или дружелюбен (LoveCore.BehaviorLevels, ставит
     * LoveBehavior) — множитель &lt;1.0. Без LoveCore/LoveBehavior или без главы — 1.0 (без скидки).
     */
    private double leaderBehaviorTaxFactor(Clan clan) {
        if (!plugin.getConfig().getBoolean("clans.chest.tax.leader-behavior-discount.enabled", true)) {
            return 1.0;
        }
        Optional<UUID> leaderId = clan.leaderId();
        if (leaderId.isEmpty()) {
            return 1.0;
        }
        int politenessThreshold = plugin.getConfig().getInt("clans.chest.tax.leader-behavior-discount.politeness-threshold", 5);
        int playstyleThreshold = plugin.getConfig().getInt("clans.chest.tax.leader-behavior-discount.playstyle-threshold", 6);
        double discountPercent = plugin.getConfig().getDouble("clans.chest.tax.leader-behavior-discount.percent", 0.10);
        return LoveCore.service(dev.lovelace.lovecore.api.social.BehaviorLevels.class)
                .filter(levels -> levels.politenessLevel(leaderId.get()) >= politenessThreshold
                        || levels.playstyleLevel(leaderId.get()) >= playstyleThreshold)
                .map(levels -> 1.0 - discountPercent)
                .orElse(1.0);
    }

    private CompletableFuture<Void> maybeUnlockChestAsync(Clan clan) {
        if (!clan.isChestTaxLocked()) {
            return CompletableFuture.completedFuture(null);
        }
        long tax = weeklyChestTax(clan);
        if (clan.chestMoney() < tax) {
            return CompletableFuture.completedFuture(null);
        }
        clan.addChestMoney(-tax);
        clan.setTaxState(System.currentTimeMillis(), false);
        clan.setUnpaidTaxSince(0L);
        return storage.updateClanChestMoney(clan.id(), clan.chestMoney())
                .thenCompose(v -> storage.updateClanTaxState(clan.id(), clan.lastTaxAt(), false))
                .thenCompose(v -> storage.updateClanUnpaidTax(clan.id(), 0L))
                .thenRun(() -> getOnlineMembersWithPermission(clan, ClanPermission.BANK)
                        .forEach(p -> plugin.getMessages().send(p, "chest.tax-paid-manually")));
    }

    /**
     * Rolling weekly tax check: called periodically for every loaded clan.
     * Unrecognized clans have 0 tax. Recognized clans pay progressive upkeep.
     * If tax is unpaid past the grace period, the clan is automatically disbanded!
     */
    public void tickChestTaxes() {
        long weekMs = Duration.ofDays(7).toMillis();
        long now = System.currentTimeMillis();
        long gracePeriodMs = Duration.ofDays(plugin.getConfig().getLong("clans.chest.tax.grace-period-days", 3L)).toMillis();

        for (Clan clan : new ArrayList<>(clansById.values())) {
            if (plugin.getSiegeManager().isSettling(clan.id())) continue;
            // A clan that lost recognition pays no tax, so nothing else would ever unlock its chest.
            if (!clan.isRecognized() && (clan.isChestTaxLocked() || clan.getUnpaidTaxSince() > 0L)) {
                resetTaxPeriodAsync(clan).exceptionally(t -> {
                    plugin.getLogger().warning("Failed to clear chest tax debt of clan " + clan.id() + ": " + t.getMessage());
                    return null;
                });
                continue;
            }
            if (!isTaxApplicable(clan)) {
                continue;
            }

            // Проверяем: если налог не уплачен и льготный период истёк — клан распускается
            if (ChestTaxRules.graceExpired(clan.getUnpaidTaxSince(), now, gracePeriodMs)) {
                // War loot, rewards and the like add money without unlocking: pay the debt instead of disbanding.
                if (clan.isChestTaxLocked() && clan.chestMoney() >= weeklyChestTax(clan)) {
                    maybeUnlockChestAsync(clan).exceptionally(t -> {
                        plugin.getLogger().warning("Failed to persist chest tax for clan " + clan.id() + ": " + t.getMessage());
                        return null;
                    });
                    continue;
                }
                plugin.getLogger().warning("Клан " + clan.name() + " [" + clan.tag() + "] расформирован за неуплату налога!");
                onlineMembers(clan).forEach(p -> plugin.getMessages().send(p, "chest.tax-disband-announcement"));
                disbandClanAsync(clan, null).exceptionally(t -> {
                    plugin.getLogger().log(java.util.logging.Level.WARNING, "Failed to disband clan " + clan.id() + " for unpaid tax", t);
                    return null;
                });
                continue;
            }

            if (now - clan.lastTaxAt() < weekMs) {
                continue;
            }

            long tax = weeklyChestTax(clan);
            boolean paid = clan.chestMoney() >= tax;
            if (paid) {
                clan.addChestMoney(-tax);
                clan.setTaxState(now, false);
                clan.setUnpaidTaxSince(0L);
                storage.updateClanChestMoney(clan.id(), clan.chestMoney())
                        .thenCompose(v -> storage.updateClanTaxState(clan.id(), clan.lastTaxAt(), false))
                        .thenCompose(v -> storage.updateClanUnpaidTax(clan.id(), 0L))
                        .exceptionally(t -> {
                            plugin.getLogger().warning("Failed to persist chest tax for clan " + clan.id() + ": " + t.getMessage());
                            return null;
                        });
                onlineMembers(clan).forEach(p -> plugin.getMessages().send(p, "chest.tax-collected", Map.of("amount", CoinFormat.format(tax))));
            } else {
                clan.setTaxState(now, true);
                if (clan.getUnpaidTaxSince() == 0L) {
                    clan.setUnpaidTaxSince(now);
                }
                storage.updateClanTaxState(clan.id(), clan.lastTaxAt(), true)
                        .thenCompose(v -> storage.updateClanUnpaidTax(clan.id(), clan.getUnpaidTaxSince()))
                        .exceptionally(t -> {
                            plugin.getLogger().warning("Failed to persist chest tax for clan " + clan.id() + ": " + t.getMessage());
                            return null;
                        });

                long remaining = Math.max(0, gracePeriodMs - (now - clan.getUnpaidTaxSince()));
                long daysLeft = Math.max(1, java.util.concurrent.TimeUnit.MILLISECONDS.toDays(remaining));
                onlineMembers(clan).forEach(p -> plugin.getMessages().send(p, "chest.tax-locked-announcement",
                        Map.of("amount", CoinFormat.format(tax), "days", String.valueOf(daysLeft))));
            }
        }
    }

    /**
     * Starts a fresh tax week with no debt. Called whenever recognition changes: unrecognized clans are skipped
     * by the tax tick, so their old {@code lastTaxAt} would otherwise make them owe tax the moment they are recognized.
     */
    public CompletableFuture<Void> resetTaxPeriodAsync(Clan clan) {
        clan.setTaxState(System.currentTimeMillis(), false);
        clan.setUnpaidTaxSince(0L);
        return storage.updateClanTaxState(clan.id(), clan.lastTaxAt(), false)
                .thenCompose(v -> storage.updateClanUnpaidTax(clan.id(), 0L));
    }

    public java.util.stream.Stream<Player> onlineMembers(Clan clan) {
        return clan.members().keySet().stream().map(Bukkit::getPlayer).filter(Objects::nonNull);
    }

    // --- Clan chest (physical item storage) ---

    /** Full Bukkit inventory size backing the chest; unlocked rows are the first {@code chestRows() * 9} slots. */
    public static final int CHEST_MAX_SIZE = 54;

    public int maxChestRows() {
        return Math.min(plugin.getConfig().getInt("limits.max-chest-rows", Clan.MAX_CHEST_ROWS), Clan.MAX_CHEST_ROWS);
    }

    /** Loads (and caches) the clan's chest contents, always sized to {@link #CHEST_MAX_SIZE}. */
    public CompletableFuture<ItemStack[]> loadChestContentsAsync(Clan clan) {
        ItemStack[] cached = chestCache.get(clan.id());
        if (cached != null) {
            return CompletableFuture.completedFuture(cached);
        }
        long versionAtStart = chestCacheVersion.getOrDefault(clan.id(), 0L);
    return storage
        .loadChestContentsAsync(clan.id())
        .thenCompose(
            bytes ->
                plugin.supplySync(
                    () -> {
                      ItemStack[] contents =
                          InventorySerialization.deserialize(bytes, CHEST_MAX_SIZE);
                      if (chestCacheVersion.getOrDefault(clan.id(), 0L) == versionAtStart) {
                        chestCache.put(clan.id(), contents);
                      }
                      return contents;
                    }));
  }

  public void invalidateSiegeChest(UUID clanId) {
    chestCacheVersion.merge(clanId, 1L, Long::sum);
    chestCache.remove(clanId);
    }

    public CompletableFuture<Void> saveChestContentsAsync(UUID clanId, ItemStack[] contents) {
    if (!Bukkit.isPrimaryThread())
      return plugin.supplySync(() -> saveChestContentsAsync(clanId, contents)).thenCompose(f -> f);
        chestCacheVersion.merge(clanId, 1L, Long::sum);
        chestCache.put(clanId, contents);
        Inventory temp = Bukkit.createInventory(null, CHEST_MAX_SIZE);
        temp.setContents(contents);
        return storage.saveChestContentsAsync(clanId, InventorySerialization.serialize(temp));
    }

    /**
     * Reserves this clan's item chest for a single GUI session (ClanChestMenu or RaidLootMenu -
     * both read a snapshot into their own Inventory and overwrite the stored contents wholesale
     * on close). Returns false if another session already holds it; the caller must not open its
     * menu in that case. Always called and released on the main thread (command handlers / GUI
     * click handlers), so a plain Set is fine.
     */
    public boolean tryLockItemChest(UUID clanId) {
        return chestSessionLocks.add(clanId);
    }

    public void unlockItemChest(UUID clanId) {
        chestSessionLocks.remove(clanId);
    }

    /**
     * True while a ClanChestMenu/RaidLootMenu session holds this clan's item chest. Used by
     * {@link ClanTradeDeliveryManager} to avoid depositing a trade payout underneath an open
     * session - that write would land in the cache/DB but then be silently overwritten (the
     * payout lost) the moment the open session closes and persists its own, now-stale snapshot.
     */
    public boolean isItemChestLocked(UUID clanId) {
        return chestSessionLocks.contains(clanId);
    }

    /**
     * Merges {@code items} into the clan's chest (only its unlocked rows), stacking onto existing
     * items where possible. Used to settle a clan trade (§4.2) - both crediting the receiving
     * clan on accept and refunding the proposer on decline/cancel. Returns whatever didn't fit so
     * the caller can hand it back to a player instead of silently discarding it.
     */
    public CompletableFuture<List<ItemStack>> depositItemsToChestAsync(Clan clan, List<ItemStack> items) {
        if (clan == null || items == null || items.isEmpty()) {
            return CompletableFuture.completedFuture(List.of());
        }
        return loadChestContentsAsync(clan).thenCompose(contents -> {
            int unlocked = me.lovelace.loveclans.gui.ChestLayout.unlockedSlots(clan.chestRows(), contents.length);
            ItemStack[] unlockedPortion = new ItemStack[unlocked];
            System.arraycopy(contents, 0, unlockedPortion, 0, unlocked);
            Inventory temp = Bukkit.createInventory(null, Math.max(unlocked, 9));
            temp.setContents(unlockedPortion);

            List<ItemStack> leftovers = new ArrayList<>();
            for (ItemStack item : items) {
                if (item == null || item.getType().isAir()) continue;
                leftovers.addAll(temp.addItem(item.clone()).values());
            }

            ItemStack[] merged = contents.clone();
            System.arraycopy(temp.getContents(), 0, merged, 0, unlocked);
            return saveChestContentsAsync(clan.id(), merged).thenApply(v -> leftovers);
        });
    }

    public CompletableFuture<Clan> updateClanAsync(Clan clan) {
        if (clan == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Clan cannot be null."));
        return storage.saveClanAsync(clan).thenApply(ignored -> clan);
    }

    public void updateLastSeen(UUID playerId, long timestamp) {
        if (playerId == null) return;
        getPlayerClan(playerId).ifPresent(clan -> {
            clan.markSeen(playerId, timestamp);
            clan.member(playerId).ifPresent(member -> storage.saveMemberAsync(clan.id(), member));
        });
    }

    public boolean isClanFull(Clan clan) {
        if (clan == null) return true;
        return clan.members().size() >= maxMembers(clan);
    }

    public int maxMembers(Clan clan) {
        if (clan == null) return 0;
        if (!clan.isRecognized()) {
            return plugin.getConfig().getInt("limits.unrecognized-members", 5);
        }
        return plugin.getConfig().getInt("limits.base-members", 10)
                + clan.upgradeLevel(ClanUpgrade.MEMBERS) * plugin.getConfig().getInt("limits.members-per-upgrade", 3);
    }

    public int maxTerritories(Clan clan) {
        if (clan == null) return 0;
        // Extra territories are switched off: the clan grows through the size of its main claim.
        if (!plugin.getConfig().getBoolean("limits.extra-territories-enabled", false)) {
            return 1;
        }
        if (!clan.isRecognized()) {
            return 1; // Непризнанный клан ограничен только своей столицей
        }
        return plugin.getConfig().getInt("limits.base-territories", 4)
                + clan.level() * plugin.getConfig().getInt("limits.territories-per-level", 1);
    }

    public double experienceBonusMultiplier(Clan clan) {
        return 1.0D + plugin.getClanBonuses().experiencePercent(clan) / 100.0D;
    }

    public int maxUpgradeLevel(ClanUpgrade upgrade) {
        return plugin.getConfig().getInt("upgrades." + upgrade.name() + ".max-level", 1);
    }

    /** Online now, or seen within {@code influence.active-days}: the members that count for the experience tax. */
    public int activeMemberCount(Clan clan) {
        long now = System.currentTimeMillis();
        long window = plugin.getConfig().getLong("influence.active-days", 14L) * 86_400_000L;
        int active = 0;
        for (ClanMember member : clan.members().values()) {
            if (Bukkit.getPlayer(member.playerId()) != null || now - member.lastSeen() <= window) active++;
        }
        return active;
    }

    /** Experience tax multiplier for this clan right now (1.0 = nothing taken). */
    public double experienceTaxFactor(Clan clan) {
        var cfg = plugin.getConfig();
        return ExperienceMath.taxFactor(activeMemberCount(clan),
                cfg.getInt("leveling.experience-tax.free-members", 5),
                cfg.getDouble("leveling.experience-tax.per-member", 0.03D),
                cfg.getDouble("leveling.experience-tax.min-factor", 0.4D));
    }

    private double[] difficultyFactors() {
        double[] factors = new double[64];
        var section = plugin.getConfig().getConfigurationSection("leveling.difficulty");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                try {
                    int level = Integer.parseInt(key);
                    if (level >= 0 && level < factors.length) factors[level] = section.getDouble(key);
                } catch (NumberFormatException ignored) {
                    // "after" and other non-level keys
                }
            }
        }
        return factors;
    }

    public long experienceForLevel(int level) {
        return ExperienceMath.thresholdFor(level,
                plugin.getConfig().getDouble("leveling.base-exp", 1000D),
                plugin.getConfig().getDouble("leveling.multiplier", 1.35D),
                difficultyFactors(),
                plugin.getConfig().getDouble("leveling.difficulty.after", 3.5D));
    }

    public List<Clan> topClansByLevel(int limit) {
        return clansById.values().stream()
                .sorted(Comparator.comparingInt(Clan::level).thenComparingLong(Clan::experience).reversed())
                .limit(limit)
                .toList();
    }

    private void indexClan(Clan clan) {
        if (clan == null) return;
        clansById.put(clan.id(), clan);
        clanByTag.put(normalizeTag(clan.tag()), clan.id());
        for (UUID playerId : clan.members().keySet()) {
            clanByPlayer.put(playerId, clan.id());
        }
        for (ClanTerritory territory : clan.territories()) {
            indexTerritory(territory, clan.id());
        }
    }

    /**
     * Переиндексирует чанки всех территорий всех загруженных кланов. Территории индексируются
     * по геометрии из LoveClaims ({@link #territoryChunks}), поэтому если на момент {@link
     * #loadAsync()} хук ещё не был готов (см. {@code LoveClansPlugin#retryAdvancedClaimsHook}),
     * все территории останутся неиндексированными до вызова этого метода вручную — LoveClansPlugin
     * зовёт его из колбэка успешной повторной попытки.
     */
    public void reindexAllTerritories() {
        clanByTerritory.clear();
        for (Clan clan : clansById.values()) {
            for (ClanTerritory territory : clan.territories()) {
                indexTerritory(territory, clan.id());
            }
        }
    }

    private void unindexClan(Clan clan) {
        if (clan == null) return;
        chestCache.remove(clan.id());
        clansById.remove(clan.id());
        clanByTag.remove(normalizeTag(clan.tag()));
        for (UUID playerId : clan.members().keySet()) {
            clanByPlayer.remove(playerId);
        }
        for (ClanTerritory territory : clan.territories()) {
            unindexTerritory(territory);
        }
    }

    /**
     * Регистрирует территорию во всех чанках, которые покрывает её область (bounding box).
     * Территория занимает область ~71x71 (см. claim-radius), которая может пересекать
     * несколько чанков, поэтому регистрировать её только по одному чанку нельзя — иначе
     * getClanAt и проверка повторного захвата будут работать лишь на части территории.
     */
    private void indexTerritory(ClanTerritory territory, UUID clanId) {
        if (territory == null || clanId == null) return;
        for (TerritoryKey key : territoryChunks(territory)) {
            clanByTerritory.put(key, clanId);
        }
    }

    /**
     * Удаляет территорию из всех чанков, которые она покрывает. Симметрично {@link #indexTerritory}.
     */
    private void unindexTerritory(ClanTerritory territory) {
        if (territory == null) return;
        List<TerritoryKey> chunks = territoryChunks(territory);
        if (chunks.isEmpty()) {
            if (territory.bannerX() != null && territory.bannerZ() != null && territory.world() != null) {
                World world = Bukkit.getWorld(territory.world());
                if (world != null) {
                    int bannerY = territory.bannerY() != null ? territory.bannerY() : 64;
                    BoundingBox box = AdvancedClaimsHook.computeTerritoryBounds(plugin, territory.bannerX(), bannerY, territory.bannerZ(), world);
                    int minCX = (int) box.getMinX() >> 4;
                    int maxCX = (int) box.getMaxX() >> 4;
                    int minCZ = (int) box.getMinZ() >> 4;
                    int maxCZ = (int) box.getMaxZ() >> 4;
                    for (int cx = minCX; cx <= maxCX; cx++) {
                        for (int cz = minCZ; cz <= maxCZ; cz++) {
                            clanByTerritory.remove(new TerritoryKey(territory.world(), cx, cz));
                        }
                    }
                }
            }
            clanByTerritory.remove(territory.key());
            if (territory.clanId() != null && territory.world() != null) {
                clanByTerritory.entrySet().removeIf(entry ->
                        entry.getValue().equals(territory.clanId()) && entry.getKey().world().equals(territory.world()));
            }
            return;
        }
        for (TerritoryKey key : chunks) {
            clanByTerritory.remove(key);
        }
    }

    /**
     * Возвращает список ключей всех чанков, которые пересекает область территории.
     */
    private List<TerritoryKey> territoryChunks(ClanTerritory territory) {
        Optional<BoundingBox> box = plugin.getAdvancedClaimsHook().boundingBoxOf(territory);
        if (box.isEmpty()) {
            // LoveClaims сейчас недоступен или приват был удалён в обход LoveClans — территория
            // не индексируется ни в один чанк, пока геометрия не появится снова. Молча считать
            // её покрывающей один чанк (как раньше — по territory.key()) означало бы отдать
            // остальную площадь территории как ничейную землю.
            plugin.getLogger().warning("Territory " + territory.id() + " has no resolvable geometry "
                    + "(LoveClaims claim " + territory.advancedClaimId() + " not found) — not indexed.");
            return List.of();
        }
        List<TerritoryKey> keys = new ArrayList<>();
        int minCX = (int) box.get().getMinX() >> 4;
        int maxCX = (int) box.get().getMaxX() >> 4;
        int minCZ = (int) box.get().getMinZ() >> 4;
        int maxCZ = (int) box.get().getMaxZ() >> 4;
        for (int cx = minCX; cx <= maxCX; cx++) {
            for (int cz = minCZ; cz <= maxCZ; cz++) {
                keys.add(new TerritoryKey(territory.world(), cx, cz));
            }
        }
        return keys;
    }

    private void requireRank(Clan clan, UUID playerId, ClanRank minimum) {
        if (clan == null || playerId == null || minimum == null)
            throw new IllegalStateException("clan.not-in-clan");
        ClanMember member = clan.member(playerId).orElseThrow(() -> new IllegalStateException("clan.not-in-clan"));
        if (!member.rank().atLeast(minimum)) {
            throw new IllegalStateException("clan.rank-too-low");
        }
    }

    // Тег и название проходят одну и ту же проверку, что и диалог (длина, символы, мат, реклама), поэтому
    // ответ API, знамени основания и диалога совпадают. Тег занят или нет, проверяют сами вызывающие места.
    private void validateTag(String tag) {
        plugin.inputValidator().firstProblem(me.lovelace.loveclans.util.ClanInputValidator.Field.TAG, tag, t -> false)
                .ifPresent(problem -> { throw new IllegalStateException("clan." + problem); });
    }

    // Название клана рендерится напрямую (без экранирования) через PlaceholderAPIHook для других
    // плагинов, поэтому, как и тег, оно должно проходить проверку по белому списку символов —
    // иначе игрок сможет внедрить MiniMessage/легаси цветовые коды или управляющие последовательности
    // в чужой чат/скорборд через placeholder clans_name.
    private void validateName(String name) {
        plugin.inputValidator().firstProblem(me.lovelace.loveclans.util.ClanInputValidator.Field.NAME, name, t -> false)
                .ifPresent(problem -> { throw new IllegalStateException("clan." + problem); });
    }

    private String normalizeTag(String tag) {
        if (tag == null) return "";
        return tag.toLowerCase(Locale.ROOT);
    }

    public ClanItemFactory getClanItemFactory() {
        return clanItemFactory;
    }
}