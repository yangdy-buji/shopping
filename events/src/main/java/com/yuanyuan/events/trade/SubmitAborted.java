package com.yuanyuan.events.trade;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 下单作废（trade-events）：未落单的提交被判定为废单（专题“废单与资源补偿”）。一期提交在同一事务内、失败即回滚，订阅在二期拆分后启用：
 * inventory（unlock）、promotion（release）、fulfillment（releaseByOrder）按父单号释放，空回滚并写 tombstone。bizNo = parentOrderNo。
 * 一期仍会在判定废单（如提交超时后判定）时发出，供 report 与二期业务事件 OrderSubmitAborted 映射。
 *
 * @param reason VALIDATION / PRICE_CHANGED（含提交时换仓）/ RISK_BLOCKED / RISK_CHALLENGE（迭代 4 #285 追加）/ STOCK_SHORT /
 *     PROMO_LOCK_FAILED / TX_ROLLBACK / TIMEOUT_JUDGED
 * @param resources 已尝试占用的 resource_type（如 LIMIT_COUNTER、PROMOTION、STOCK、SLOT）
 */
public record SubmitAborted(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long userId,
        String reason,
        List<String> resources,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 废单时落单事务已回滚、子单从未落库，没有单据身份，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #74）；紧凑构造器把 null 归一为空串。 */
    public SubmitAborted {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
