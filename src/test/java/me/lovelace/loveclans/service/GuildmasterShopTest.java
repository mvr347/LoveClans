package me.lovelace.loveclans.service;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.util.Map;

import static me.lovelace.loveclans.service.GuildmasterShop.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

class GuildmasterShopTest {
    @Test
    void aRefusalComesBeforeAnythingThatCostsMoney() {
        // Denied by the clan rules: never "no funds", never a charge, even if the wallet is empty and the bag full.
        assertEquals(DENIED, GuildmasterShop.decide(true, 100, true, 0, false));
    }

    @Test
    void noRoomIsRefusedBeforeCharging() {
        assertEquals(NO_SPACE, GuildmasterShop.decide(false, 100, true, 1_000, false));
    }

    @Test
    void shortOfCoinsOrWithoutEconomyIsRefused() {
        assertEquals(NO_FUNDS, GuildmasterShop.decide(false, 100, true, 99, true));
        assertEquals(NO_ECONOMY, GuildmasterShop.decide(false, 100, false, 0, true));
        assertEquals(OK, GuildmasterShop.decide(false, 100, true, 100, true));
    }

    @Test
    void aFreeOfferNeedsNoEconomyAndStillNeedsRoom() {
        assertEquals(OK, GuildmasterShop.decide(false, 0, false, 0, true));
        assertEquals(NO_SPACE, GuildmasterShop.decide(false, 0, false, 0, false));
    }

    @Test
    void bypassLiftsThePriceOnly() {
        assertEquals(0L, GuildmasterShop.effectivePrice(20_000L, true));
        assertEquals(20_000L, GuildmasterShop.effectivePrice(20_000L, false));
        assertEquals(0L, GuildmasterShop.effectivePrice(-5L, false));
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyOfferHasItsTextsAndAPrice() throws Exception {
        try (InputStream lang = getClass().getResourceAsStream("/lang.yml");
             InputStream config = getClass().getResourceAsStream("/config.yml")) {
            Map<String, Object> root = new Yaml().load(lang);
            Map<String, Object> gui = (Map<String, Object>) root.get("gui");
            Map<String, Object> master = (Map<String, Object>) gui.get("guildmaster");
            Map<String, Object> buttons = (Map<String, Object>) master.get("button");
            Map<String, Object> messages = (Map<String, Object>) master.get("message");
            Map<String, Object> clans = (Map<String, Object>) ((Map<String, Object>) new Yaml().load(
                    getClass().getResourceAsStream("/config.yml"))).get("clans");
            Map<String, Object> prices = (Map<String, Object>) ((Map<String, Object>) clans.get("guildmaster")).get("prices");
            for (GuildmasterShop.Offer offer : GuildmasterShop.Offer.values()) {
                Map<String, Object> button = (Map<String, Object>) buttons.get(offer.configKey);
                assertNotNull(button, offer + " button");
                for (String key : new String[]{"name", "action", "reason-funds", "lore"}) {
                    assertNotNull(button.get(key), offer + "." + key);
                }
                assertNotNull(messages.get("bought-" + offer.configKey), offer + " bought message");
                assertNotNull(prices.get(offer.configKey), offer + " price");
            }
            for (String key : new String[]{"no-space", "no-funds", "failed-refunded"}) {
                assertNotNull(messages.get(key), key);
            }
        }
    }
}
