package me.lovelace.loveclans;

import me.lovelace.loveclans.api.LoveClansAPI;
import me.lovelace.loveclans.command.ClanCommand;
import me.lovelace.loveclans.command.ClansAdminCommand;
import me.lovelace.loveclans.manager.GuiManager;
import me.lovelace.loveclans.integration.AdvancedClaimsHook;
import me.lovelace.loveclans.integration.NpcBindings;
import me.lovelace.loveclans.integration.NpcService;
import me.lovelace.loveclans.integration.LoveHuntBountyBridge;
import me.lovelace.loveclans.integration.PlaceholderAPIHook;
import me.lovelace.loveclans.listener.ArtifactListener;
import me.lovelace.loveclans.listener.ClanBannerListener;
import me.lovelace.loveclans.listener.ChatInputListener;
import me.lovelace.loveclans.listener.ClanProtectionListener;
import me.lovelace.loveclans.listener.CombatListener;
import me.lovelace.loveclans.listener.GuildmasterListener;
import me.lovelace.loveclans.listener.ContractListener;
import me.lovelace.loveclans.listener.DirectionEffectListener;
import me.lovelace.loveclans.listener.UpgradeListener;
import me.lovelace.loveclans.listener.PlayerConnectionListener;
import me.lovelace.loveclans.listener.SiegeCampListener;
import me.lovelace.loveclans.listener.ShieldColorListener;
import me.lovelace.loveclans.manager.AfkManager;
import me.lovelace.loveclans.manager.ArtifactManager;
import me.lovelace.loveclans.manager.ClanManager;
import me.lovelace.loveclans.manager.ClanBannerReplacementService;
import me.lovelace.loveclans.manager.ClanRecognitionService;
import me.lovelace.loveclans.manager.ConflictArchive;
import me.lovelace.loveclans.manager.ServerTradeManager;
import me.lovelace.loveclans.manager.PlayerPreferencesManager;
import me.lovelace.loveclans.manager.ContractManager;
import me.lovelace.loveclans.manager.ClanTradeDeliveryManager;
import me.lovelace.loveclans.manager.ClanTradeManager;
import me.lovelace.loveclans.manager.ClanTradeSessionManager;
import me.lovelace.loveclans.manager.DiplomacyManager;
import me.lovelace.loveclans.manager.upgrade.ClanBonusService;
import me.lovelace.loveclans.manager.upgrade.GuildRewardService;
import me.lovelace.loveclans.manager.upgrade.UpgradeOfferManager;
import me.lovelace.loveclans.storage.UpgradeStore;
import me.lovelace.loveclans.manager.RaidManager;
import me.lovelace.loveclans.manager.RitualManager;
import me.lovelace.loveclans.manager.ShieldColorManager;
import me.lovelace.loveclans.manager.SiegeManager;
import me.lovelace.loveclans.manager.SpiritManager;
import me.lovelace.loveclans.manager.SuccessionManager;
import me.lovelace.loveclans.manager.WarManager;
import me.lovelace.loveclans.service.MessageService;
import me.lovelace.loveclans.storage.ClanStorage;
import me.lovelace.loveclans.storage.DatabaseManager;
import me.lovelace.loveclans.storage.SqlClanStorage;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.PluginManager;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import me.lovelace.loveclans.model.Clan;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class LoveClansPlugin extends JavaPlugin {
    private ClanBannerListener bannerListener;

    /** The banner counter, or null before the listeners are registered. */
    public ClanBannerListener getBannerListener() {
        return bannerListener;
    }

    private static final int LOVECLAIMS_INIT_RETRY_ATTEMPTS = 6;
    private static final long LOVECLAIMS_INIT_RETRY_DELAY_TICKS = 20L * 5L;

    private DatabaseManager databaseManager;
    private me.lovelace.loveclans.dialog.ClanDialogs clanDialogs;
    private me.lovelace.loveclans.integration.NameCheck nameCheck;
    private ClanStorage storage;
    private ConflictArchive conflictArchive;
    private MessageService messages;
    private ClanManager clanManager;
    private WarManager warManager;
    private SiegeManager siegeManager;
    private RaidManager raidManager;
    private me.lovelace.loveclans.activity.ActivityManager activityManager;
    private me.lovelace.loveclans.history.HistoryManager historyManager;
    private final me.lovelace.loveclans.activity.ConflictParticipants conflictParticipants = new me.lovelace.loveclans.activity.ConflictParticipants();
    private RitualManager ritualManager;
    private ClanRecognitionService recognitionService;
    private me.lovelace.loveclans.service.GuildmasterShop guildmasterShop;
    private ClanBannerReplacementService bannerReplacementService;
    private me.lovelace.loveclans.manager.PeaceService peaceService;
    private me.lovelace.loveclans.storage.ConflictCooldownStore conflictCooldownStore;
    private SuccessionManager successionManager;
    private SpiritManager spiritManager;
    private me.lovelace.loveclans.service.SoundService soundService;
    private me.lovelace.loveclans.service.GuildShieldService guildShieldService;
    private me.lovelace.loveclans.service.CapitalRelocationService capitalRelocationService;
    private UpgradeStore upgradeStore;
    private UpgradeOfferManager upgradeOffers;
    private GuildRewardService guildRewards;
    private ClanBonusService clanBonuses;
    private AfkManager afkManager;
    private PlayerPreferencesManager playerPreferencesManager;
    private ArtifactManager artifactManager;
    private GuiManager guiManager;
    private ShieldColorManager shieldColorManager;
    private AdvancedClaimsHook advancedClaimsHook;
    private ContractManager contractManager;
    private DiplomacyManager diplomacyManager;
    private me.lovelace.loveclans.manager.diplomacy.DiplomacyDriftService diplomacyDriftService;
    private me.lovelace.loveclans.manager.ModifierManager modifierManager;
    private me.lovelace.loveclans.manager.ClanGiftManager clanGiftManager;
    private ClanTradeManager clanTradeManager;
    private ClanTradeSessionManager clanTradeSessionManager;
    private ClanTradeDeliveryManager clanTradeDeliveryManager;
    private ServerTradeManager serverTradeManager;
    private NpcService npcService;
    private ClanProtectionListener clanProtectionListener;
    private me.lovelace.loveclans.integration.VesuvioAntiCheatHook vesuvioHook;
    private BukkitTask heartbeatTask;
    private BukkitTask warTickTask;
    private me.lovelace.loveclans.command.ClanCommand clanCommand;
    private final Map<UUID, BiConsumer<String, Boolean>> chatInputListeners = new ConcurrentHashMap<>();

    @Override
    public void onEnable() {
        // Apply the bundled style update before any module reads its documents.
        try {
            Class.forName("dev.lovelace.lovecore.gui.GuiStyles")
                    .getMethod("migrate", org.bukkit.plugin.java.JavaPlugin.class).invoke(null, this);
        } catch (java.lang.reflect.InvocationTargetException error) {
            throw new IllegalStateException("Обновление оформления остановлено; проверьте конфиги и резервные копии", error.getCause());
        } catch (ReflectiveOperationException error) {
            getLogger().warning("Оформление не обновлено: обновите LoveCore. Причина: " + error);
        }

        saveDefaultConfig();

        messages = new MessageService(this);
        messages.reload();

        databaseManager = new DatabaseManager(this);
        databaseManager.initialize();
        storage = new SqlClanStorage(databaseManager);
        conflictCooldownStore = new me.lovelace.loveclans.storage.ConflictCooldownStore(this, databaseManager.dataSource());

        nameCheck = new me.lovelace.loveclans.integration.NameCheck(
                new me.lovelace.loveclans.integration.ChatFilterBridge(),
                () -> getConfig().getBoolean("clans.name-check.enabled", true));
        clanDialogs = new me.lovelace.loveclans.dialog.ClanDialogs(this);
        clanManager = new ClanManager(this, storage);
        conflictArchive = new ConflictArchive(this);
        warManager = new WarManager(this);
        siegeManager = new SiegeManager(this);
        raidManager = new RaidManager(this);
        activityManager = new me.lovelace.loveclans.activity.ActivityManager(this, databaseManager);
        historyManager = new me.lovelace.loveclans.history.HistoryManager(this, databaseManager);
        ritualManager = new RitualManager(this);
        successionManager = new SuccessionManager(this);
        soundService = new me.lovelace.loveclans.service.SoundService(this);
        guildShieldService = new me.lovelace.loveclans.service.GuildShieldService(this);
        capitalRelocationService = new me.lovelace.loveclans.service.CapitalRelocationService(this);
        spiritManager = new SpiritManager(this);
        upgradeStore = new UpgradeStore(databaseManager);
        guildRewards = new GuildRewardService(this, upgradeStore);
        upgradeOffers = new UpgradeOfferManager(this, upgradeStore);
        clanBonuses = new ClanBonusService(this);
        afkManager = new AfkManager(this);
        playerPreferencesManager = new PlayerPreferencesManager(this);
        artifactManager = new ArtifactManager(this);
        guiManager = new GuiManager(this);
        shieldColorManager = new ShieldColorManager(this);
        advancedClaimsHook = new AdvancedClaimsHook(this);
        npcService = new NpcService(this::getConfig, message -> getLogger().warning(message));
        migrateNpcBindings();
        contractManager = new ContractManager(this, storage);
        recognitionService = new ClanRecognitionService(this);
        guildmasterShop = new me.lovelace.loveclans.service.GuildmasterShop(this);
        bannerReplacementService = new ClanBannerReplacementService(this);
        peaceService = new me.lovelace.loveclans.manager.PeaceService(this);
        diplomacyManager = new DiplomacyManager(this, storage);
        diplomacyDriftService = new me.lovelace.loveclans.manager.diplomacy.DiplomacyDriftService(this);
        modifierManager = new me.lovelace.loveclans.manager.ModifierManager(this, storage);
        clanGiftManager = new me.lovelace.loveclans.manager.ClanGiftManager(this);
        clanTradeManager = new ClanTradeManager(this, storage);
        clanTradeSessionManager = new ClanTradeSessionManager(this);
        clanTradeDeliveryManager = new ClanTradeDeliveryManager(this, storage);
        serverTradeManager = new ServerTradeManager(this);

        // Хук LoveClaims инициализируется здесь, ДО clanManager.loadAsync() — территории
        // индексируют свои чанки по геометрии из LoveClaims (territoryChunks -> boundingBoxOf),
        // и если хук поднять позже загрузки, каждая территория на сервере окажется
        // непроиндексированной до первого /clan reload. softdepend гарантирует, что LoveClaims
        // уже прошёл собственный onEnable к этому моменту — обычно этого достаточно; на случай,
        // если LoveClaimsAPI всё же не готов (см. комментарий в initialize()), есть повторная
        // попытка, которая при успехе сама переиндексирует уже загруженные территории.
        try {
            if (Bukkit.getPluginManager().isPluginEnabled("LoveClaims")) {
                advancedClaimsHook.initialize();
                if (advancedClaimsHook.enabled()) {
                    getLogger().info("Успешная интеграция с LoveClaimsAPI!");
                } else {
                    retryAdvancedClaimsHook(LOVECLAIMS_INIT_RETRY_ATTEMPTS);
                }
            }
        } catch (Throwable t) {
            getLogger().warning("Не удалось инициализировать хук LoveClaims: " + t.getMessage());
        }

        clanManager.loadAsync()
                .thenCompose(v -> diplomacyManager.loadAsync())
                .thenCompose(v -> modifierManager.loadAsync())
                .thenCompose(v -> siegeManager.loadAsync())
                .thenAcceptAsync(savedSieges -> {
            // Sieges are restored below; the pair cooldowns of all conflict types survive restart.
            warManager.loadCooldowns();
            siegeManager.loadCooldowns();
            raidManager.loadCooldowns();
            activityManager.load();
            runSync(() -> {
                // A crash mid-raid leaves the raid chest in the world: put the ground back
                raidManager.recoverOrphanChests();
                clanManager.healMissingHomes();
                // After a crash LoveClaims may still hold "under siege" on territories of conflicts that no longer
                // exist (onDisable never ran); nothing is running yet, so every siege flag is stale.
                for (me.lovelace.loveclans.model.Clan clan : clanManager.getAllClans()) {
                    for (me.lovelace.loveclans.model.ClanTerritory territory : clan.territories()) {
                        if (territory.advancedClaimId() != null) {
                            advancedClaimsHook.setSiegeMode(territory.advancedClaimId(), false);
                        }
                    }
                }
                siegeManager.restore(savedSieges);
                LoveClansAPI.init(this);

                registerCommands();
                registerListeners();
                registerIntegrations();

                contractManager.loadAsync().exceptionally(t -> {
                    getLogger().warning("Не удалось загрузить клановые контракты: " + t.getMessage());
                    return null;
                });

                clanTradeManager.loadAsync().exceptionally(t -> {
                    getLogger().warning("Не удалось загрузить клановую торговлю: " + t.getMessage());
                    return null;
                });

                clanTradeDeliveryManager.loadAsync().exceptionally(t -> {
                    getLogger().warning("Не удалось загрузить отложенные доставки по сделкам: " + t.getMessage());
                    return null;
                });

                // Скупки: загружает текущий заказ и раз в минуту проверяет расписание (Пн/Ср/Пт).
                serverTradeManager.start();

                // Модификаторы клана (репарации, щиты, дебаффы) — проверка и выплата дани раз в 10 минут
                Bukkit.getScheduler().runTaskTimer(this, () -> {
                    try {
                        modifierManager.tickDaily();
                    } catch (Throwable t) {
                        getLogger().log(java.util.logging.Level.SEVERE, "Clan modifier tick failed", t);
                    }
                }, 20L * 15L, 20L * 60L * 10L);

                // Щиты гильдии истекают лениво; раз в 30 секунд сообщаем клану, что щит спал.
                Bukkit.getScheduler().runTaskTimer(this, () -> {
                    try {
                        modifierManager.checkShieldExpiry();
                    } catch (Throwable t) {
                        getLogger().log(java.util.logging.Level.WARNING, "Guild shield expiry check failed", t);
                    }
                }, 20L * 30L, 20L * 30L);

                // Территории без advancedClaimId (заведены до того, как LoveClaims стал
                // обязательным для клановых территорий) — довести до нормального состояния,
                // если ядро сейчас доступно. Не влияет на территории с уже проставленным
                // claim'ом — метод пропускает их сразу.
                clanManager.migrateTerritoriesWithoutClaim();

                spiritManager.start();
                successionManager.start();
                guildRewards.load(upgradeStore.loadRewards());
                upgradeOffers.load();
                guildRewards.backfill(clanManager.getAllClans());
                upgradeOffers.topUpAll();
                // Milestone rewards (treasury, members, age, wars, alliances, founding) are polled:
                // cheap, idempotent, and it catches every source of the underlying numbers.
                Bukkit.getScheduler().runTaskTimer(this, () -> {
                    try {
                        for (me.lovelace.loveclans.model.Clan clan : clanManager.getAllClans()) {
                            guildRewards.grantPioneerIfFirst(clan, clanManager.getAllClans(), true);
                            guildRewards.checkMilestones(clan);
                        }
                    } catch (Throwable t) {
                        getLogger().log(java.util.logging.Level.WARNING, "Guild reward check failed", t);
                    }
                }, 20L * 30L, 20L * 30L);
                diplomacyDriftService.start();

                // Еженедельный налог сундука (§2.2) — не привязан к календарному понедельнику
                // (см. ClanManager#tickChestTaxes), поэтому достаточно проверять раз в час.
                Bukkit.getScheduler().runTaskTimer(this, () -> {
                    try {
                        clanManager.tickChestTaxes();
                    } catch (Throwable t) {
                        getLogger().log(java.util.logging.Level.SEVERE, "Chest tax tick failed", t);
                    }
                }, 20L * 60L * 60L, 20L * 60L * 60L);

                // Истечение контрактов (§1.3) - проверяет дедлайны недельных/месячных обетов и применяет
                // штраф/авто-сдачу. Меню и выбор обета дополнительно «закрывают» просроченный обет сами
                // (ContractManager#settleExpired), так что редкий тик ничего не блокирует.
                long contractTickTicks = 20L * 60L * Math.max(1, getConfig().getInt("clans.contracts.tick-interval-minutes", 5));
                Bukkit.getScheduler().runTaskTimer(this, () -> {
                    try {
                        contractManager.tickContracts();
                    } catch (Throwable t) {
                        getLogger().log(java.util.logging.Level.SEVERE, "Contract tick failed", t);
                    }
                }, contractTickTicks, contractTickTicks);

                // Activity totals live in memory and reach the database in one batch every 30 seconds
                long activityFlushTicks = 20L * Math.max(10, getConfig().getInt("activity.flush-seconds", 30));
                Bukkit.getScheduler().runTaskTimer(this, () -> {
                    try {
                        activityManager.flushAsync();
                    } catch (Throwable t) {
                        getLogger().log(java.util.logging.Level.SEVERE, "Activity flush failed", t);
                    }
                }, activityFlushTicks, activityFlushTicks);

                // Прогресс обетов пишется в БД не на каждое действие, а пачкой раз в N секунд.
                long contractFlushTicks = 20L * Math.max(5, getConfig().getInt("clans.contracts.progress-flush-seconds", 30));
                Bukkit.getScheduler().runTaskTimer(this, () -> {
                    try {
                        contractManager.flushDirty();
                    } catch (Throwable t) {
                        getLogger().log(java.util.logging.Level.SEVERE, "Contract progress flush failed", t);
                    }
                }, contractFlushTicks, contractFlushTicks);

                // Доставка по завершённым клановым сделкам (§4.2) - раз в retry-seconds пытается
                // зачислить каждую доставку, чей 10-минутный срок уже наступил; если сундук
                // получателя заполнен, доставка остаётся в очереди и повторяется на следующем тике.
                long tradeDeliveryTicks = 20L * Math.max(5, getConfig().getInt("clans.trade.delivery.retry-seconds", 60));
                Bukkit.getScheduler().runTaskTimer(this, () -> {
                    try {
                        clanTradeDeliveryManager.tick();
                    } catch (Throwable t) {
                        getLogger().log(java.util.logging.Level.SEVERE, "Clan trade delivery tick failed", t);
                    }
                }, tradeDeliveryTicks, tradeDeliveryTicks);

                // Свежесть боевых заслуг: победы выветриваются просто от хода времени,
                // а не только когда случился новый конфликт, поэтому её приходится
                // пересчитывать по таймеру, а не по событию.
                long freshnessTicks = 20L * 60L * Math.max(5, getConfig().getInt("history.freshness-refresh-minutes", 30));
                Bukkit.getScheduler().runTaskTimer(this, this::refreshConflictFreshness, 20L * 30L, freshnessTicks);

                // Ритуалы отключены (mechanics.rituals.enabled: false) - тикать нечему, задачу не заводим вовсе.
                if (ritualManager.enabled()) {
                    heartbeatTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
                        try {
                            ritualManager.tick();
                        } catch (Throwable t) {
                            getLogger().log(java.util.logging.Level.SEVERE, "Ritual tick failed", t);
                        }
                    }, 20L * 60L, 20L * 60L);
                }

                // Войны тикают раз в секунду (а не раз в минуту, как ritualManager) - иначе
                // отсчёт до капитуляции и подсветка врагов на территории обновлялись бы слишком
                // редко, чтобы выглядеть как живой таймер/эффект.
                warTickTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
                    try {
                        warManager.tick();
                    } catch (Throwable t) {
                        getLogger().log(java.util.logging.Level.SEVERE, "War tick failed", t);
                    }
                    try {
                        siegeManager.tick();
                    } catch (Throwable t) {
                        getLogger().log(java.util.logging.Level.SEVERE, "Siege tick failed", t);
                    }
                    try {
                        raidManager.tick();
                    } catch (Throwable t) {
                        getLogger().log(java.util.logging.Level.SEVERE, "Raid tick failed", t);
                    }
                    try {
                        if (clanProtectionListener != null) {
                            clanProtectionListener.updateGlowingPlayers();
                        }
                    } catch (Throwable t) {
                        getLogger().log(java.util.logging.Level.SEVERE, "Glow update failed", t);
                    }
                }, 20L, 20L);
            });
        }).exceptionally(throwable -> {
            getLogger().log(java.util.logging.Level.SEVERE, "КРИТИЧЕСКАЯ ОШИБКА ЗАГРУЗКИ ПЛАГИНА", throwable);
            Bukkit.getPluginManager().disablePlugin(this);
            return null;
        });
    }

    /**
     * Повторяет попытку инициализации хука LoveClaims с задержкой, пока не останется
     * попыток или LoveClaims не отключится. Нужно потому, что LoveClaimsAPI может
     * стать готовым позже одного фиксированного ретрая (например, при медленной
     * загрузке базы данных LoveClaims).
     */
    private void retryAdvancedClaimsHook(int attemptsLeft) {
        if (attemptsLeft <= 0) {
            getLogger().warning("LoveClaimsAPI так и не инициализировался — интеграция отключена.");
            return;
        }
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!Bukkit.getPluginManager().isPluginEnabled("LoveClaims")) {
                getLogger().warning("LoveClaims был отключён во время инициализации — интеграция отключена.");
                return;
            }
            advancedClaimsHook.initialize();
            if (advancedClaimsHook.enabled()) {
                getLogger().info("Успешная интеграция с LoveClaimsAPI (повторная попытка)!");
                // Территории, загруженные до этой попытки, индексировались вхолостую
                // (territoryChunks не мог получить геометрию) — досчитываем сейчас, и заодно
                // довозаём claim тем территориям, что были заведены совсем без него.
                clanManager.reindexAllTerritories();
                clanManager.migrateTerritoriesWithoutClaim();
            } else {
                retryAdvancedClaimsHook(attemptsLeft - 1);
            }
        }, LOVECLAIMS_INIT_RETRY_DELAY_TICKS);
    }

    @Override
    public void onDisable() {
        mainCalls.close();
        HandlerList.unregisterAll(this);
        // Drop the cross-plugin callback so LoveTrades doesn't keep calling into a disabled
        // plugin's ClanManager/WarManager if LoveClans is reloaded without a full server restart.
        // LoveTrades#setClanIntegration(null) is known to NPE internally on some LoveTrades builds
        // (it dereferences the argument unconditionally) - wrapped so that a bug in a third-party
        // plugin can never abort the rest of our own shutdown (task cancellation, DB close, etc.).
        try {
            if (Bukkit.getPluginManager().isPluginEnabled("LoveTrades")) {
                org.bukkit.plugin.Plugin loveTradesPlugin = Bukkit.getPluginManager().getPlugin("LoveTrades");
                if (loveTradesPlugin instanceof me.lovelace.loveTrades.LoveTrades loveTrades) {
                    loveTrades.setClanIntegration(null);
                }
            }
        } catch (Exception e) {
            getLogger().warning("Не удалось сбросить интеграцию LoveTrades при отключении: " + e.getMessage());
        }
        if (heartbeatTask != null) {
            heartbeatTask.cancel();
        }
        if (warTickTask != null) {
            warTickTask.cancel();
        }
        if (spiritManager != null) {
            spiritManager.stop();
        }
        if (successionManager != null) {
            successionManager.stop();
        }
        if (diplomacyDriftService != null) {
            diplomacyDriftService.stop();
        }
        // Войны и набеги завершаются. Осады сохраняют остатки времени и журнал местности,
        // чтобы возобновиться после запуска без дубликатов моделей и наград.
        if (warManager != null) {
            warManager.shutdown();
        }
        if (siegeManager != null) {
            siegeManager.shutdown();
        }
        if (raidManager != null) {
            raidManager.shutdown();
        }
        LoveClansAPI.shutdown();
        if (playerPreferencesManager != null) {
            playerPreferencesManager.save();
        }
        // Debounced contract progress must reach the database before it is closed: close() waits for
        // the writes that are already queued, so submitting them here is enough.
        if (contractManager != null) {
            contractManager.flushDirty();
        }
        if (activityManager != null) {
            activityManager.flushNow();
        }
        if (databaseManager != null) {
            databaseManager.close();
        }
    }

    public DatabaseManager getDatabaseManager() {
        return databaseManager;
    }

    public MessageService getMessages() {
        return messages;
    }

    public me.lovelace.loveclans.dialog.ClanDialogs getClanDialogs() {
        return clanDialogs;
    }

    /** Limits are read on every call so a /reload of config.yml applies at once. */
    public me.lovelace.loveclans.util.ClanNameRules.Limits nameLimits() {
        return new me.lovelace.loveclans.util.ClanNameRules.Limits(
                getConfig().getInt("clans.name.min-length", 4),
                getConfig().getInt("clans.name.max-length", 10),
                getConfig().getString("clans.name.pattern", "^[\\p{L}\\p{N} _-]+$"));
    }

    public me.lovelace.loveclans.util.ClanNameRules.Limits tagLimits() {
        return new me.lovelace.loveclans.util.ClanNameRules.Limits(
                getConfig().getInt("clans.tag.min-length", 3),
                getConfig().getInt("clans.tag.max-length", 6),
                getConfig().getString("clans.tag.pattern", "^[A-Za-z0-9_]+$"));
    }

    /** Length, characters, swearing and advertising of a clan name or tag, in one place. */
    public me.lovelace.loveclans.util.ClanInputValidator inputValidator() {
        return new me.lovelace.loveclans.util.ClanInputValidator(nameLimits(), tagLimits(), nameCheck);
    }

    public ClanStorage getStorage() {
        return storage;
    }

    public ClanManager getClanManager() {
        return clanManager;
    }

    /**
     * Пересчитывает свежесть заслуг всех кланов и обновляет кэшированное влияние.
     * Без этого распад влияния случался бы только в момент нового конфликта.
     */
    private void refreshConflictFreshness() {
        for (Clan clan : clanManager.getAllClans()) {
            UUID clanId = clan.id();
            conflictArchive.refreshFreshnessAsync(clanId).thenAccept(ignored -> runSync(() ->
                    clanManager.getClanById(clanId).ifPresent(current ->
                            clanManager.recalculateInfluenceAsync(current).exceptionally(throwable -> {
                                getLogger().log(java.util.logging.Level.WARNING,
                                    "Не удалось пересчитать влияние клана после распада заслуг", throwable);
                                return null;
                            }))));
        }
    }

    public ConflictArchive getConflictArchive() {
        return conflictArchive;
    }

    public WarManager getWarManager() {
        return warManager;
    }

    public SiegeManager getSiegeManager() {
        return siegeManager;
    }

    public me.lovelace.loveclans.activity.ActivityManager getActivityManager() {
        return activityManager;
    }

    public me.lovelace.loveclans.history.HistoryManager getHistoryManager() {
        return historyManager;
    }

    public me.lovelace.loveclans.activity.ConflictParticipants getConflictParticipants() {
        return conflictParticipants;
    }

    public RaidManager getRaidManager() {
        return raidManager;
    }

    public RitualManager getRitualManager() {
        return ritualManager;
    }

    public SuccessionManager getSuccessionManager() {
        return successionManager;
    }

    public me.lovelace.loveclans.service.GuildShieldService getGuildShieldService() {
        return guildShieldService;
    }

    public me.lovelace.loveclans.service.CapitalRelocationService getCapitalRelocationService() {
        return capitalRelocationService;
    }

    public me.lovelace.loveclans.service.SoundService getSoundService() {
        return soundService;
    }

    public SpiritManager getSpiritManager() {
        return spiritManager;
    }

    public UpgradeOfferManager getUpgradeOffers() {
        return upgradeOffers;
    }

    public GuildRewardService getGuildRewards() {
        return guildRewards;
    }

    public ClanBonusService getClanBonuses() {
        return clanBonuses;
    }

    public PlayerPreferencesManager getPlayerPreferencesManager() {
        return playerPreferencesManager;
    }

    public AfkManager getAfkManager() {
        return afkManager;
    }

    public ArtifactManager getArtifactManager() {
        return artifactManager;
    }

    /** Read by LoveCore's {@code /menutest} (reflection, no API dependency). */
    public java.util.Map<String, java.util.function.BiConsumer<org.bukkit.entity.Player, java.util.Set<String>>> menuPreviews() {
        return me.lovelace.loveclans.gui.ClanMenuPreviews.previews(this);
    }

    public java.util.Map<String, java.util.List<String>> menuPreviewStates() {
        return me.lovelace.loveclans.gui.ClanMenuPreviews.states(this);
    }

    public GuiManager getGuiManager() {
        return guiManager;
    }

    public ShieldColorManager getShieldColorManager() {
        return shieldColorManager;
    }

    public AdvancedClaimsHook getAdvancedClaimsHook() {
        return advancedClaimsHook;
    }

    public me.lovelace.loveclans.service.GuildmasterShop getGuildmasterShop() {
        return guildmasterShop;
    }

    public ClanRecognitionService getRecognitionService() {
        return recognitionService;
    }

    public me.lovelace.loveclans.storage.ConflictCooldownStore getConflictCooldownStore() {
        return conflictCooldownStore;
    }

    public me.lovelace.loveclans.manager.PeaceService getPeaceService() {
        return peaceService;
    }

    public ClanBannerReplacementService getBannerReplacementService() {
        return bannerReplacementService;
    }

    public ContractManager getContractManager() {
        return contractManager;
    }

    public DiplomacyManager getDiplomacyManager() {
        return diplomacyManager;
    }

    public me.lovelace.loveclans.manager.diplomacy.DiplomacyDriftService getDiplomacyDriftService() {
        return diplomacyDriftService;
    }

    public me.lovelace.loveclans.util.ClanItemFactory getItemFactory() {
        return clanManager.getClanItemFactory();
    }

    public me.lovelace.loveclans.manager.ModifierManager getModifierManager() {
        return modifierManager;
    }

    public me.lovelace.loveclans.manager.ClanGiftManager getClanGiftManager() {
        return clanGiftManager;
    }

    public ServerTradeManager getServerTradeManager() {
        return serverTradeManager;
    }

    public ClanTradeManager getClanTradeManager() {
        return clanTradeManager;
    }

    public ClanTradeSessionManager getClanTradeSessionManager() {
        return clanTradeSessionManager;
    }

    public ClanTradeDeliveryManager getClanTradeDeliveryManager() {
        return clanTradeDeliveryManager;
    }

    public NpcService getNpcService() {
        return npcService;
    }

    /** Moves legacy numeric {@code npc-id} bindings to {@code npc-key}; also run by /loveclansadmin reload. */
    public void migrateNpcBindings() {
        if (NpcBindings.migrate(getConfig())) {
            saveConfig();
            getLogger().info("Привязки NPC перенесены из npc-id в npc-key (строковые ключи).");
        }
    }

    /**
     * NpcClickEvent lives in the LoveCore API: without LoveCore the NPC listeners cannot even be registered, so the
     * NPC feature is skipped with one warning instead of failing the whole plugin.
     */
    private void registerNpcListeners(PluginManager pluginManager) {
        try {
            if (pluginManager.getPlugin("LoveCore") == null) {
                throw new NoClassDefFoundError("LoveCore is not installed");
            }
            pluginManager.registerEvents(new GuildmasterListener(this, npcService), this);
            bannerListener = new ClanBannerListener(this, npcService);
            pluginManager.registerEvents(bannerListener, this);
            pluginManager.registerEvents(new me.lovelace.loveclans.listener.ConflictRespawnListener(this), this);
            Bukkit.getScheduler().runTaskTimer(this, new me.lovelace.loveclans.listener.FoundationHintTask(this), 20L, 20L);
            // Providers register late: look at them once every plugin has finished enabling.
            Bukkit.getScheduler().runTaskLater(this, npcService::checkAtStartup, 200L);
        } catch (LinkageError error) {
            getLogger().warning("LoveCore недоступен (" + error.getMessage() + "): NPC Гильдмастера и Основателя отключены.");
        }
    }

    public me.lovelace.loveclans.command.ClanCommand getClanCommand() {
        return clanCommand;
    }

    private final me.lovelace.loveclans.lifecycle.MainThreadGate mainCalls = new me.lovelace.loveclans.lifecycle.MainThreadGate(
            Bukkit::isPrimaryThread, this::isEnabled, action -> Bukkit.getScheduler().runTask(this,action));

    public CompletableFuture<Void> runSync(Runnable runnable) {
        return supplySync(() -> { runnable.run(); return null; });
    }
    public <T> CompletableFuture<T> supplySync(Supplier<T> supplier) { return mainCalls.call(supplier); }

    public void sendOperationError(CommandSender sender, Throwable throwable) {
        Throwable root = unwrap(throwable);
        // A refused menu action is heard only while a menu is open; commands stay silent
        if (sender instanceof org.bukkit.entity.Player viewer && guiManager != null && guiManager.hasButtonMenuOpen(viewer)) {
            soundService.playGui(viewer, me.lovelace.loveclans.service.GuiSounds.Kind.ERROR);
        }
        if (root instanceof me.lovelace.loveclans.manager.WarCooldownException cooldown) {
            messages.send(sender, "war.cooldown-active", Map.of("seconds", String.valueOf(cooldown.remainingSeconds())));
            return;
        }
        if (root instanceof me.lovelace.loveclans.manager.TradeCooldownException cooldown) {
            messages.send(sender, "trade.cooldown-active", Map.of("seconds", String.valueOf(cooldown.remainingSeconds())));
            return;
        }
        if (root instanceof me.lovelace.loveclans.manager.CreationCooldownException cooldown) {
            messages.send(sender, "clan.creation-cooldown", Map.of("time", me.lovelace.loveclans.util.DurationFormat.format(cooldown.remainingMillis())));
            return;
        }
        String key = root.getMessage();
        // A command the sender may not use stays silent (menu denials play their sound above).
        if ("general.no-permission".equals(key)) {
            return;
        }
        if (key != null && key.contains(".")) {
            Map<String, String> placeholders = new HashMap<>();
            placeholders.put("reason", key);
            placeholders.put("min", String.valueOf(getConfig().getInt("clans.tag.min-length", 2)));
            placeholders.put("max", String.valueOf(getConfig().getInt("clans.tag.max-length", 6)));
            messages.send(sender, key, placeholders);
        } else {
            messages.send(sender, "general.error", Map.of("reason", key == null ? root.getClass().getSimpleName() : key));
        }
    }

    private void registerCommands() {
        clanCommand = new ClanCommand(this);
        ClanCommand executor = clanCommand;
        PluginCommand command = Objects.requireNonNull(getCommand("loveclan"), "Command /loveclan is missing from plugin.yml");
        command.setExecutor(executor);
        command.setTabCompleter(executor);
        PluginCommand diploCommand = getCommand("diplo");
        if (diploCommand != null) {
            diploCommand.setExecutor(executor);
            diploCommand.setTabCompleter(executor);
        }
        PluginCommand clansCommand = getCommand("loveclans");
        if (clansCommand != null) {
            clansCommand.setExecutor(executor);
            clansCommand.setTabCompleter(executor);
        }
        PluginCommand peaceCommand = getCommand("мир");
        if (peaceCommand != null) {
            peaceCommand.setExecutor(executor);
            peaceCommand.setTabCompleter(executor);
        }

        // Единая административная команда - раньше /loveclansadmin (и алиасы /clansadmin, /ca)
        // делили исполнитель с игровой /loveclan и лишь переупаковывали свои аргументы под
        // "/clan admin ...", из-за чего reload вообще был недостижим через этот путь.
        ClansAdminCommand adminExecutor = new ClansAdminCommand(this);
        PluginCommand adminCommand = getCommand("loveclansadmin");
        if (adminCommand != null) {
            adminCommand.setExecutor(adminExecutor);
            adminCommand.setTabCompleter(adminExecutor);
        }
    }

    private void registerListeners() {
        PluginManager pluginManager = Bukkit.getPluginManager();
        pluginManager.registerEvents(guiManager, this);
        pluginManager.registerEvents(new PlayerConnectionListener(this), this);
        pluginManager.registerEvents(new me.lovelace.loveclans.activity.ActivityListener(this, activityManager), this);
        pluginManager.registerEvents(new me.lovelace.loveclans.history.HistoryListener(this, historyManager), this);
        clanProtectionListener = new ClanProtectionListener(this, clanManager, warManager); // Pass clanManager and warManager
        pluginManager.registerEvents(clanProtectionListener, this);
        me.lovelace.loveclans.listener.BannerProtectionListener.setRegisteredBannerCheck(clanManager::isRegisteredBanner);
        pluginManager.registerEvents(new me.lovelace.loveclans.listener.BannerProtectionListener(), this);
        pluginManager.registerEvents(new me.lovelace.loveclans.listener.OrphanBannerListener(this), this);
        if (pluginManager.isPluginEnabled("LoveClaims")) {
            // Needs the ClaimBorderCrossEvent class, which only exists when LoveClaims is installed.
            pluginManager.registerEvents(new me.lovelace.loveclans.listener.TerritoryBorderListener(this), this);
        }
        pluginManager.registerEvents(new CombatListener(this), this);
        pluginManager.registerEvents(new ArtifactListener(this), this);
        pluginManager.registerEvents(new ChatInputListener(this), this);
        pluginManager.registerEvents(new ShieldColorListener(this), this);
        pluginManager.registerEvents(new me.lovelace.loveclans.listener.AchievementsListener(this), this);
        pluginManager.registerEvents(spiritManager, this);
        pluginManager.registerEvents(afkManager, this);
        pluginManager.registerEvents(new ContractListener(this), this);
        registerNpcListeners(pluginManager);
        pluginManager.registerEvents(new DirectionEffectListener(this), this);
        pluginManager.registerEvents(new UpgradeListener(this), this);
        pluginManager.registerEvents(new me.lovelace.loveclans.siege.SiegeSceneryListener(this), this);
        pluginManager.registerEvents(new me.lovelace.loveclans.listener.GuildShieldListener(this), this);
    }

    private void registerIntegrations() {
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            new PlaceholderAPIHook(this).register();
            getLogger().info("PlaceholderAPI expansion registered.");
        }
        if (Bukkit.getPluginManager().isPluginEnabled("LoveTrades")) {
            new me.lovelace.loveclans.integration.LoveTradesHook(this).initialize();
            getLogger().info("Клановая интеграция с LoveTrades подключена (враги не торгуют, союзники получают скидку).");
        }
        new LoveHuntBountyBridge(this).register();

        if (Bukkit.getPluginManager().getPlugin("LoveCore") != null) {
            try {
                Bukkit.getServicesManager().register(
                        dev.lovelace.lovecore.api.social.ProfileOracle.class,
                        new me.lovelace.loveclans.integration.LoveClansProfileOracle(this),
                        this,
                        org.bukkit.plugin.ServicePriority.High);
                getLogger().info("LoveCore integration: ProfileOracle registered.");
            } catch (Throwable t) {
                getLogger().warning("Не удалось зарегистрировать ProfileOracle в LoveCore: " + t.getMessage());
            }
        }

        this.vesuvioHook = new me.lovelace.loveclans.integration.VesuvioAntiCheatHook(this);
        if (vesuvioHook.isAvailable()) {
            getLogger().info("Клановая интеграция с Vesuvio подключена (защита войн, осад и ритуалов от софтеров).");
        }
    }

    public me.lovelace.loveclans.integration.VesuvioAntiCheatHook getVesuvioHook() {
        return vesuvioHook;
    }

    private Throwable unwrap(Throwable throwable) {
        Throwable current = throwable;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    public void expectChatInput(UUID playerId, BiConsumer<String, Boolean> callback) {
        chatInputListeners.put(playerId, callback);
    }

    public Optional<BiConsumer<String, Boolean>> getChatInputListener(UUID playerId) {
        return Optional.ofNullable(chatInputListeners.remove(playerId));
    }
}