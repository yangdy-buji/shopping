package com.yuanyuan.events.config;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 扩展定义变更（专题“模型扩展与打标”§8）。订阅方：商品（capabilities 变更后重算持有该标签的 offer 能力位）。bizNo = code。
 *
 * @param status DRAFT / ACTIVE / DEPRECATED / RETIRED
 */
public record ExtDefinitionChanged(
        String eventId, String bizNo, Instant occurredAt, String code, int version, String status, String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public ExtDefinitionChanged {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
