package com.yuanyuan.aftersale.domain;

import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleRecallApi.RecallLineStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import java.util.Locale;
import java.util.Set;

/**
 * 召回类售后的判定（纯函数，变更 iteration-5 #69、#70）。召回售后不走 {@link ReturnPolicyEngine}：
 * 不受退货窗口、质量期、不可退标记、滥用名单约束，一律免退货；补救方式由召回单决定，买家只能领取该方式。
 * 登记与领取、买家端按钮共用这里的判定（展示与执行同一套）。
 */
public final class RecallClaimRules {

    public static final Set<String> REMEDIES = Set.of("REFUND", "REPLACE", "REPAIR");

    private RecallClaimRules() {}

    /** 补救方式对应的处理。 */
    public enum Route {
        /** 仅退款（已发货），政策内自动同意并退款，免退货。 */
        REFUND_RETURNLESS,
        /** 补发（换新件），进待审核由运营安排；无货可转退款。 */
        RESHIP_REVIEW,
        /** 转客服工单安排维修，不建售后单。 */
        CS_CASE
    }

    /** 事件登记时行的初始状态：未出库 → 系统退款；已出库 → 可领取；没有可退余量或已在别的售后单里 → 跳过（只记录）。 */
    public static RecallLineStatus initialStatus(boolean shipped, boolean refundable, boolean locked) {
        if (!refundable || locked) {
            return RecallLineStatus.SKIPPED;
        }
        return shipped ? RecallLineStatus.ELIGIBLE : RecallLineStatus.AUTO_REFUND;
    }

    public static boolean claimable(RecallLineStatus status) {
        return status == RecallLineStatus.ELIGIBLE;
    }

    /** 领取：行须 ELIGIBLE，choice 须等于召回补救方式。 */
    public static Route route(RecallLineStatus status, String remedy, String choice) {
        if (!claimable(status)) {
            throw new BizException(
                    AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                    MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "recallNotClaimable"));
        }
        String c = choice == null ? "" : choice.trim().toUpperCase(Locale.ROOT);
        if (!c.equals(remedy)) {
            throw new BizException(
                    AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                    MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "recallRemedy", remedy));
        }
        return switch (c) {
            case "REFUND" -> Route.REFUND_RETURNLESS;
            case "REPLACE" -> Route.RESHIP_REVIEW;
            default -> Route.CS_CASE;
        };
    }

    /** 处理方式对应的售后类型（CS_CASE 不建售后单）。 */
    public static AftersaleType type(Route route) {
        return switch (route) {
            case REFUND_RETURNLESS -> AftersaleType.REFUND_ONLY_SHIPPED;
            case RESHIP_REVIEW -> AftersaleType.RESHIP;
            case CS_CASE -> null;
        };
    }

    /** 政策内（自动同意）只有退款；换新须运营确认换新件与库存。 */
    public static boolean autoApprove(Route route) {
        return route == Route.REFUND_RETURNLESS;
    }
}
