package com.yuanyuan.cs.api;

import java.util.List;

/**
 * 投诉明细。
 *
 * @param dispositions DispositionType:refNo
 */
public record ComplaintView(
        ComplaintTarget target,
        Long offerId,
        String reasonCode,
        String description,
        List<String> evidenceUrls,
        Ruling ruling,
        String rulingReason,
        List<String> dispositions,
        String appealStatus) {}
