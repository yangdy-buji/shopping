package com.yuanyuan.events.user;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 同意状态变化（user-events，系统交互 §5）：consent_state 每次实际变化发布一次（含注册时的初始同意）。
 * 订阅方：通知（MARKETING_EMAIL / MARKETING_SMS 的只读副本，通知与统计 §4）。
 * 不带个人信息：subjectId 是用户 id 或访客随机 id，IP 与 UA 只留在 consent_record。
 *
 * @param subjectType USER / VISITOR
 * @param purpose ConsentPurpose 名称（事件契约库不依赖用户模块的枚举）
 * @param status GRANTED / DENIED / WITHDRAWN
 * @param source ConsentSource 名称
 */
public record ConsentChanged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String subjectType,
        String subjectId,
        String purpose,
        String status,
        String source,
        String textVersion,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public ConsentChanged {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
