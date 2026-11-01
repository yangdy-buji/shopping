package com.yuanyuan.channel.logistics.infrastructure;

import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.channel.logistics.api.LogisticsError;
import com.yuanyuan.common.BizException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/**
 * EasyPost Address Verification：POST /v2/addresses，verify = ["delivery"]。密钥只在渠道模块读取（环境变量，AWS 阶段 Secrets Manager）。
 * 渠道不可用时抛 CHANNEL_ADDRESS_VERIFY_UNAVAILABLE，由用户模块降级为“跳过校验并提示买家核对”。
 */
final class EasyPostAddressVerifier implements AddressVerifier {

    private final RestClient http;

    EasyPostAddressVerifier(RestClient http) {
        this.http = http;
    }

    @Override
    public Verification verify(AddressInput a) {
        Map<String, Object> address = new LinkedHashMap<>();
        address.put("street1", a.line1());
        address.put("street2", a.line2());
        address.put("city", a.city());
        address.put("state", a.region());
        address.put("zip", a.postalCode());
        address.put("country", a.country() == null ? "US" : a.country());
        address.put("name", a.name());
        address.put("phone", a.phone());
        JsonNode body;
        try {
            body = http.post()
                    .uri("/v2/addresses")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("address", address, "verify", List.of("delivery")))
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientException e) {
            throw new BizException(
                    LogisticsError.CHANNEL_ADDRESS_VERIFY_UNAVAILABLE,
                    LogisticsError.CHANNEL_ADDRESS_VERIFY_UNAVAILABLE.defaultMessage(),
                    e);
        }
        return parse(a, body);
    }

    static Verification parse(AddressInput original, JsonNode body) {
        JsonNode delivery = body.path("verifications").path("delivery");
        boolean deliverable = delivery.path("success").asBoolean(false);
        List<String> messages = new ArrayList<>();
        for (JsonNode err : delivery.path("errors")) {
            String m = err.path("message").asString("");
            if (!m.isBlank()) {
                messages.add(m);
            }
        }
        AddressInput suggested = deliverable
                ? new AddressInput(
                        original.name(),
                        original.phone(),
                        text(body, "street1"),
                        emptyToNull(text(body, "street2")),
                        text(body, "city"),
                        text(body, "state"),
                        text(body, "zip"),
                        text(body, "country"))
                : null;
        JsonNode res = body.path("residential");
        Boolean residential = res.isBoolean() ? res.asBoolean() : null;
        String line1 = suggested != null ? suggested.line1() : original.line1();
        String line2 = suggested != null ? suggested.line2() : original.line2();
        String city = suggested != null ? suggested.city() : original.city();
        String region = suggested != null ? suggested.region() : original.region();
        return new Verification(
                deliverable,
                suggested,
                AddressClassifier.isPoBox(line1, line2),
                AddressClassifier.isMilitary(city, region),
                residential,
                messages);
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isNull() || v.isMissingNode() ? null : v.asString();
    }

    private static String emptyToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
