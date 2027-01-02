package me.lovelace.loveclans.command;

import dev.lovelace.lovecore.api.npc.NpcHandle;
import dev.lovelace.lovecore.api.npc.NpcProvider;
import me.lovelace.loveclans.LoveClansPlugin;
import me.lovelace.loveclans.integration.NpcBindings;
import me.lovelace.loveclans.model.Clan;
import me.lovelace.loveclans.model.DiplomacyRelation;
import me.lovelace.loveclans.model.artifact.ArtifactType;
import me.lovelace.loveclans.util.Permissions;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.StringUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Единая административная команда плагина: {@code /loveclansadmin <subcommand>}
 * (алиасы {@code /clansadmin}, {@code /ca}).
 * <p>
 * Раньше все эти действия были собраны под {@code /clan admin <action> ...} внутри
 * {@link ClanCommand}, плюс отдельно жили {@code /clan reload} и {@code /clan artifact} там же -
 * а сама {@code /loveclansadmin}/{@code /clansadmin}/{@code /ca} лишь переупаковывала свои
 * аргументы под {@code /clan admin ...} через хак в начале {@code ClanCommand#onCommand} и не
 * знала о reload вовсе. Здесь вся админ-логика собрана в одном месте по образцу принятого в
 * экосистеме Love* единого родительского admin-класса (см. {@code LoveChatAdminCommand} в
 * LoveChat) - старые пути в {@link ClanCommand} остаются рабочими, но лишь перенаправляют сюда
 * короткой подсказкой, а не пропадают молча.
 */
public final class ClansAdminCommand implements CommandExecutor, TabCompleter {

    private static final List<String> SUBCOMMANDS = List.of(
            "reload", "createnpc", "removenpc", "disband", "war", "siege", "raid", "diplo", "exp", "points", "artifact", "recognize", "unrecognize", "givebanner", "givecapitalbanner", "casus", "shield", "seal", "help"
    );
    private static final List<String> AMOUNT_ACTIONS = List.of("add", "remove", "set");
    private static final List<String> WAR_ACTIONS = List.of("start", "forcestart", "skip", "end");
    private static final List<String> SIEGE_ACTIONS = List.of("forcestart", "skiptimer");
    private static final List<String> RAID_ACTIONS = List.of("forcestart");
    private static final List<String> RELATIONS = List.of("ally", "enemy", "neutral");

    private final LoveClansPlugin plugin;

    public ClansAdminCommand(LoveClansPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        // Silent on purpose: a command the sender cannot use is simply not theirs.
        if (!Permissions.has(sender, Permissions.ADMIN)) {
            return true;
        }

        if (args.length == 0) {
            sendHelp(sender);
            return true;
        }

        try {
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "reload" -> reload(sender);
                case "createnpc" -> createNpc(sender, args);
                case "removenpc" -> removeNpc(sender, args);
                case "disband" -> disband(sender, args);
                case "war" -> war(sender, args);
                case "siege" -> siege(sender, args);
                case "raid" -> raid(sender, args);
                case "diplo" -> diplo(sender, args);
                case "exp" -> expOrPoints(sender, args, true);
                case "points" -> expOrPoints(sender, args, false);
                case "artifact" -> artifact(sender, args);
                case "recognize" -> setRecognized(sender, args, true);
                case "unrecognize" -> setRecognized(sender, args, false);
                case "givebanner" -> giveBanner(sender, args);
                case "givecapitalbanner" -> giveCapitalBanner(sender, args);
                case "casus" -> casus(sender, args);
                case "shield" -> shield(sender, args);
                case "seal" -> seal(sender, args);
                default -> sendHelp(sender);
            }
        } catch (IllegalStateException exception) {
            plugin.sendOperationError(sender, exception);
        }
        return true;
    }

    private void reload(CommandSender sender) {
        plugin.reloadConfig();
        plugin.migrateNpcBindings();
        plugin.getMessages().reload();
        plugin.getMessages().send(sender, "general.reloaded");
    }

    private void createNpc(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            plugin.getMessages().send(sender, "general.players-only");
            return;
        }
        if (args.length < 2) {
            plugin.getMessages().send(sender, "admin.npc.unknown-type");
            return;
        }
        NpcBindings.Slot slot = NpcBindings.Slot.byType(args[1]);
        if (slot == null) {
            plugin.getMessages().send(sender, "admin.npc.unknown-type");
            return;
        }
        Optional<NpcProvider> provider = plugin.getNpcService().provider();
        if (provider.isEmpty()) {
            plugin.getMessages().send(player, "admin.npc.provider-missing",
                    Map.of("provider", plugin.getNpcService().providerId()));
            return;
        }
        Optional<NpcHandle> npc = provider.get().targeted(player);
        if (npc.isEmpty()) {
            plugin.getMessages().send(player, "admin.npc.not-looking-at-npc");
            return;
        }
        String key = NpcBindings.normalize(npc.get().key());
        if (key == null) {
            plugin.getMessages().send(player, "admin.npc.not-looking-at-npc");
            return;
        }
        NpcBindings.write(plugin.getConfig(), slot, key);
        plugin.saveConfig();
        plugin.getMessages().send(player, "admin.npc.bound", Map.of("id", key, "type", slot.type()));
    }

    private void removeNpc(CommandSender sender, String[] args) {
        if (args.length < 2) {
            plugin.getMessages().send(sender, "clan.help.admin-npc");
            return;
        }
        NpcBindings.Slot slot = NpcBindings.Slot.byType(args[1]);
        if (slot != null) {
            String key = NpcBindings.read(plugin.getConfig(), slot);
            NpcBindings.clear(plugin.getConfig(), slot);
            plugin.saveConfig();
            plugin.getMessages().send(sender, "admin.npc.unbound", Map.of("id", key == null ? "-" : key));
            return;
        }
        // Not a type: treat the argument as an NPC key (a LoveEssential ext-... id, name or number).
        String targetKey = NpcBindings.normalize(args[1]);
        if (targetKey != null) {
            for (NpcBindings.Slot candidate : NpcBindings.Slot.values()) {
                if (NpcBindings.sameKey(NpcBindings.read(plugin.getConfig(), candidate), targetKey)) {
                    NpcBindings.clear(plugin.getConfig(), candidate);
                    plugin.saveConfig();
                    plugin.getMessages().send(sender, "admin.npc.unbound", Map.of("id", targetKey));
                    return;
                }
            }
        }
        plugin.getMessages().send(sender, "admin.npc.not-bound");
    }

    private void setRecognized(CommandSender sender, String[] args, boolean recognized) {
        if (args.length < 2) {
            plugin.getMessages().send(sender, "clan.help.admin-recognize");
            return;
        }
        Optional<Clan> clanOpt = plugin.getClanManager().getClanByTag(args[1]);
        if (clanOpt.isEmpty()) {
            plugin.getMessages().send(sender, "clan.not-found");
            return;
        }
        Clan clan = clanOpt.get();
        // Repeating "recognize" must not forgive an existing debt.
        boolean changed = clan.isRecognized() != recognized;
        clan.setRecognized(recognized);
        java.util.concurrent.CompletableFuture<Void> tax = changed
                ? plugin.getClanManager().resetTaxPeriodAsync(clan)
                : java.util.concurrent.CompletableFuture.completedFuture(null);
        tax.thenCompose(v -> plugin.getClanManager().updateClanAsync(clan)).thenRun(() -> {
            String msgKey = recognized ? "admin.clan-recognized" : "admin.clan-unrecognized";
            plugin.runSync(() -> plugin.getMessages().send(sender, msgKey, Map.of("tag", clan.tag(), "name", clan.name())));
        });
    }

    private void giveBanner(CommandSender sender, String[] args) {
        if (args.length < 2) {
            plugin.getMessages().send(sender, "clan.help.admin-givebanner");
            return;
        }
        Player target = org.bukkit.Bukkit.getPlayer(args[1]);
        if (target == null) {
            plugin.getMessages().send(sender, "general.player-not-found");
            return;
        }
        var bannerOverflow = target.getInventory().addItem(plugin.getClanManager().getClanItemFactory().createClanCreationBanner());
        bannerOverflow.values().forEach(drop -> target.getWorld().dropItemNaturally(target.getLocation(), drop));
        plugin.getMessages().send(sender, "admin.givebanner.success", Map.of("player", target.getName()));
        plugin.getMessages().send(target, "clan.banner.received");
    }

    private void giveCapitalBanner(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(net.kyori.adventure.text.Component.text("§cИспользование: /loveclansadmin givecapitalbanner <player> [tag]"));
            return;
        }
        Player target = org.bukkit.Bukkit.getPlayer(args[1]);
        if (target == null) {
            plugin.getMessages().send(sender, "general.player-not-found");
            return;
        }
        Optional<Clan> clanOpt;
        if (args.length >= 3) {
            clanOpt = plugin.getClanManager().getClanByTag(args[2]);
        } else {
            clanOpt = plugin.getClanManager().getPlayerClan(target.getUniqueId());
        }
        if (clanOpt.isEmpty()) {
            plugin.getMessages().send(sender, "clan.not-found");
            return;
        }
        Clan clan = clanOpt.get();
        ItemStack banner = plugin.getClanManager().getClanItemFactory().createCapitalBanner(clan.id(), clan.name());
        var overflow = target.getInventory().addItem(banner);
        overflow.values().forEach(drop -> target.getWorld().dropItemNaturally(target.getLocation(), drop));
        sender.sendMessage(net.kyori.adventure.text.Component.text("§aЗнамя столицы клана " + clan.name() + " выдано игроку " + target.getName()));
        target.sendMessage(net.kyori.adventure.text.Component.text("§aВам выдано знамя столицы клана " + clan.name()));
    }

    private void casus(CommandSender sender, String[] args) {
        if (args.length < 6 || !args[1].equalsIgnoreCase("give")) {
            sender.sendMessage(net.kyori.adventure.text.Component.text("§cИспользование: /loveclansadmin casus give <player> <targetTag> <war|siege> <reasonId> [itemsadder_id]"));
            return;
        }
        Player targetPlayer = org.bukkit.Bukkit.getPlayer(args[2]);
        if (targetPlayer == null) {
            plugin.getMessages().send(sender, "general.player-not-found");
            return;
        }
        Optional<Clan> targetClanOpt = plugin.getClanManager().getClanByTag(args[3]);
        if (targetClanOpt.isEmpty()) {
            plugin.getMessages().send(sender, "clan.not-found");
            return;
        }
        Clan targetClan = targetClanOpt.get();
        String conflictType = args[4].toUpperCase(Locale.ROOT);
        if (!conflictType.equals("WAR") && !conflictType.equals("SIEGE")) {
            sender.sendMessage(net.kyori.adventure.text.Component.text("§cТип конфликта должен быть war или siege!"));
            return;
        }
        String reasonId = args[5].toLowerCase(Locale.ROOT);
        boolean isJust = reasonId.startsWith("revenge_") || reasonId.equals("unpaid_tribute") || reasonId.equals("broken_peace");
        long expiresAt = System.currentTimeMillis() + 14L * 24 * 3600_000L;
        String customItemsAdderId = args.length >= 7 ? args[6] : null;

        org.bukkit.inventory.ItemStack item = plugin.getClanManager().getClanItemFactory().createCasusBelliItem(
                targetClan.id(), targetClan.name(), conflictType, reasonId, reasonId, expiresAt, isJust, customItemsAdderId
        );
        var overflow = targetPlayer.getInventory().addItem(item);
        overflow.values().forEach(drop -> targetPlayer.getWorld().dropItemNaturally(targetPlayer.getLocation(), drop));
        sender.sendMessage(net.kyori.adventure.text.Component.text("§aВыдан казус белли (" + conflictType + ", " + reasonId + ") игроку " + targetPlayer.getName() + " против клана " + targetClan.name()));
        targetPlayer.sendMessage(net.kyori.adventure.text.Component.text("§aВам выдан казус белли против клана §f" + targetClan.name()));
    }

    private void disband(CommandSender sender, String[] args) {
        if (args.length < 2) {
            plugin.getMessages().send(sender, "clan.help.admin-disband");
            return;
        }
        Optional<Clan> clanOpt = plugin.getClanManager().getClanByTag(args[1]);
        if (clanOpt.isEmpty()) {
            plugin.getMessages().send(sender, "clan.not-found");
            return;
        }
        Clan clan = clanOpt.get();
        plugin.getClanManager().disbandClanAsync(clan, null) // null actorId bypasses permission check
                .thenRun(() -> plugin.runSync(() -> plugin.getMessages().send(sender, "admin.disbanded", Map.of("tag", clan.tag(), "color", clan.tagColor()))))
                .exceptionally(ex -> {
                    plugin.runSync(() -> plugin.sendOperationError(sender, ex));
                    return null;
                });
    }

    private void war(CommandSender sender, String[] args) {
        if (args.length < 4) {
            plugin.getMessages().send(sender, "clan.help.admin-war");
            return;
        }
        String subAction = args[1].toLowerCase(Locale.ROOT);
        Optional<Clan> clan1Opt = plugin.getClanManager().getClanByTag(args[2]);
        Optional<Clan> clan2Opt = plugin.getClanManager().getClanByTag(args[3]);
        if (clan1Opt.isEmpty() || clan2Opt.isEmpty()) {
            plugin.getMessages().send(sender, "clan.not-found");
            return;
        }
        Clan clan1 = clan1Opt.get();
        Clan clan2 = clan2Opt.get();

        if (subAction.equals("skip")) {
            if (plugin.getWarManager().skipPreparation(clan1.id(), clan2.id())) {
                plugin.getMessages().send(sender, "admin.war-skipped",
                        Map.of("clan1", clan1.tag(), "color1", clan1.tagColor(), "clan2", clan2.tag(), "color2", clan2.tagColor()));
            } else {
                plugin.getMessages().send(sender, "admin.war-not-preparing");
            }
        } else if (subAction.equals("start") || subAction.equals("forcestart")) {
            boolean force = subAction.equals("forcestart");
            // The war must be about a concrete territory (the defender's capital), otherwise it starts without
            // compasses, siege mode or a breakable banner and just runs out its timer.
            me.lovelace.loveclans.model.TerritoryKey contested = clan2.getCapitalTerritory()
                    .map(me.lovelace.loveclans.model.ClanTerritory::key).orElse(null);
            if (contested == null) {
                plugin.getMessages().send(sender, "admin.war-no-territory",
                        Map.of("clan", clan2.tag(), "color", clan2.tagColor()));
                return;
            }
            plugin.getWarManager().startWarAsync(clan1, clan2, contested, force)
                    .thenRun(() -> plugin.runSync(() -> plugin.getMessages().send(sender,
                            force ? "admin.war-force-started" : "admin.war-started",
                            Map.of("clan1", clan1.tag(), "color1", clan1.tagColor(), "clan2", clan2.tag(), "color2", clan2.tagColor()))))
                    .exceptionally(ex -> {
                        plugin.runSync(() -> plugin.sendOperationError(sender, ex));
                        return null;
                    });
        } else if (subAction.equals("end")) {
            plugin.getWarManager().peaceAsync(clan1, clan2)
                    .thenRun(() -> plugin.runSync(() -> plugin.getMessages().send(sender, "admin.war-ended", Map.of("clan1", clan1.tag(), "color1", clan1.tagColor(), "clan2", clan2.tag(), "color2", clan2.tagColor()))))
                    .exceptionally(ex -> {
                        plugin.runSync(() -> plugin.sendOperationError(sender, ex));
                        return null;
                    });
        } else {
            plugin.getMessages().send(sender, "clan.help.admin-war");
        }
    }

    /**
     * {@code /loveclansadmin siege forcestart <clan1> <clan2>} — тестовая команда, обходит все
     * проверки готовности (кулдаун, минимум онлайн, союз, конфликт войны/набега). Только
     * force-запуск: обычной {@code start} с проверками здесь нет, т.к. игрокам осаду объявляет
     * штатный игровой путь, а не эта команда.
     */
    private void siege(CommandSender sender, String[] args) {
        if (args.length >= 2 && args[1].equalsIgnoreCase("skiptimer")) {
            boolean done = plugin.getSiegeManager().skipAnyPreparation();
            plugin.getMessages().send(sender, done ? "admin.siege-skipped" : "admin.siege-nothing-to-skip");
            return;
        }
        if (args.length < 4 || !args[1].equalsIgnoreCase("forcestart")) {
            plugin.getMessages().send(sender, "clan.help.admin-siege");
            return;
        }
        Optional<Clan> clan1Opt = plugin.getClanManager().getClanByTag(args[2]);
        Optional<Clan> clan2Opt = plugin.getClanManager().getClanByTag(args[3]);
        if (clan1Opt.isEmpty() || clan2Opt.isEmpty()) {
            plugin.getMessages().send(sender, "clan.not-found");
            return;
        }
        Clan clan1 = clan1Opt.get();
        Clan clan2 = clan2Opt.get();
        // Without a territory the siege is cancelled on activation, so the defender's capital is the target
        Optional<me.lovelace.loveclans.model.TerritoryKey> siegeTarget = clan2.getCapitalTerritory()
                .map(me.lovelace.loveclans.model.ClanTerritory::key);
        if (siegeTarget.isEmpty()) {
            plugin.getMessages().send(sender, "admin.war-no-territory");
            return;
        }
        plugin.getSiegeManager().startSiegeAsync(clan1, clan2, siegeTarget.get(), true)
                .thenRun(() -> plugin.runSync(() -> plugin.getMessages().send(sender, "admin.siege-force-started",
                        Map.of("clan1", clan1.tag(), "color1", clan1.tagColor(), "clan2", clan2.tag(), "color2", clan2.tagColor()))))
                .exceptionally(ex -> {
                    plugin.runSync(() -> plugin.sendOperationError(sender, ex));
                    return null;
                });
    }


    /**
     * {@code /loveclansadmin raid forcestart <attackerTag> <defenderTag>} — обходит онлайн/лимиты/щит/кулдаун.
     */
    private void raid(CommandSender sender, String[] args) {
        if (args.length < 4 || !args[1].equalsIgnoreCase("forcestart")) {
            plugin.getMessages().send(sender, "clan.help.admin-raid");
            return;
        }
        var clan1Opt = plugin.getClanManager().getClanByTag(args[2]);
        var clan2Opt = plugin.getClanManager().getClanByTag(args[3]);
        if (clan1Opt.isEmpty() || clan2Opt.isEmpty()) {
            plugin.getMessages().send(sender, "clan.not-found");
            return;
        }
        Clan clan1 = clan1Opt.get();
        Clan clan2 = clan2Opt.get();
        plugin.getRaidManager().startRaidAsync(clan1, clan2, true)
                .thenRun(() -> plugin.runSync(() -> plugin.getMessages().send(sender, "admin.raid-force-started",
                        Map.of("clan1", clan1.tag(), "color1", clan1.tagColor(), "clan2", clan2.tag(), "color2", clan2.tagColor()))))
                .exceptionally(ex -> {
                    plugin.runSync(() -> plugin.sendOperationError(sender, ex));
                    return null;
                });
    }

    private void diplo(CommandSender sender, String[] args) {
        if (args.length < 4) {
            plugin.getMessages().send(sender, "clan.help.admin-diplo");
            return;
        }
        Optional<Clan> clan1Opt = plugin.getClanManager().getClanByTag(args[1]);
        Optional<Clan> clan2Opt = plugin.getClanManager().getClanByTag(args[2]);
        if (clan1Opt.isEmpty() || clan2Opt.isEmpty()) {
            plugin.getMessages().send(sender, "clan.not-found");
            return;
        }
        Clan clan1 = clan1Opt.get();
        Clan clan2 = clan2Opt.get();

        // A number sets the shared relation score of the pair directly (-100..100)
        Integer explicitScore = null;
        try {
            explicitScore = Integer.parseInt(args[3]);
        } catch (NumberFormatException ignored) {
            // not a number: ally / enemy / neutral below
        }
        if (explicitScore != null) {
            plugin.getDiplomacyManager().setPairScore(clan1.id(), clan2.id(), explicitScore);
            plugin.getMessages().send(sender, "admin.diplo-updated", Map.of("clan1", clan1.tag(), "color1", clan1.tagColor(),
                    "clan2", clan2.tag(), "color2", clan2.tagColor(), "relation", String.valueOf(explicitScore)));
            return;
        }

        DiplomacyRelation relation;
        try {
            relation = DiplomacyRelation.valueOf(args[3].toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            plugin.getMessages().send(sender, "general.invalid-relation");
            return;
        }

        plugin.getClanManager().setDiplomacyAsync(clan1, clan2, relation, null) // null actorId
                .thenRun(() -> plugin.runSync(() -> plugin.getMessages().send(sender, "admin.diplo-updated", Map.of("clan1", clan1.tag(), "color1", clan1.tagColor(), "clan2", clan2.tag(), "color2", clan2.tagColor(), "relation", plugin.getMessages().relationName(relation)))))
                .exceptionally(ex -> {
                    plugin.runSync(() -> plugin.sendOperationError(sender, ex));
                    return null;
                });
    }

    private void expOrPoints(CommandSender sender, String[] args, boolean isExp) {
        String helpKey = isExp ? "clan.help.admin-exp" : "clan.help.admin-points";
        if (args.length < 4) {
            plugin.getMessages().send(sender, helpKey);
            return;
        }
        String subAction = args[1].toLowerCase(Locale.ROOT); // add, remove, set
        if (!AMOUNT_ACTIONS.contains(subAction)) {
            plugin.getMessages().send(sender, helpKey);
            return;
        }
        long amount;
        try {
            amount = Long.parseLong(args[3]);
        } catch (NumberFormatException e) {
            plugin.getMessages().send(sender, "general.invalid-number");
            return;
        }

        Optional<Clan> clanOpt = plugin.getClanManager().getClanByTag(args[2]);
        if (clanOpt.isEmpty()) {
            plugin.getMessages().send(sender, "clan.not-found");
            return;
        }
        Clan clan = clanOpt.get();

        if (isExp) {
            switch (subAction) {
                case "add" -> plugin.getClanManager().addExperienceAsync(clan, amount, true); // admin grants skip bonuses and the tax
                case "remove" -> {
                    clan.removeExperience(amount);
                    plugin.getClanManager().updateClanAsync(clan);
                }
                case "set" -> {
                    clan.setExperience(amount);
                    plugin.getClanManager().updateClanAsync(clan);
                }
            }
            plugin.getMessages().send(sender, "admin.exp-updated", Map.of("tag", clan.tag(), "color", clan.tagColor()));
        } else {
            switch (subAction) {
                case "add" -> clan.addUpgradePoints((int) amount);
                case "remove" -> clan.removeUpgradePoints((int) amount);
                case "set" -> clan.setUpgradePoints((int) amount);
            }
            plugin.getClanManager().updateClanAsync(clan);
            plugin.getUpgradeOffers().topUp(clan);
            plugin.getMessages().send(sender, "admin.points-updated", Map.of("tag", clan.tag(), "color", clan.tagColor()));
        }
    }

    private void artifact(CommandSender sender, String[] args) {
        if (args.length < 2) {
            plugin.getMessages().send(sender, "clan.help.artifact");
            return;
        }
        // Without a name the artifact goes to the sender; the console has no inventory, so it must name a player.
        Player target;
        if (args.length >= 3) {
            target = org.bukkit.Bukkit.getPlayer(args[2]);
            if (target == null) {
                plugin.getMessages().send(sender, "general.player-not-found");
                return;
            }
        } else if (sender instanceof Player self) {
            target = self;
        } else {
            plugin.getMessages().send(sender, "clan.help.artifact");
            return;
        }
        ArtifactType type;
        try {
            type = ArtifactType.valueOf(args[1].toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("general.error", exception);
        }
        target.getInventory().addItem(plugin.getArtifactManager().createArtifact(type));
        if (target != sender) {
            sender.sendMessage("§aАртефакт §e" + type.name() + " §aвыдан игроку §e" + target.getName());
        }
    }

    private void shield(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("§eИспользование: §f/loveclansadmin shield <give|clear> ...");
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        if (action.equals("give")) {
            if (args.length < 3) {
                sender.sendMessage("§eИспользование: §f/loveclansadmin shield give <player>");
                return;
            }
            Player target = org.bukkit.Bukkit.getPlayer(args[2]);
            if (target == null) {
                plugin.getMessages().send(sender, "general.player-not-found");
                return;
            }
            ItemStack shieldItem = plugin.getItemFactory().createGuildShieldItem();
            target.getInventory().addItem(shieldItem);
            sender.sendMessage("§aВыдан Гильдейский щит игроку §e" + target.getName());
            target.sendMessage("§aВам выдан §bГильдейский щит§a!");
        } else if (action.equals("clear")) {
            if (args.length < 3) {
                sender.sendMessage("§eИспользование: §f/loveclansadmin shield clear <clan_tag>");
                return;
            }
            Clan clan = plugin.getClanManager().getClanByTag(args[2]).orElse(null);
            if (clan == null) {
                plugin.getMessages().send(sender, "clan.not-found");
                return;
            }
            plugin.getModifierManager().clearGuildShield(clan.id());
            sender.sendMessage("§aГильдейский щит и кулдаун сняты с клана §e" + clan.tag());
        } else {
            sender.sendMessage("§eИспользование: §f/loveclansadmin shield <give|clear> ...");
        }
    }

    /** {@code /loveclansadmin seal give <player>} - hands out a Relocation Seal for the capital menu. */
    private void seal(CommandSender sender, String[] args) {
        if (args.length < 3 || !args[1].equalsIgnoreCase("give")) {
            plugin.getMessages().send(sender, "clan.help.admin-seal");
            return;
        }
        Player target = org.bukkit.Bukkit.getPlayer(args[2]);
        if (target == null) {
            plugin.getMessages().send(sender, "general.player-not-found");
            return;
        }
        ItemStack seal = plugin.getItemFactory().createRelocationSeal();
        if (!target.getInventory().addItem(seal).isEmpty()) {
            target.getWorld().dropItemNaturally(target.getLocation(), seal);
        }
        plugin.getMessages().send(sender, "admin.seal-given", Map.of("player", target.getName()));
    }

    private void sendHelp(CommandSender sender) {
        plugin.getMessages().send(sender, "clan.help.admin-header");
        plugin.getMessages().send(sender, "clan.help.admin-reload");
        plugin.getMessages().send(sender, "clan.help.admin-npc");
        plugin.getMessages().send(sender, "clan.help.admin-disband");
        plugin.getMessages().send(sender, "clan.help.admin-war");
        plugin.getMessages().send(sender, "clan.help.admin-siege");
        plugin.getMessages().send(sender, "clan.help.admin-raid");
        plugin.getMessages().send(sender, "clan.help.admin-diplo");
        plugin.getMessages().send(sender, "clan.help.admin-exp");
        plugin.getMessages().send(sender, "clan.help.admin-points");
        plugin.getMessages().send(sender, "clan.help.artifact");
        plugin.getMessages().send(sender, "clan.help.admin-recognize");
        plugin.getMessages().send(sender, "clan.help.admin-givebanner");
        plugin.getMessages().send(sender, "clan.help.admin-shield");
        plugin.getMessages().send(sender, "clan.help.admin-seal");
        plugin.getMessages().send(sender, "clan.help.admin-footer");
    }

    @Nullable
    @Override
    @SuppressWarnings("NullableProblems")
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
        if (!Permissions.has(sender, Permissions.ADMIN)) return Collections.emptyList();

        if (args.length == 1) {
            return StringUtil.copyPartialMatches(args[0], SUBCOMMANDS, new ArrayList<>());
        }

        List<String> clanTags = plugin.getClanManager().getAllClans().stream().map(Clan::tag).collect(Collectors.toList());
        String action = args[0].toLowerCase(Locale.ROOT);

        if (args.length == 2) {
            List<String> completions = switch (action) {
                case "removenpc", "createnpc" -> List.of("guildmaster", "banner");
                case "disband", "diplo", "recognize", "unrecognize" -> clanTags;
                case "givebanner", "givecapitalbanner" -> org.bukkit.Bukkit.getOnlinePlayers().stream().map(Player::getName).collect(Collectors.toList());
                case "war" -> WAR_ACTIONS;
                case "siege" -> SIEGE_ACTIONS;
                case "raid" -> RAID_ACTIONS;
                case "exp", "points" -> AMOUNT_ACTIONS;
                case "casus" -> List.of("give");
                case "shield" -> List.of("give", "clear");
                case "seal" -> List.of("give");
                case "artifact" -> Arrays.stream(ArtifactType.values())
                        .map(type -> type.name().toLowerCase(Locale.ROOT))
                        .collect(Collectors.toList());
                default -> List.of();
            };
            return StringUtil.copyPartialMatches(args[1], completions, new ArrayList<>());
        }

        if (args.length == 3) {
            List<String> completions = switch (action) {
                case "diplo", "war", "siege", "raid", "givecapitalbanner" -> clanTags;
                case "exp", "points" -> clanTags;
                case "casus", "seal", "artifact" -> org.bukkit.Bukkit.getOnlinePlayers().stream().map(Player::getName).collect(Collectors.toList());
                case "shield" -> args[1].equalsIgnoreCase("give")
                        ? org.bukkit.Bukkit.getOnlinePlayers().stream().map(Player::getName).collect(Collectors.toList())
                        : clanTags;
                default -> List.of();
            };
            return StringUtil.copyPartialMatches(args[2], completions, new ArrayList<>());
        }

        if (args.length == 4 && action.equals("diplo")) {
            return StringUtil.copyPartialMatches(args[3], RELATIONS, new ArrayList<>());
        }
        if (args.length == 4 && (action.equals("war") || action.equals("siege") || action.equals("raid") || action.equals("casus"))) {
            return StringUtil.copyPartialMatches(args[3], clanTags, new ArrayList<>());
        }
        if (args.length == 5 && action.equals("casus")) {
            return StringUtil.copyPartialMatches(args[4], List.of("war", "siege"), new ArrayList<>());
        }
        if (args.length == 6 && action.equals("casus")) {
            List<String> reasons = List.of(
                    "revenge_war", "revenge_siege", "revenge_raid", "unpaid_tribute", "broken_peace",
                    "insult", "dislike", "looked_wrong", "bad_fashion", "land_envy", "drunk_dare"
            );
            return StringUtil.copyPartialMatches(args[5], reasons, new ArrayList<>());
        }
        if (args.length == 7 && action.equals("casus")) {
            List<String> ids = new ArrayList<>();
            String defaultId = plugin.getConfig().getString("casus-belli.itemsadder-id", "loveclans:casus_belli_scroll");
            String warId = plugin.getConfig().getString("casus-belli.war-itemsadder-id", "loveclans:war_scroll");
            String siegeId = plugin.getConfig().getString("casus-belli.siege-itemsadder-id", "loveclans:siege_scroll");
            if (defaultId != null && !defaultId.isBlank()) ids.add(defaultId);
            if (warId != null && !warId.isBlank()) ids.add(warId);
            if (siegeId != null && !siegeId.isBlank()) ids.add(siegeId);
            return StringUtil.copyPartialMatches(args[6], ids, new ArrayList<>());
        }

        return Collections.emptyList();
    }
}
