package com.yuanyuan.payment.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 管理后台“支付与退款”的拒付部分（支付“服务接口”PaymentAdminApi：listDisputes / updateDispute / submitDisputeEvidence / acceptDispute；
 * 管理后台 #12“拒付（chargeback）跟进（接受拒付需双人复核）”）。迭代 4 只实现拒付，对账与线下退款随后续迭代追加。调用方：web-admin
 * （资金类操作的审计在 web-admin 与调用同一事务内记录：支付模块的依赖只有 config 与 channel-payment，不能调 AuditApi，变更 iteration-4 #42）。
 *
 * <p>设计 {@code acceptDispute(disputeNo, operatorId, reviewerId)} 一次带两人；实现拆为发起与复核两步（{@link #requestAcceptDispute} /
 * {@link #approveAcceptDispute}），复核人 ≠ 发起人，复核通过才调渠道接受（变更 #42）。证据先在本地草稿编辑（{@link #saveDisputeEvidence}），
 * 提交（{@link #submitDisputeEvidence}）把草稿经 channel-payment 发给渠道并记一条提交记录。
 */
public interface PaymentAdminApi {

    PageResult<DisputeView> listDisputes(DisputeQuery q);

    /** @throws com.yuanyuan.common.BizException PAY_DISPUTE_NOT_FOUND */
    DisputeDetailView getDispute(String disputeNo);

    /** 指派与备注（状态只随渠道事件推进，不能手工改结果）。 */
    DisputeView updateDispute(UpdateDisputeCommand cmd);

    /**
     * 保存证据草稿（只存本地，不发渠道）。字段名用渠道证据字段（product_description、shipping_tracking_number、uncategorized_text 等），
     * 不支持的字段抛 PAY_DISPUTE_EVIDENCE_INVALID；已提交或已结案抛 PAY_DISPUTE_STATE。
     */
    DisputeDetailView saveDisputeEvidence(String disputeNo, Map<String, String> fields, long operatorId);

    /** 把当前草稿提交给渠道（之后不可再改）；渠道失败记 FAILED 提交记录并抛 PAY_CHANNEL_UNAVAILABLE（已有错误码）。 */
    DisputeDetailView submitDisputeEvidence(String disputeNo, long operatorId);

    /** 发起接受拒付（不抗辩），等待另一人复核。 */
    DisputeView requestAcceptDispute(String disputeNo, long operatorId, String remark);

    /**
     * 复核接受拒付：approved = true 调渠道接受（结果仍以 charge.dispute.closed 为准，届时记 ACCEPTED）；false 撤回发起。
     *
     * @throws com.yuanyuan.common.BizException PAY_DISPUTE_REVIEW_REQUIRED（未发起或复核人 = 发起人）
     */
    DisputeView approveAcceptDispute(String disputeNo, long reviewerId, boolean approved);

    /** 允许的证据字段（与渠道一致），供后台表单。 */
    List<String> evidenceFields();

    /** @param status OPEN / UNDER_REVIEW / WON / LOST / ACCEPTED，空 = 全部 */
    record DisputeQuery(String status, String keyword, PageQuery page) {}

    record UpdateDisputeCommand(String disputeNo, Long assigneeId, String remark, long operatorId) {}

    /**
     * @param status OPEN / UNDER_REVIEW / WON / LOST / ACCEPTED
     * @param acceptPending 已发起接受拒付、待复核
     */
    record DisputeView(
            String disputeNo,
            String payNo,
            String txnNo,
            String parentOrderNo,
            Money amount,
            String reason,
            String status,
            String channelStatus,
            Instant evidenceDueBy,
            boolean evidenceDraftReady,
            Instant evidenceSubmittedAt,
            boolean acceptPending,
            Long assigneeId,
            Instant openedAt,
            Instant closedAt) {}

    /**
     * @param evidenceDraft 当前证据草稿（字段名 → 文本）
     * @param paymentFacts 支付侧已知的举证事实（卡品牌尾号、付款时间、3DS 等，不含完整卡号），供运营参考
     */
    record DisputeDetailView(
            DisputeView dispute,
            Map<String, String> evidenceDraft,
            Map<String, String> paymentFacts,
            Long acceptedBy,
            Long acceptApprovedBy,
            String remark,
            List<EvidenceSubmissionView> submissions) {}

    /** @param status SENT / FAILED */
    record EvidenceSubmissionView(
            String submissionNo,
            String action,
            String status,
            String channelStatus,
            String failCode,
            List<String> fieldNames,
            long operatorId,
            Instant createdAt) {}
}
