package com.yuanyuan.aftersale.domain;

import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleRefundStatus;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import java.util.ArrayList;
import java.util.List;

/**
 * 售后单可执行动作（展示与执行共用同一判定，根约定“展示与执行共用同一套判定”）：AftersaleView.actions / 详情 actions 由它计算，
 * 写操作执行前调 {@link #require}。
 */
public final class AftersaleActionPolicy {

    // 买家
    public static final String CANCEL = "CANCEL";
    public static final String MODIFY = "MODIFY";
    public static final String SUBMIT_RETURN = "SUBMIT_RETURN";
    public static final String DOWNLOAD_LABEL = "DOWNLOAD_LABEL";
    public static final String ESCALATE = "ESCALATE";
    /** 丢件后选择退款或补发（reportNotReceived(preferReship)）。 */
    public static final String CHOOSE_RESOLUTION = "CHOOSE_RESOLUTION";
    /** 退回发件人（地址原因）7 天内选择改地址免费重发或退款（resolveReturnToSender，变更 iteration-4 #382）。 */
    public static final String CHOOSE_REDELIVERY = "CHOOSE_REDELIVERY";
    /** 系统单等买家选择的细分节点：丢件。 */
    public static final String LOST_CHOICE = "LOST_CHOICE";
    /** 系统单等买家选择的细分节点：退回发件人（地址原因）。 */
    public static final String RTS_CHOICE = "RTS_CHOICE";
    // 管理后台
    public static final String APPROVE = "APPROVE";
    public static final String REJECT = "REJECT";
    public static final String NEGOTIATE = "NEGOTIATE";
    public static final String INSPECT = "INSPECT";
    public static final String RETRY_REFUND = "RETRY_REFUND";
    /** 已完成服务的质量问题安排免费重新上门（迭代 6 切片 6A）。 */
    public static final String REDO_SERVICE = "REDO_SERVICE";

    private AftersaleActionPolicy() {}

    /**
     * 判定所需的售后单事实。
     *
     * @param inspected 退货已验收
     * @param refundOnScan 首扫即退（到仓后补验收）
     */
    public record Facts(
            AftersaleStatus status,
            String subNode,
            AftersaleType type,
            ReturnMethod returnMethod,
            AftersaleRefundStatus refundStatus,
            boolean hasLabel,
            boolean inspected,
            boolean refundOnScan,
            boolean disputeHold) {}

    public static List<String> buyer(Facts f) {
        List<String> out = new ArrayList<>();
        switch (f.status()) {
            case WAIT_SELLER_AUDIT -> {
                if (LOST_CHOICE.equals(f.subNode())) {
                    out.add(CHOOSE_RESOLUTION);
                } else if (RTS_CHOICE.equals(f.subNode())) {
                    out.add(CHOOSE_REDELIVERY);
                    out.add(ESCALATE);
                } else {
                    out.add(CANCEL);
                    out.add(MODIFY);
                    out.add(ESCALATE);
                }
            }
            case WAIT_BUYER_RETURN -> {
                out.add(CANCEL);
                if (f.hasLabel()) {
                    out.add(DOWNLOAD_LABEL);
                }
                if (f.returnMethod() != ReturnMethod.RETURNLESS) {
                    out.add(SUBMIT_RETURN);
                }
            }
            case WAIT_SELLER_RECEIVE -> {
                if (f.hasLabel()) {
                    out.add(DOWNLOAD_LABEL);
                }
                out.add(ESCALATE);
            }
            case REJECTED -> {
                out.add(CANCEL);
                out.add(MODIFY);
                out.add(ESCALATE);
            }
            case REFUNDING, RESHIPPING, CLOSED -> out.add(ESCALATE);
            default -> {}
        }
        return out;
    }

    public static List<String> seller(Facts f) {
        List<String> out = new ArrayList<>();
        switch (f.status()) {
            case WAIT_SELLER_AUDIT -> {
                out.add(APPROVE);
                out.add(REJECT);
                out.add(NEGOTIATE);
            }
            case WAIT_SELLER_RECEIVE -> {
                out.add(INSPECT);
                out.add(NEGOTIATE);
            }
            case REFUNDING -> {
                if (f.refundStatus() == AftersaleRefundStatus.FAILED
                        || f.refundStatus() == AftersaleRefundStatus.OFFLINE_PENDING) {
                    out.add(RETRY_REFUND);
                }
                if (f.refundOnScan() && !f.inspected()) {
                    out.add(INSPECT);
                }
                out.add(NEGOTIATE);
            }
            case REFUNDED -> {
                if (f.refundOnScan() && !f.inspected()) {
                    out.add(INSPECT);
                }
            }
            case INTERCEPTING, WAIT_BUYER_RETURN, REJECTED, RESHIPPING -> out.add(NEGOTIATE);
            default -> {}
        }
        if (f.disputeHold()) {
            out.remove(APPROVE);
            out.remove(RETRY_REFUND);
        }
        return out;
    }

    public static void require(List<String> actions, String action) {
        if (!actions.contains(action)) {
            throw new BizException(
                    AftersaleError.AFTERSALE_STATE_INVALID,
                    MessageText.variant(AftersaleError.AFTERSALE_STATE_INVALID, "actionNotAllowed", action));
        }
    }
}
