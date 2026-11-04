package com.yuanyuan.cs.api;

import java.time.Instant;
import java.util.List;

/**
 * 投诉明细。
 *
 * @param evidenceUrls 证据的短时签名 GET 地址（只签 cs/complaint/ 前缀；未配置对象存储时为文件键）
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
        String appealStatus,
        Instant ruledAt) {}
