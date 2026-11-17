package com.yuanyuan.events.cs;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 工单超时升级（客服 §6）。订阅方：通知（运营邮箱）。bizNo = caseNo；不带请求人信息与正文。
 *
 * @param level 升级到第几级（1 起）
 * @param notifyRole 策略配置的通知角色 CS_LEAD / CS_MANAGER / LEGAL
 * @param breach FIRST_RESPONSE / RESOLVE
 * @param bizCode 关联订单的业务身份编码（如 self.vsmall.2c；平台 SPI 计划 A6，变更 platform-spi #52）；与订单无关为空串。A6 之前登记的事件反序列化为空串
 */
public record CaseSlaEscalated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String caseNo,
        int level,
        String notifyRole,
        String breach,
        String queueCode,
        String priority,
        String bizCode)
        implements DomainEvent {

    /** 旧格式（A6 之前未带 bizCode）的事件反序列化时缺失的业务身份按空串处理，不抛异常。 */
    public CaseSlaEscalated {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A6 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；客服模块发事件一律传真实业务身份。A7 删除。 */
    public CaseSlaEscalated(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String caseNo,
            int level,
            String notifyRole,
            String breach,
            String queueCode,
            String priority) {
        this(eventId, bizNo, occurredAt, caseNo, level, notifyRole, breach, queueCode, priority, "");
    }
}
