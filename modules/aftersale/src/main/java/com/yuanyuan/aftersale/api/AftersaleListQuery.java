package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.PageQuery;
import java.time.Instant;
import java.util.List;

/**
 * 列表查询；queue 只用于管理后台异常队列，买家端忽略。
 */
public record AftersaleListQuery(
        List<AftersaleStatus> statuses,
        AftersaleType type,
        AftersaleQueue queue,
        String orderNo,
        Instant from,
        Instant to,
        String keyword,
        PageQuery page) {}
