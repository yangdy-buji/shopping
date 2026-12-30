package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 管理后台订单列表行（卖家视角与运营视角共用）。
 *
 * @param buyerMasked 掩码后的买家标识（如 j***@gmail.com），不返回明文
 * @param promisedShipBy 承诺发货时间（迭代 3 起有值）
 * @param bizCode 子单业务身份编码（平台 SPI 计划 A3）
 * @param itemSummary 商品摘要：第一个商品行的标题（不含赠品），列表直接看出买了什么（后台验收 2026-12-18 D3）；没有商品行为空
 * @param sellerId 所属商家（变更 iteration-5 #1067）
 * @param userId 下单买家 id（变更 iteration-5 #1076，后台据此取昵称）
 */
public record SellerOrderRowView(
        String orderNo,
        String parentOrderNo,
        OrderStatus status,
        String buyerMasked,
        int itemCount,
        Money payAmount,
        Instant createdAt,
        Instant paidAt,
        Instant promisedShipBy,
        String bizCode,
        String itemSummary,
        List<String> tags,
        long sellerId,
        long userId) {}
