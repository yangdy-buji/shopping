package com.yuanyuan.events.product;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 召回开启（product-events；设计“商品 / 召回（一期最小版）”，变更 iteration-5 #64）。订阅方：交易（按 product_id 或 offer_id 查已付款订单行，
 * 经通知触达买家并开放召回类售后）。bizNo = recallNo。
 *
 * @param productIds 按产品召回（该产品全部 offer 的订单行）；同时已 BLOCKED，搜索经 ProductChanged / OfferChanged 下架
 * @param offerIds 只召回指定 offer（产品未封禁，offer 已 BANNED）；与 productIds 取并集
 * @param remedy REFUND / REPLACE / REPAIR
 * @param title 召回公告标题（英文，买家可见）
 * @param noticeUrl 外部公告链接（如 CPSC 页面），可空
 */
public record ProductRecallOpened(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String recallNo,
        List<Long> productIds,
        List<Long> offerIds,
        String remedy,
        String title,
        String noticeUrl,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public ProductRecallOpened {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
