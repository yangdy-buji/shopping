package com.yuanyuan.fulfillment.domain;

import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 服务工单的状态规则（履约“上门服务履约”；迭代 6 切片 6A）。纯函数：写操作校验与买家端展示（bookable / reschedulable）共用同一套判定。
 */
public final class WorkOrderRules {

    /** 上门前 24 小时内不可自助改约。 */
    public static final Duration RESCHEDULE_CUTOFF = Duration.ofHours(24);

    /** 第 2 次买家爽约工单 FAILED。 */
    public static final int MAX_NO_SHOW = 2;

    /** 完工证明：至少一张完工照片 + 签名或确认码。 */
    private static final Set<String> SIGN_OFF = Set.of("SIGNATURE", "OTP_CONFIRM");

    private WorkOrderRules() {}

    /** 事实快照（不依赖行类型，便于单测）。 */
    public record Facts(
            WorkOrderStatus status,
            ServiceType type,
            boolean combined,
            boolean onHold,
            boolean goodsDelivered,
            Instant windowStart) {}

    /**
     * 买家现在可预约：待预约、未暂停、不是合并上门的从属工单；签收后预约的类型须主商品已签收
     * （送装一体正常在下单时选时段，只有占用失效、爽约或改地址才回到待预约，此时不看签收）。
     */
    public static boolean bookable(Facts f) {
        return f.status() == WorkOrderStatus.PENDING_SCHEDULE
                && !f.onHold()
                && !f.combined()
                && (f.type().deliveredByProvider() || f.goodsDelivered());
    }

    /** 买家现在可自助改约：已约、未开工、未暂停，距时段开始超过 24 小时。 */
    public static boolean reschedulable(Facts f, Instant now) {
        return (f.status() == WorkOrderStatus.SCHEDULED || f.status() == WorkOrderStatus.DISPATCHED)
                && !f.onHold()
                && !f.combined()
                && f.windowStart() != null
                && Duration.between(now, f.windowStart()).compareTo(RESCHEDULE_CUTOFF) > 0;
    }

    /** 买家爽约后的去向：第一次回到待预约，第二次 FAILED(BUYER_NO_SHOW)。 */
    public static WorkOrderStatus afterNoShow(int noShowCountAfter) {
        return noShowCountAfter >= MAX_NO_SHOW ? WorkOrderStatus.FAILED : WorkOrderStatus.PENDING_SCHEDULE;
    }

    /** 完工凭证是否齐全：至少一张完工照片 + 签名或确认码。 */
    public static boolean proofComplete(List<String> proofTypes) {
        return proofTypes.contains("AFTER_PHOTO") && proofTypes.stream().anyMatch(SIGN_OFF::contains);
    }

    /** 失败原因须附现场照片（现场不具备条件、商品损坏）。 */
    public static boolean failureNeedsPhoto(String reason) {
        return "SITE_NOT_READY".equals(reason) || "PRODUCT_DAMAGED".equals(reason);
    }

    /** 服务区域匹配优先级：5 位邮编精确匹配 > 3 位前缀；不匹配返回 0。 */
    public static int areaMatch(String areaPrefix, String zip) {
        if (areaPrefix == null || zip == null) {
            return 0;
        }
        String z = zip.length() > 5 ? zip.substring(0, 5) : zip;
        if (areaPrefix.equals(z)) {
            return 2;
        }
        return areaPrefix.length() < z.length() && z.startsWith(areaPrefix) ? 1 : 0;
    }
}
