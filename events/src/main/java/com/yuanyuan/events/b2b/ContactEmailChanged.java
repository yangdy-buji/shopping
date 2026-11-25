package com.yuanyuan.events.b2b;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 后台更正了联系人邮箱（b2b-events）。bizNo = 联系人 id；不带邮箱。消费方 b2b（给新邮箱发验证链接、给验证过的旧邮箱发通知，发信时再读）。
 *
 * @param changeId b2b_contact_email_change.id（30 天后删除）
 * @param operatorId 操作的员工 id
 * @param bizCode 业务身份编码
 */
public record ContactEmailChanged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long contactId,
        long changeId,
        long operatorId,
        String bizCode)
        implements DomainEvent, BizCoded {

    public ContactEmailChanged {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
