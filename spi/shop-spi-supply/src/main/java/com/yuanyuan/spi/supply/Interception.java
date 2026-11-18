package com.yuanyuan.spi.supply;

import java.util.Map;

/**
 * 供应商拦截、需要人工处理的原因（{@link SubmitOutcome.NeedsAction}）。
 *
 * @param code 供应商原始拦截码
 * @param detail 给运营看的说明（不得含个人信息）
 * @param attributes 供应商专属字段
 */
public record Interception(String code, String detail, Map<String, String> attributes) {

    public Interception {
        Models.text(code, "interception.code");
        detail = Models.orEmpty(detail);
        attributes = Models.attrs(attributes);
    }
}
