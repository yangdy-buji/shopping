package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.domain.CompanyDedup;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.core.type.TypeReference;

/** 询盘里填的与联系人资料不同的字段（{@code contact_diff_cipher} 的明文）：判定口径只在这里。 */
final class ContactDiff {

    static final String NAME = "contactName";
    static final String EMAIL = "email";
    static final String PHONE = "phone";
    static final String COMPANY = "company";

    private static final TypeReference<Map<String, String>> STRINGS = new TypeReference<>() {};

    private ContactDiff() {}

    /** 联系人现在的资料。 */
    record Profile(String name, String email, String phone, String company) {

        @Override
        public String toString() {
            return "Profile[]";
        }
    }

    /** 值为 null 的字段没有填，不算差异。 */
    static Map<String, String> of(String name, String email, String phone, String company, Profile p) {
        Map<String, String> d = new LinkedHashMap<>();
        if (name != null && !name.equalsIgnoreCase(orEmpty(p.name()))) {
            d.put(NAME, name);
        }
        if (email != null && !email.equalsIgnoreCase(orEmpty(p.email()))) {
            d.put(EMAIL, email);
        }
        if (phone != null && !digits(phone).equals(digits(orEmpty(p.phone())))) {
            d.put(PHONE, phone);
        }
        if (company != null && !CompanyDedup.normalize(company).equals(CompanyDedup.normalize(orEmpty(p.company())))) {
            d.put(COMPANY, company);
        }
        return d;
    }

    /** 资料改了之后还剩下的差异。 */
    static Map<String, String> remaining(Map<String, String> diff, Profile p) {
        return of(diff.get(NAME), diff.get(EMAIL), diff.get(PHONE), diff.get(COMPANY), p);
    }

    static Map<String, String> read(String json) {
        return json == null || json.isBlank() ? Map.of() : B2bJson.JSON.readValue(json, STRINGS);
    }

    /** 没有差异为 null。 */
    static String write(Map<String, String> diff) {
        return diff.isEmpty() ? null : B2bJson.JSON.writeValueAsString(diff);
    }

    private static String digits(String s) {
        return s.replaceAll("\\D", "");
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }
}
