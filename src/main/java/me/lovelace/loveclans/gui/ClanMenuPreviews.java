package me.lovelace.loveclans.gui;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import me.lovelace.loveclans.LoveClansPlugin;
import me.lovelace.loveclans.manager.GuiManager;
import me.lovelace.loveclans.model.Clan;
import me.lovelace.loveclans.model.ClanRank;
import me.lovelace.loveclans.model.ClanSpirit;
import me.lovelace.loveclans.model.ClanTerritory;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/**
 * Menus offered to LoveCore's {@code /menutest}. Without states the viewer's own clan is shown; any state (or no clan)
 * shows a demo clan that exists only in memory and is never saved. Openers only open a menu: LoveCore shows a read-only
 * copy, so buttons never act. Menus that lock or write storage while opening (clan chest, item picker, raid loot,
 * trade session, camp fortify) are deliberately not listed.
 */
public final class ClanMenuPreviews {

    /** States understood by every clan menu here. */
    static final List<String> STATES = List.of("demo", "leader", "member", "recruit", "rich", "poor", "capital", "nocapital");

    /** Menus that write while opening, so they are shown only for the viewer's real clan. */
    private static final Set<String> REAL_ONLY = Set.of("upgrades", "contracts");

    private ClanMenuPreviews() {
    }

    private interface Opener {
        void open(GuiManager gui, Player player, Clan clan, Clan other);
    }

    public static Map<String, BiConsumer<Player, Set<String>>> previews(LoveClansPlugin plugin) {
        Map<String, Opener> menus = new LinkedHashMap<>();
        menus.put("main", (g, p, c, o) -> g.openMain(p, c));
        menus.put("members", (g, p, c, o) -> g.openMembers(p, c));
        menus.put("applications", (g, p, c, o) -> g.openApplications(p, c));
        menus.put("member", (g, p, c, o) -> g.openMemberDetail(p, c, c.members().keySet().stream()
                .filter(id -> !id.equals(p.getUniqueId())).findFirst().orElse(p.getUniqueId())));
        menus.put("settings", (g, p, c, o) -> g.openSettings(p, c));
        menus.put("colors", (g, p, c, o) -> g.openColorPicker(p, c));
        menus.put("roles", (g, p, c, o) -> g.openRoleSettings(p, c));
        menus.put("permissions", (g, p, c, o) -> g.openRankPermissions(p, c, ClanRank.MEMBER));
        menus.put("modifiers", (g, p, c, o) -> g.openModifiers(p, c));
        menus.put("activity", (g, p, c, o) -> g.openActivity(p, c));
        menus.put("history", (g, p, c, o) -> g.openHistory(p, c));
        menus.put("upgrades", (g, p, c, o) -> g.openUpgrades(p, c));
        menus.put("direction", (g, p, c, o) -> g.openDirection(p, c));
        menus.put("contracts", (g, p, c, o) -> g.openContracts(p, c));
        menus.put("guildmaster", (g, p, c, o) -> {
            g.openGuildmaster(p, c);
            g.endGuildmasterSession(p);
        });
        menus.put("capital", (g, p, c, o) -> g.openClanCapitalManagementMenu(p, c));
        menus.put("spirit", (g, p, c, o) -> g.openSpiritMenu(p, c));
        menus.put("treasury", (g, p, c, o) -> g.openChestMoney(p, c));
        menus.put("trade", (g, p, c, o) -> g.openTrade(p, c, null));
        menus.put("servertrade", (g, p, c, o) -> g.openServerTrade(p, c));
        menus.put("casusbelli", (g, p, c, o) -> g.openCasusBelli(p, c));
        menus.put("diplomacyselect", (g, p, c, o) -> g.openDiplomacySelect(p, c));
        menus.put("diplomacy", (g, p, c, o) -> g.openDiplomacy(p, c, o));
        menus.put("gift", (g, p, c, o) -> g.openGiftMenu(p, c, o));
        menus.put("recognition", (g, p, c, o) -> new ClanRecognitionConfirmMenu(plugin).open(p, c));
        menus.put("clanlist", (g, p, c, o) -> g.openClanList(p));
        menus.put("myapplications", (g, p, c, o) -> new PlayerApplicationsMenu(plugin, p).open());
        menus.put("info", (g, p, c, o) -> new ClanInfoMenu(plugin, p, o).open());
        menus.put("create", (g, p, c, o) -> new ClanCreateMenu(plugin, p).open());
        menus.put("confirm", (g, p, c, o) -> g.openConfirm(p, c, Component.text("Подтверждение"),
                Component.text("Пример последствий действия"), () -> { }, () -> { }));

        Map<String, BiConsumer<Player, Set<String>>> out = new LinkedHashMap<>();
        menus.forEach((id, opener) -> out.put(id, (player, states) -> {
            Clan real = plugin.getClanManager().getPlayerClan(player.getUniqueId()).orElse(null);
            boolean demo = real == null || !states.isEmpty();
            if (demo && REAL_ONLY.contains(id)) {
                player.sendMessage(Component.text("Это меню показывается только для вашего настоящего клана, без состояний."));
                return;
            }
            Clan clan = demo ? demoClan(player, states) : real;
            opener.open(plugin.getGuiManager(), player, clan, otherClan(player.getLocation()));
        }));
        return out;
    }

    public static Map<String, List<String>> states(LoveClansPlugin plugin) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (String id : previews(plugin).keySet()) {
            out.put(id, REAL_ONLY.contains(id) ? List.of() : STATES);
        }
        return out;
    }

    private static Clan demoClan(Player viewer, Set<String> states) {
        ClanRank rank = states.contains("recruit") ? ClanRank.RECRUIT
                : states.contains("member") ? ClanRank.MEMBER : ClanRank.LEADER;
        Clan clan = clan("Демо-клан", "DEMO", viewer.getLocation());
        clan.addMember(viewer.getUniqueId(), rank);
        clan.addMember(UUID.randomUUID(), rank == ClanRank.LEADER ? ClanRank.MEMBER : ClanRank.LEADER);
        clan.addMember(UUID.randomUUID(), ClanRank.RECRUIT);
        clan.setChestMoney(states.contains("poor") ? 0L : states.contains("rich") ? 10_000_000L : 25_000L);
        if (!states.contains("nocapital")) {
            Location at = viewer.getLocation();
            clan.addTerritory(new ClanTerritory(UUID.randomUUID(), clan.id(), at.getWorld().getName(), null,
                    viewer.getUniqueId(), System.currentTimeMillis(), at.getBlockX(), at.getBlockY(), at.getBlockZ(),
                    "Столица", false, true));
        }
        return clan;
    }

    private static Clan otherClan(Location at) {
        Clan other = clan("Соседи", "OTHER", at);
        other.addMember(UUID.randomUUID(), ClanRank.LEADER);
        return other;
    }

    private static Clan clan(String name, String tag, Location at) {
        return new Clan(UUID.randomUUID(), name, tag, "<gold>", "Только для просмотра", Material.WHITE_BANNER,
                3, 1200L, 2, 3, ClanSpirit.fresh(), System.currentTimeMillis(), true, at);
    }
}
