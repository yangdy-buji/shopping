package com.yuanyuan.b2b.api;

import java.util.Arrays;
import java.util.Optional;

/** 询盘里与联系人资料不同、可以采纳的字段。邮箱不在内：走更正邮箱。 */
public enum ContactDiffField {
    CONTACT_NAME("contactName"),
    PHONE("phone"),
    COMPANY("company");

    private final String key;

    ContactDiffField(String key) {
        this.key = key;
    }

    /** 差异里的键（{@code diffFields}）。 */
    public String key() {
        return key;
    }

    public static Optional<ContactDiffField> of(String key) {
        return Arrays.stream(values()).filter(f -> f.key.equals(key)).findFirst();
    }
}
