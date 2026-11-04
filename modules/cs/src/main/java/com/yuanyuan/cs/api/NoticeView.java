package com.yuanyuan.cs.api;

import java.time.Instant;
import java.util.List;

/**
 * 举报与侵权通知明细（请求方联系方式加密存 cs_contact、反通知方联系方式加密存 report_notice，此处都不返回；查看须填理由并记审计）。
 *
 * @param completeness COMPLETE / INCOMPLETE
 * @param reviewedAt 完整性判定时间；为空表示待审核
 * @param takenDownOfferIds 本通知实际下架的 offer（恢复只解封这些）
 * @param counterNotice 反通知要素（不含联系方式）；未收到为空
 */
public record NoticeView(
        String kind,
        List<Long> offerIds,
        String description,
        String workDescription,
        List<String> infringingUrls,
        boolean goodFaithStatement,
        boolean accuracyStatement,
        String signature,
        String completeness,
        NoticeStage stage,
        Instant reviewedAt,
        String reviewReason,
        Instant takenDownAt,
        List<Long> takenDownOfferIds,
        CounterNoticeView counterNotice,
        Instant restoreDueAt,
        boolean rightsHolderAction,
        String decisionReason,
        Instant decidedAt) {

    /** 反通知要素（§512(g)(3)，不含联系方式）。 */
    public record CounterNoticeView(
            String statement,
            String materialLocation,
            boolean consentToJurisdiction,
            String signature,
            Instant receivedAt) {}
}
