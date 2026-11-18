package com.yuanyuan.spi.supply;

import java.net.URI;
import java.util.List;

/**
 * 发起索赔。
 *
 * @param claimNo 平台索赔单号 = 幂等键
 * @param order 供应商订单
 * @param type 索赔类型
 * @param lines 涉及的行
 * @param reasonCode 原因码（{@link ClaimOptions#reasonCodes()} 之一）
 * @param description 说明（不得含买家个人信息）
 * @param evidence 证据（有时效的签名地址）
 */
public record ClaimRequest(
        String claimNo,
        SupplierOrderRef order,
        ClaimType type,
        List<ClaimLine> lines,
        String reasonCode,
        String description,
        List<URI> evidence) {

    public ClaimRequest {
        Models.text(claimNo, "claimNo");
        Models.required(order, "order");
        Models.required(type, "type");
        lines = Models.nonEmpty(lines, "lines");
        reasonCode = Models.orEmpty(reasonCode);
        description = Models.orEmpty(description);
        evidence = Models.list(evidence);
    }
}
