package com.yuanyuan.spi.instant;

import com.yuanyuan.common.Money;

/**
 * 配送单的当前情况（查单或推送）。推送只带一部分字段，没带的为空。
 *
 * @param providerOrderNo 服务商单号
 * @param clientOrderNo 平台配送单号（查单可能不返回）
 * @param status 标准状态；只推送费用时为空
 * @param courier 实际接单的运力标准码
 * @param rider 骑手，没接单为空
 * @param cost 实际运费（不含违约金），未结算为空
 * @param penalty 违约金，没有为空
 * @param reason 取消或失败的原因（{@link InstantReasons}），其他状态为空
 * @param note 服务商给的说明，给运营看，可能含个人信息，平台不得写日志
 */
public record InstantOrder(
        String providerOrderNo,
        String clientOrderNo,
        InstantStatus status,
        String courier,
        Rider rider,
        Money cost,
        Money penalty,
        String reason,
        String note) {

    /** 骑手。{@link #toString()} 不输出姓名、电话与位置。 */
    public record Rider(String name, String phone, GeoPoint point) {
        @Override
        public String toString() {
            return "Rider[***]";
        }
    }

    @Override
    public String toString() {
        return "InstantOrder[providerOrderNo=" + providerOrderNo + ", clientOrderNo=" + clientOrderNo + ", status="
                + status + ", courier=" + courier + ", cost=" + cost + ", penalty=" + penalty + ", reason=" + reason
                + "]";
    }
}
