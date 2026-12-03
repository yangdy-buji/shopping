package com.yuanyuan.channel.logistics.infrastructure;

import com.yuanyuan.channel.logistics.api.AddressVerifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 本地桩（EasyPost 测试 key 到位前使用，shop.channel.logistics.address-verifier=stub）：
 * 按 USPS 习惯大写并统一常见缩写；ZIP 格式不对、ZIP 为 00000 或街道行以 "UNDELIVERABLE" 开头时视为不可投递，便于测试提示文案。
 *
 * <p>美国以外的地址（中国站，cn-#34）不套 USPS 规则：省市区由保存地址时按行政区划校验，能否投递以快递公司下单结果为准
 * （国内主流电商不另做第三方地址校验），这里原样返回可投递、不改写。
 */
public final class StubAddressVerifier implements AddressVerifier {

    private static final Pattern ZIP = Pattern.compile("^\\d{5}(-\\d{4})?$");

    @Override
    public Verification verify(AddressInput a) {
        if (a.country() != null
                && !a.country().isBlank()
                && !"US".equalsIgnoreCase(a.country().trim())) {
            return new Verification(true, a, false, false, null, List.of());
        }
        List<String> messages = new ArrayList<>();
        boolean deliverable = true;
        if (a.postalCode() == null
                || !ZIP.matcher(a.postalCode().trim()).matches()
                || a.postalCode().startsWith("00000")) {
            deliverable = false;
            messages.add("The ZIP code doesn't look right.");
        }
        if (a.line1() != null && a.line1().toUpperCase(Locale.ROOT).startsWith("UNDELIVERABLE")) {
            deliverable = false;
            messages.add("We couldn't find this street address.");
        }
        boolean poBox = AddressClassifier.isPoBox(a.line1(), a.line2());
        boolean military = AddressClassifier.isMilitary(a.city(), a.region());
        AddressInput suggested = deliverable
                ? new AddressInput(
                        a.name(),
                        a.phone(),
                        normalize(a.line1()),
                        a.line2() == null || a.line2().isBlank() ? null : normalize(a.line2()),
                        upper(a.city()),
                        upper(a.region()),
                        a.postalCode().trim(),
                        a.country() == null ? "US" : upper(a.country()))
                : null;
        return new Verification(deliverable, suggested, poBox, military, deliverable ? Boolean.TRUE : null, messages);
    }

    static String normalize(String line) {
        String s = upper(line).replaceAll("[.,]", " ").replaceAll("\\s+", " ").trim();
        return s.replaceAll("\\bSTREET\\b", "ST")
                .replaceAll("\\bAVENUE\\b", "AVE")
                .replaceAll("\\bBOULEVARD\\b", "BLVD")
                .replaceAll("\\bROAD\\b", "RD")
                .replaceAll("\\bDRIVE\\b", "DR")
                .replaceAll("\\bSUITE\\b", "STE")
                .replaceAll("\\bAPARTMENT\\b", "APT");
    }

    private static String upper(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }
}
