package com.yuanyuan.events.b2b;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 报价已发送给采购商（b2b-events）。bizNo = 报价号。不带金额。
 *
 * @param versionNo 商机内的报价版本
 * @param contactId 报价发给哪个联系人
 * @param operatorId 发送的员工 id
 * @param bizCode 业务身份编码
 */
public record QuoteSent(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String opportunityNo,
        int versionNo,
        long contactId,
        long operatorId,
        String bizCode)
        implements DomainEvent, BizCoded {

    public QuoteSent {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
