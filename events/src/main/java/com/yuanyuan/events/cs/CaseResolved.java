package com.yuanyuan.events.cs;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 工单结案：通知发结案与满意度邀请、report。bizNo = caseNo。
 *
 * @param bizCode 关联订单的业务身份编码（如 self.vsmall.2c；平台 SPI 计划 A6，变更 platform-spi #52）；与订单无关为空串。A6 之前登记的事件反序列化为空串
 */
public record CaseResolved(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String caseNo,
        String type,
        long requesterId,
        String requesterType,
        String resolutionCode,
        long firstResponseSeconds,
        long resolveSeconds,
        boolean slaBreached,
        String bizCode)
        implements DomainEvent, BizCoded {

    /** 旧格式（A6 之前未带 bizCode）的事件反序列化时缺失的业务身份按空串处理，不抛异常。 */
    public CaseResolved {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
