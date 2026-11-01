package com.yuanyuan.cs.api;

import java.time.Instant;
import java.util.List;

/**
 * 举报与侵权通知明细（权利人联系方式加密存 cs_contact，此处不返回）。
 *
 * @param completeness COMPLETE / INCOMPLETE
 */
public record NoticeView(
        String kind,
        List<Long> offerIds,
        String workDescription,
        boolean goodFaithStatement,
        boolean accuracyStatement,
        String completeness,
        NoticeStage stage,
        Instant restoreDueAt,
        boolean rightsHolderAction) {}
