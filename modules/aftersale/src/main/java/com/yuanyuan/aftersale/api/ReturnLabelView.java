package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 退货面单（买家页“下载退货标签”）。
 */
public record ReturnLabelView(
        String carrierCode, String trackingNo, String labelUrl, String qrCodeUrl, Money fee, Instant expiresAt) {}
