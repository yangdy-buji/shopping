package com.yuanyuan.merchant.infrastructure;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.merchant.api.MerchantApi.InstantSettings;
import com.yuanyuan.merchant.api.MerchantApi.InstantTier;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 门店即时配送设置的库内 JSON；金额存字符串，币种整份一个。 */
public final class InstantSettingsJson {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private InstantSettingsJson() {}

    public static String write(InstantSettings s) {
        ObjectNode n = JSON.createObjectNode();
        n.put("currency", SiteContext.currencyCode());
        ArrayNode tiers = n.putArray("tiers");
        s.tiers()
                .forEach(t -> tiers.addObject()
                        .put("maxMeters", t.maxMeters())
                        .put("fee", t.fee().amount().toPlainString()));
        if (s.minAmount() != null) {
            n.put("minAmount", s.minAmount().amount().toPlainString());
        }
        if (s.prepMinutes() != null) {
            n.put("prepMinutes", s.prepMinutes());
        }
        return JSON.writeValueAsString(n);
    }

    public static InstantSettings read(boolean enabled, String json) {
        if (json == null || json.isBlank()) {
            return InstantSettings.OFF;
        }
        JsonNode n = JSON.readTree(json);
        Currency currency = Currency.getInstance(n.path("currency").asString());
        List<InstantTier> tiers = new ArrayList<>();
        for (JsonNode t : n.path("tiers")) {
            tiers.add(new InstantTier(t.path("maxMeters").asInt(), money(t.path("fee"), currency)));
        }
        return new InstantSettings(
                enabled,
                tiers,
                n.hasNonNull("minAmount") ? money(n.path("minAmount"), currency) : null,
                n.hasNonNull("prepMinutes") ? n.path("prepMinutes").asInt() : null);
    }

    private static Money money(JsonNode v, Currency currency) {
        return Money.of(new BigDecimal(v.asString()), currency);
    }
}
