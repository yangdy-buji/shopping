package com.yuanyuan.web.admin.settlement;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.config.api.ConfigError;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 税务参数的结构校验（变更 iteration-5 #253）：sys_config 只校验“是合法 JSON”；税务键写错时运行方（TaxSettings）只会记错误日志并沿用旧值，
 * 财务以为生效了实际没有，所以在保存时按结构拒绝。范围与 channel-tax 的 TaxSettings.parseRates / parseRules 一致。
 */
final class TaxSettingsValidator {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern STATE = Pattern.compile("^[A-Z]{2}$");
    private static final Pattern ZIP_PREFIX = Pattern.compile("^\\d{1,5}$");
    private static final BigDecimal MAX_RATE = BigDecimal.valueOf(25);
    private static final Set<String> FEE_SCOPES = Set.of("ORDER", "SHIPMENT");

    private TaxSettingsValidator() {}

    static void validate(String key, String value) {
        try {
            switch (key) {
                case "tax.registered-states" -> registered(value);
                case "tax.fallback.state-rates" -> rates(value);
                case "tax.fallback.zip-rates" -> zipRates(value);
                case "tax.regulatory-fee.rules" -> fees(value);
                case "tax.nexus.thresholds" -> thresholds(value);
                case "tax.fallback.freight-taxable-states" -> states(value);
                case com.yuanyuan.common.config.InclusiveTaxRates.KEY ->
                    com.yuanyuan.common.config.InclusiveTaxRates.parse(value);
                default -> {
                    // enabled、nontaxable-tax-codes 由 sys_config 的类型校验负责
                }
            }
        } catch (JacksonException | DateTimeParseException | IllegalArgumentException | NullPointerException e) {
            throw invalid(key);
        }
    }

    private static void registered(String value) {
        JsonNode list = JSON.readTree(value);
        require(list.isArray());
        Set<String> seen = new java.util.HashSet<>();
        for (JsonNode r : list) {
            String state = r.path("state").asString("");
            require(STATE.matcher(state).matches() && seen.add(state));
            LocalDate.parse(r.path("effectiveDate").asString(""));
        }
    }

    private static void rates(String value) {
        JsonNode map = JSON.readTree(value);
        require(map.isObject());
        for (Map.Entry<String, JsonNode> e : map.properties()) {
            require(STATE.matcher(e.getKey()).matches());
            BigDecimal pct = new BigDecimal(e.getValue().asString());
            require(pct.signum() >= 0 && pct.compareTo(MAX_RATE) <= 0);
        }
    }

    private static void zipRates(String value) {
        JsonNode map = JSON.readTree(value);
        require(map.isObject());
        for (Map.Entry<String, JsonNode> state : map.properties()) {
            require(STATE.matcher(state.getKey()).matches() && state.getValue().isObject());
            for (Map.Entry<String, JsonNode> e : state.getValue().properties()) {
                require(ZIP_PREFIX.matcher(e.getKey()).matches());
                BigDecimal pct = new BigDecimal(e.getValue().asString());
                require(pct.signum() >= 0 && pct.compareTo(MAX_RATE) <= 0);
            }
        }
    }

    private static void fees(String value) {
        JsonNode list = JSON.readTree(value);
        require(list.isArray());
        for (JsonNode n : list) {
            require(!n.path("code").asString("").isBlank());
            require(STATE.matcher(n.path("state").asString("")).matches());
            require(new BigDecimal(n.path("amount").asString("")).signum() >= 0);
            require(FEE_SCOPES.contains(n.path("scope").asString("ORDER")));
            if (n.hasNonNull("minTaxableAmount")) {
                require(new BigDecimal(n.get("minTaxableAmount").asString()).signum() >= 0);
            }
            date(n, "effectiveFrom");
            date(n, "effectiveTo");
        }
    }

    private static void date(JsonNode n, String field) {
        String v = n.path(field).asString("");
        if (!v.isBlank()) {
            LocalDate.parse(v);
        }
    }

    private static void thresholds(String value) {
        JsonNode n = JSON.readTree(value);
        require(n.isObject());
        require(new BigDecimal(n.path("defaultSales").asString("")).signum() > 0);
        BigDecimal near = new BigDecimal(n.path("nearRatio").asString("0.8"));
        require(near.signum() > 0 && near.compareTo(BigDecimal.ONE) <= 0);
        for (Map.Entry<String, JsonNode> e : n.path("states").properties()) {
            require(STATE.matcher(e.getKey()).matches());
        }
    }

    private static void states(String value) {
        for (String s : value.split(",")) {
            if (!s.isBlank()) {
                require(STATE.matcher(s.strip()).matches());
            }
        }
    }

    private static void require(boolean ok) {
        if (!ok) {
            throw new IllegalArgumentException();
        }
    }

    private static BizException invalid(String key) {
        return new BizException(
                ConfigError.CONFIG_VALUE_INVALID, MessageText.variant(ConfigError.CONFIG_VALUE_INVALID, "tax", key));
    }
}
