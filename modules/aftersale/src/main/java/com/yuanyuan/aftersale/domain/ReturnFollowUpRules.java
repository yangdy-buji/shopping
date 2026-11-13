package com.yuanyuan.aftersale.domain;

import com.yuanyuan.aftersale.api.AftersaleStatus;
import java.time.Duration;
import java.time.Instant;

/**
 * 退货跟进的纯规则（全量 E2E E28–E30，变更 iteration-5 #711–#713）。
 *
 * <ul>
 *   <li>E28 预付面单购买失败：可重试（承运商临时错误、渠道不可用）按 5 / 15 分钟退避由 aftersale.compensate 重试，共 3 次；
 *       不可重试（承运商拒收、地址无效等）或重试用尽转客服 RETURN_LABEL_FAILED，买家可改为自寄（与履约正向自动打单同一退避）。
 *   <li>E29 退货在途超时：in_transit_deadline_at 已过且未签收的退货，不限售后单状态（含首扫即退已退款）转客服 RETURN_IN_TRANSIT 一次；
 *       已关闭（撤销等，没有退款）的不转。
 *   <li>E30 退货包裹轨迹异常：已退款（首扫即退）的立即转客服 RETURN_EXCEPTION；未退款的退回发件人转客服（包裹回到买家手里，
 *       须联系买家重新寄回），未退款的一般异常只记录，由在途超时兜底（承运商异常多为临时，主流平台不为此打扰买家或客服）。
 * </ul>
 */
public final class ReturnFollowUpRules {

    /** 与履约正向自动打单一致（LabelFailures.MAX_ATTEMPTS）。 */
    public static final int MAX_LABEL_ATTEMPTS = 3;

    /** 非业务异常（超时、连接失败、进程错误）记为渠道异常，可重试。 */
    public static final String PROVIDER_ERROR = "PROVIDER_ERROR";

    /** 业务异常但没有给出原因：按不可重试处理。 */
    public static final String UNKNOWN_REASON = "UNKNOWN";

    private ReturnFollowUpRules() {}

    /**
     * 一次面单购买失败后的去向。
     *
     * @param retryAt 下次自动重试时间；为空表示不再自动重试
     * @param giveUp 转客服并提示买家可改自寄
     */
    public record LabelFailure(Instant retryAt, boolean giveUp) {}

    /** @param failCount 含本次在内的失败次数 */
    public static LabelFailure afterLabelFailure(int failCount, boolean retryable, Instant now) {
        if (!retryable || failCount >= MAX_LABEL_ATTEMPTS) {
            return new LabelFailure(null, true);
        }
        Duration backoff = failCount <= 1 ? Duration.ofMinutes(5) : Duration.ofMinutes(15);
        return new LabelFailure(now.plus(backoff), false);
    }

    /**
     * 失败原因：履约业务异常带的 LabelFailReason 名；业务异常没给原因为 {@link #UNKNOWN_REASON}；非业务异常为 {@link #PROVIDER_ERROR}。
     */
    public static String labelFailReason(boolean bizException, String detailsReason) {
        if (detailsReason != null && !detailsReason.isBlank()) {
            return detailsReason;
        }
        return bizException ? UNKNOWN_REASON : PROVIDER_ERROR;
    }

    /** E29：退货在途超时是否转客服（读时判定，扫描与逐单锁内复核共用）；已验收（签收事件没来、仓库按实物验收）的不转。 */
    public static boolean inTransitOverdue(
            AftersaleStatus status,
            Instant inTransitDeadline,
            Instant signedAt,
            Instant inspectedAt,
            Instant overdueCaseAt,
            Instant now) {
        return status != AftersaleStatus.CLOSED
                && inTransitDeadline != null
                && !inTransitDeadline.isAfter(now)
                && signedAt == null
                && inspectedAt == null
                && overdueCaseAt == null;
    }

    /** E29 工单标题：首扫即退已退款的单标明“已退款、货未到仓”（客服按承运商理赔 / 向买家追回处理）。 */
    public static String overdueSubject(boolean refunded) {
        return refunded
                ? "Return overdue: refunded on first scan, package not received at warehouse"
                : "Return overdue: package not received at warehouse within the in-transit limit";
    }

    /**
     * 退货面单失败转客服的工单主题（变更 iteration-5 #762）：按失败原因给可读说明，不写内部枚举；未登记的原因写 “unknown error”。
     * 原因码仍记在售后日志与 labelIssue，客服在工单详情可查。
     */
    public static String labelFailedSubject(String reason) {
        String text = switch (reason == null ? "" : reason) {
            case "ADDRESS_INVALID" -> "the return address is invalid";
            case "MISSING_WEIGHT" -> "the item has no shipping weight";
            case "NO_PACKAGING" -> "no packaging fits the item";
            case "NO_RATE" -> "no carrier rate is available";
            case "INSUFFICIENT_BALANCE" -> "the postage account balance is too low";
            case "CARRIER_REJECTED" -> "the carrier rejected the label";
            case PROVIDER_ERROR -> "the label service was unavailable";
            case "RESTRICTED" -> "the item can't be shipped with this carrier";
            case "AFTERSALE_HOLD", "RISK_HOLD", "DISPUTE_HOLD" -> "the order is on hold";
            default -> "unknown error";
        };
        return "Prepaid return label failed: " + text;
    }

    /** 售后超时转客服的工单主题（变更 iteration-5 #762）：状态与节点给可读说明，未登记的节点不写入。 */
    public static String transferSubject(AftersaleStatus status, String subNode) {
        String state = switch (status) {
            case INTERCEPTING -> "shipment interception not confirmed";
            case WAIT_SELLER_AUDIT -> "waiting for review";
            case WAIT_BUYER_RETURN -> "waiting for the buyer to ship the return";
            case WAIT_SELLER_RECEIVE -> "return on its way to the warehouse";
            case REJECTED -> "request rejected";
            case INTERVENING -> "platform review";
            case REFUNDING -> "refund in progress";
            case REFUNDED -> "refunded";
            case RESHIPPING -> "replacement in progress";
            case RESHIPPED -> "replacement shipped";
            case CLOSED -> "closed";
        };
        String node = switch (subNode == null ? "" : subNode) {
            case "IN_TRANSIT" -> "in transit";
            case "RECEIVED" -> "received, not inspected";
            case "LOST_CHOICE" -> "buyer choice for a lost package";
            case "RTS_CHOICE" -> "buyer choice for a package returned to sender";
            case "POLICY_REVIEW" -> "policy review";
            case "INR_REVIEW" -> "item-not-received review";
            default -> null;
        };
        return "Aftersale needs attention: " + state + (node == null ? "" : " (" + node + ")");
    }

    /** E30 轨迹异常的处理。 */
    public enum ExceptionReaction {
        OPEN_CASE,
        LOG_ONLY
    }

    /**
     * @param refunded 本单已退款或退款中（首扫即退）
     * @param trackStatus EXCEPTION / RETURN_TO_SENDER
     */
    public static ExceptionReaction onTrackException(AftersaleStatus status, boolean refunded, String trackStatus) {
        if (refunded) {
            return ExceptionReaction.OPEN_CASE;
        }
        if (status == AftersaleStatus.CLOSED) {
            return ExceptionReaction.LOG_ONLY;
        }
        return "RETURN_TO_SENDER".equals(trackStatus) ? ExceptionReaction.OPEN_CASE : ExceptionReaction.LOG_ONLY;
    }
}
