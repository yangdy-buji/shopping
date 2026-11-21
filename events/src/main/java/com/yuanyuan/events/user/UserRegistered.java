package com.yuanyuan.events.user;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 买家注册（user-events）。订阅方：通知（欢迎邮件，后续迭代）、报表。不带邮箱等明文个人信息。 */
public record UserRegistered(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long userId,
        String registerSource,
        boolean marketingEmailOptIn,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public UserRegistered {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
