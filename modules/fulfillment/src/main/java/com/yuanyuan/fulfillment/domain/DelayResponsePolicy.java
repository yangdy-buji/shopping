package com.yuanyuan.fulfillment.domain;

import com.yuanyuan.fulfillment.api.DelayConsent;
import com.yuanyuan.fulfillment.api.DelayNoticeOutcome;
import java.time.Instant;

/**
 * FTC 延迟通知“现在能做什么”的唯一判定：展示（买家端按钮、后台状态）与执行（回复接口、截止任务）共用（变更 iteration-5 #171）。
 * <ul>
 *   <li>同意等待：最新一次、未发货、未取消、未回复、未过截止</li>
 *   <li>取消退款：最新一次、未发货、未取消。同意或视为同意之后仍可取消（通知文案承诺“发货前可取消”，16 CFR 435.2(b)(1)）；
 *       须明确同意的通知过截止后不能再回复，订单将自动取消</li>
 * </ul>
 */
public final class DelayResponsePolicy {

    private DelayResponsePolicy() {}

    /**
     * @param response delivery_delay_notice.response：null / CONSENT / CANCEL / DEEMED / EXPIRED
     * @param latest 是发货单最新一次通知
     * @param unshipped 发货单仍未全部发出
     * @param canceled 发货单已进入取消（delay_notice_status = CANCELLED）
     */
    public record Facts(
            String response,
            boolean latest,
            boolean unshipped,
            boolean canceled,
            boolean consentRequired,
            Instant deadline,
            Instant now) {

        boolean open() {
            return latest && unshipped && !canceled;
        }

        boolean beforeDeadline() {
            return deadline.isAfter(now);
        }
    }

    public static boolean canConsent(Facts f) {
        return f.response() == null && f.open() && f.beforeDeadline();
    }

    public static boolean canCancel(Facts f) {
        if (!f.open()) {
            return false;
        }
        if (f.response() == null) {
            // 视为同意型过截止但任务还没结算：效果等同已视为同意，仍可取消
            return f.beforeDeadline() || !f.consentRequired();
        }
        return "CONSENT".equals(f.response()) || "DEEMED".equals(f.response());
    }

    public static DelayNoticeOutcome outcome(Facts f) {
        if (f.response() != null) {
            return switch (f.response()) {
                case "CONSENT" -> DelayNoticeOutcome.CONSENTED;
                case "DEEMED" -> DelayNoticeOutcome.DEEMED;
                case "CANCEL" -> DelayNoticeOutcome.DECLINED;
                default -> f.latest() && f.canceled() ? DelayNoticeOutcome.AUTO_CANCELED : DelayNoticeOutcome.CLOSED;
            };
        }
        if (f.latest() && f.canceled()) {
            return DelayNoticeOutcome.AUTO_CANCELED;
        }
        return f.open() ? DelayNoticeOutcome.PENDING : DelayNoticeOutcome.CLOSED;
    }

    /** 这一次通知的同意状态。 */
    public static DelayConsent consent(String response) {
        if (response == null) {
            return DelayConsent.NONE;
        }
        return switch (response) {
            case "CONSENT" -> DelayConsent.EXPRESS;
            case "DEEMED" -> DelayConsent.DEEMED;
            case "CANCEL" -> DelayConsent.DECLINED;
            default -> DelayConsent.NONE;
        };
    }
}
