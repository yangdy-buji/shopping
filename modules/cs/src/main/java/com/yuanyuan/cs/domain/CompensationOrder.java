package com.yuanyuan.cs.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.cs.api.CompensationStatus;
import com.yuanyuan.cs.api.CsError;
import com.yuanyuan.cs.api.PayoutMethod;

/**
 * 赔付单聚合的状态规则（设计 §2 CompensationOrder）：PENDING_APPROVAL → APPROVED / REJECTED / CANCELLED；APPROVED → PAID（发券成功或打款登记）；
 * PAID → PENDING_PAYOUT（未用券改打款）→ PAID。持久化字段在 infrastructure 行对象，本类只承载状态与审批人规则，便于单测。
 */
public final class CompensationOrder {

    private final long createdBy;
    private final int approvalLevel;
    private CompensationStatus status;
    private PayoutMethod payoutMethod;
    private Long approvedBy;
    private Long secondApprovedBy;
    private Long couponId;
    private String payoutRef;
    private boolean switchedFromCoupon;

    public CompensationOrder(
            long createdBy,
            int approvalLevel,
            CompensationStatus status,
            PayoutMethod payoutMethod,
            Long approvedBy,
            Long secondApprovedBy,
            Long couponId,
            String payoutRef,
            boolean switchedFromCoupon) {
        this.createdBy = createdBy;
        this.approvalLevel = approvalLevel;
        this.status = status;
        this.payoutMethod = payoutMethod;
        this.approvedBy = approvedBy;
        this.secondApprovedBy = secondApprovedBy;
        this.couponId = couponId;
        this.payoutRef = payoutRef;
        this.switchedFromCoupon = switchedFromCoupon;
    }

    /** 新建：第 1 级创建即通过（坐席自批，approvedBy = 发起人），其余待审批。 */
    public static CompensationOrder create(long createdBy, int approvalLevel, PayoutMethod method) {
        if (approvalLevel < 1 || approvalLevel > 3) {
            throw new IllegalArgumentException("approval level must be 1..3");
        }
        CompensationOrder o = new CompensationOrder(
                createdBy, approvalLevel, CompensationStatus.PENDING_APPROVAL, method, null, null, null, null, false);
        if (approvalLevel == 1) {
            o.approvedBy = createdBy;
            o.status = CompensationStatus.APPROVED;
        }
        return o;
    }

    /**
     * 第 2 级一人审批；第 3 级两人依次复核；审批人不得为发起人，两名复核人不得相同。
     *
     * @return true 表示本次审批后已通过（第 3 级第一人复核后返回 false，状态仍为 PENDING_APPROVAL）
     */
    public boolean approve(long approverId, int approverMaxLevel) {
        require(status == CompensationStatus.PENDING_APPROVAL, CsError.CS_COMPENSATION_STATE);
        require(approverId != createdBy, CsError.CS_COMPENSATION_APPROVER_INVALID);
        require(approverMaxLevel >= approvalLevel, CsError.CS_COMPENSATION_LEVEL_EXCEEDED);
        if (approvalLevel < 3) {
            approvedBy = approverId;
            status = CompensationStatus.APPROVED;
            return true;
        }
        if (approvedBy == null) {
            approvedBy = approverId;
            return false;
        }
        require(approvedBy != approverId, CsError.CS_COMPENSATION_APPROVER_INVALID);
        secondApprovedBy = approverId;
        status = CompensationStatus.APPROVED;
        return true;
    }

    /** 驳回：同样不得为发起人、须有额度。 */
    public void reject(long approverId, int approverMaxLevel) {
        require(status == CompensationStatus.PENDING_APPROVAL, CsError.CS_COMPENSATION_STATE);
        require(approverId != createdBy, CsError.CS_COMPENSATION_APPROVER_INVALID);
        require(approverMaxLevel >= approvalLevel, CsError.CS_COMPENSATION_LEVEL_EXCEEDED);
        status = CompensationStatus.REJECTED;
    }

    public void markCouponIssued(long couponId) {
        require(
                status == CompensationStatus.APPROVED && payoutMethod == PayoutMethod.COUPON,
                CsError.CS_COMPENSATION_STATE);
        this.couponId = couponId;
        status = CompensationStatus.PAID;
    }

    /**
     * 人工打款登记：APPROVED（MANUAL_PAYOUT）或 PENDING_PAYOUT → PAID。
     *
     * @return true 表示首次发放（需要发 CompensationPaid）；改发放方式后的登记返回 false（不重发）
     */
    public boolean registerPayout(String ref) {
        boolean first = status == CompensationStatus.APPROVED && payoutMethod == PayoutMethod.MANUAL_PAYOUT;
        require(first || status == CompensationStatus.PENDING_PAYOUT, CsError.CS_COMPENSATION_STATE);
        this.payoutRef = ref;
        status = CompensationStatus.PAID;
        return first;
    }

    /** 未使用的赔付券改人工打款：调用方先作废券，成功后调本方法；不重发 CompensationPaid。 */
    public void switchToManual() {
        require(
                status == CompensationStatus.PAID && payoutMethod == PayoutMethod.COUPON,
                CsError.CS_COMPENSATION_SWITCH_DENIED);
        payoutMethod = PayoutMethod.MANUAL_PAYOUT;
        switchedFromCoupon = true;
        status = CompensationStatus.PENDING_PAYOUT;
    }

    private static void require(boolean ok, CsError code) {
        if (!ok) {
            throw new BizException(code);
        }
    }

    public long createdBy() {
        return createdBy;
    }

    public int approvalLevel() {
        return approvalLevel;
    }

    public CompensationStatus status() {
        return status;
    }

    public PayoutMethod payoutMethod() {
        return payoutMethod;
    }

    public Long approvedBy() {
        return approvedBy;
    }

    public Long secondApprovedBy() {
        return secondApprovedBy;
    }

    public Long couponId() {
        return couponId;
    }

    public String payoutRef() {
        return payoutRef;
    }

    public boolean switchedFromCoupon() {
        return switchedFromCoupon;
    }
}
