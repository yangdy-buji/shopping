package com.yuanyuan.plugin.logisticseasypost;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.logistics.ShippingSettings;
import com.yuanyuan.spi.tck.tax.TaxEngineProviderTck;
import java.util.HashMap;
import java.util.Map;

/** 包测试共用：连接 {@code tck}、凭证与参数（含平台下发的承运商映射，取值同 carrier_mapping 表的预置行）。 */
final class EasyPostFixtures {

    static final String API_KEY = "ek_test_wire";
    static final String WEBHOOK_SECRET = "whsec";
    static final String MAPPING =
            "{\"USPS\":\"USPS\",\"UPS\":\"UPS\",\"FEDEX\":\"FedEx\",\"DHL\":\"DHLExpress\",\"ONTRAC\":\"OnTrac\"}";

    private EasyPostFixtures() {}

    static CallContext ctx(String baseUrl) {
        return ctx(baseUrl, Map.of());
    }

    static CallContext ctx(String baseUrl, Map<String, String> extra) {
        Map<String, String> settings = new HashMap<>();
        settings.put("base-url", baseUrl);
        settings.put(ShippingSettings.CARRIER_MAPPING, MAPPING);
        settings.putAll(extra);
        return TaxEngineProviderTck.callContext(Map.of("apiKey", API_KEY, "webhookSecret", WEBHOOK_SECRET), settings);
    }

    static CallContext ctx(Map<String, String> credentials, Map<String, String> settings) {
        return TaxEngineProviderTck.callContext(credentials, settings);
    }
}
