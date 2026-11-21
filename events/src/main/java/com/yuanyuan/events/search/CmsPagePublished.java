package com.yuanyuan.events.search;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 内容页发布（cms-events，系统交互 §5；变更 iteration-5 #245）。bizNo = slug。HELP 与 POLICY 都发。消费方：通知（materialChange = true → POLICY_UPDATE 分批告知）、
 * web-buyer（失效买家站缓存）、配置（Terms 生效时更新 site.legal.terms-version）。定时生效的版本到点再发一次（materialChange = false），
 * 所以 effectiveAt 晚于 occurredAt 表示还没生效（变更 iteration-5 #520–#526）。
 */
public record CmsPagePublished(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String slug,
        int versionNo,
        boolean materialChange,
        Instant effectiveAt,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public CmsPagePublished {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
