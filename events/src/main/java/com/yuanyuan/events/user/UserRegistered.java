package com.yuanyuan.events.user;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 买家注册（user-events）。订阅方：通知（欢迎邮件，后续迭代）、报表。不带邮箱等明文个人信息。 */
public record UserRegistered(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long userId,
        String registerSource,
        boolean marketingEmailOptIn)
        implements DomainEvent {}
