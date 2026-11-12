package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 退货物流与验收。
 *
 * @param shipBy 寄回截止（批准后 30 天）
 * @param labelIssue 预付面单购买问题（变更 iteration-5 #711）：RETRYING = 暂时失败、系统稍后自动重试；FAILED = 生成失败已转客服，
 *     买家可改为自寄；无问题为空
 * @param trackException 退货包裹最近一次轨迹异常（变更 iteration-5 #713）：EXCEPTION / RETURN_TO_SENDER，无异常为空
 */
public record ReturnShipmentView(
        ReturnMethod method,
        String carrierCode,
        String trackingNo,
        String labelUrl,
        String qrCodeUrl,
        Money labelFee,
        Instant shipBy,
        Instant shippedAt,
        Instant signedAt,
        InspectResult inspectResult,
        String inspectRemark,
        String labelIssue,
        String trackException) {

    public static final String LABEL_RETRYING = "RETRYING";
    public static final String LABEL_FAILED = "FAILED";
}
