package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 时间线；internalNote 只在管理后台返回。
 */
public record LogView(
        ActorType actorType,
        AftersaleAction action,
        String content,
        Money proposedAmount,
        List<String> evidenceUrls,
        Instant at) {}
