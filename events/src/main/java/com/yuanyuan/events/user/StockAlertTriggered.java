package com.yuanyuan.events.user;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 到货通知触发（用户、商家与权限“领域事件”；波次 3 切片 U1，变更 iteration-5 #204）：库存 StockChanged(inStock = true) 后，用户模块按订阅顺序分批发布，
 * 每条对应一个 stock_alert 行由 WAITING 变为 NOTIFIED（同一事务）。通知模块发 BACK_IN_STOCK。
 *
 * <p>比设计多 alertId、cycle（重新订阅复用同一行，幂等键要区分每一轮）与 productTitle、productUrl（通知模块不依赖商品）。不含个人信息，收件地址由 RecipientResolver 解析。
 *
 * @param bizNo stock_alert.id
 * @param cycle 这一轮订阅的区分值（行的 version）
 * @param productUrl 站内相对路径
 */
public record StockAlertTriggered(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long alertId,
        int cycle,
        long buyerId,
        long offerId,
        long productId,
        String channel,
        String productTitle,
        String productUrl,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public StockAlertTriggered {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
