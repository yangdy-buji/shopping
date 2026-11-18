package com.yuanyuan.spi.payment;

import java.util.Map;
import java.util.TreeSet;

/**
 * 拒付证据（文本字段，对应 Stripe dispute evidence 的同名字段；为空的不提交）。
 *
 * @param idempotencyKey 幂等键（提交记录号）
 * @param fields 字段名 → 文本，如 product_description、shipping_tracking_number
 */
public record DisputeEvidence(
        String channelDisputeId, String idempotencyKey, Map<String, String> fields, boolean submit) {

    /** 证据可能含姓名、地址、邮箱：只输出字段名。 */
    @Override
    public String toString() {
        return "DisputeEvidence[channelDisputeId=" + channelDisputeId + ", idempotencyKey=" + idempotencyKey
                + ", fields=" + (fields == null ? null : new TreeSet<>(fields.keySet())) + ", submit=" + submit + "]";
    }
}
