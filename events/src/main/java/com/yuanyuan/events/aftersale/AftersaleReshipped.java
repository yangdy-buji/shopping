package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 补发已出库：通知买家；二期结算按责任方记补发成本；供应链按原因码判定供应商责任、生成索赔草稿（平台 SPI S6）。bizNo = aftersaleNo。
 *
 * @param reasonCode 售后原因码（aftersale_reason.code）；发布登记里的旧事件为空
 */
public record AftersaleReshipped(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String orderNo,
        long userId,
        long sellerId,
        String reshipDeliveryNo,
        List<ReshipLineBrief> lines,
        String responsibility,
        String reasonCode,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public AftersaleReshipped {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
