package com.yuanyuan.spi.supply;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.Map;

/**
 * 索赔单的当前视图。
 *
 * @param ref 引用
 * @param type 类型
 * @param status 标准状态
 * @param rawStatus 供应商原始状态码
 * @param refundAmount 供应商同意的退款金额（未确定或非退款时为 null）
 * @param reshipOrder 补发产生的供应商订单（没有时为 null）
 * @param updatedAt 供应商侧最后更新时间（未知为 null）
 * @param attributes 供应商专属字段
 */
public record ClaimView(
        ClaimRef ref,
        ClaimType type,
        ClaimStatus status,
        String rawStatus,
        Money refundAmount,
        SupplierOrderRef reshipOrder,
        Instant updatedAt,
        Map<String, String> attributes) {

    public ClaimView {
        Models.required(ref, "claimView.ref");
        Models.required(type, "claimView.type");
        Models.required(status, "claimView.status");
        rawStatus = Models.orEmpty(rawStatus);
        attributes = Models.attrs(attributes);
    }
}
