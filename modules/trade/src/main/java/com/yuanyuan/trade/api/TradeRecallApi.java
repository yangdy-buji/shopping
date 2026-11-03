package com.yuanyuan.trade.api;

import java.time.Instant;

/**
 * 召回触达进度（web-admin 召回看板；变更 iteration-5 #68、#71）。交易消费 ProductRecallOpened 后按 product_id / offer_id 扫已付款订单行，
 * 按子单发 OrderRecallRefundRequired（售后与通知据此处理）；进度在交易自己的 recall_notice_task / recall_notice。
 */
public interface TradeRecallApi {

    /** 进度；交易尚未收到该召回（事件未到）时返回 status = PENDING、计数为 0。 */
    RecallProgressView progress(String recallNo);

    /** 立即推进一轮（扫描 + 发送，与定时任务 trade.recall-notice 同一实现）；运营看板“立即推进”与演示用。 */
    RecallProgressView advance(String recallNo);

    /**
     * @param status PENDING（未收到事件）/ SCANNING / NOTIFYING / DONE
     * @param scanRound 1 = 首轮；2 = 补扫（召回开启后 trade.recall.rescan-delay，补上首轮时仍待支付、之后付款成功的订单）
     * @param affectedOrders 涉及的已付款子单数
     * @param affectedLines 涉及的订单行数
     * @param notifiedOrders 已发出触达（OrderRecallRefundRequired）的子单数
     * @param notifiedBuyers 已触达的买家数
     * @param closedUnpaidOrders 按 PRODUCT_BLOCKED 关闭的待支付父单数
     */
    record RecallProgressView(
            String recallNo,
            String status,
            int scanRound,
            long affectedOrders,
            long affectedLines,
            long notifiedOrders,
            long notifiedBuyers,
            long closedUnpaidOrders,
            Instant rescanAt,
            Instant lastRunAt) {}
}
