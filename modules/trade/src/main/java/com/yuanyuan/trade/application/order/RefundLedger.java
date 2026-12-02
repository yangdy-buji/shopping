package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.RefundDetailMapper;
import com.yuanyuan.trade.infrastructure.RefundDetailRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 退款账本 order_refund_detail（专题“价格与金额一致性”§6.2、§7）：售后退款（AFTERSALE）与改地址差额（ADDRESS_CHANGE）按组件写入；
 * 写入前校验每个组件累计已退不超过原值（按绝对值比较，优惠为负数），超出抛异常（监听器消费失败告警、转人工）。
 * 写完以账本合计回写子单 refunded_amount 与 refund_status（禁止组合 4：二者与账本一致）。
 */
@Component
public class RefundLedger {

    /** 一条拆分：itemId = 0 为子单级（运费、运费优惠、运费税、州规定费用）；quantity 只在 ITEM_PRICE 行填写。 */
    public record Entry(
            long itemId, String component, String sourceId, String bearer, BigDecimal amount, BigDecimal quantity) {}

    private final RefundDetailMapper rows;
    private final OrderProgressMapper progress;
    private final IdGenerator ids;

    RefundLedger(RefundDetailMapper rows, OrderProgressMapper progress, IdGenerator ids) {
        this.rows = rows;
        this.progress = progress;
        this.ids = ids;
    }

    /**
     * 写入一次退款的全部拆分；同一 (bizNo, orderNo) 已写过时直接返回 false（幂等）。
     *
     * @return 是否写入
     */
    public boolean record(
            String orderNo, String bizType, String bizNo, String refundNo, List<Entry> entries, LocalDateTime now) {
        // 先锁子单行再做幂等判断与余额校验：并发的两笔退款（不同 bizNo）否则都按旧账本通过校验，
        // 后提交的 syncRefunded 再以旧合计覆盖 refunded_amount（丢失更新）
        if (progress.lockOrder(orderNo) == null) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        if (progress.countRefundRows(bizNo, orderNo) > 0) {
            return false;
        }
        Map<String, RefundDetailRow> merged = new LinkedHashMap<>();
        for (Entry e : entries) {
            if (e.amount() == null
                    || e.amount().signum() == 0
                            && (e.quantity() == null || e.quantity().signum() == 0)) {
                continue;
            }
            String source = e.sourceId() == null ? "" : e.sourceId();
            String key = e.itemId() + "|" + e.component() + "|" + source;
            RefundDetailRow r = merged.get(key);
            if (r == null) {
                r = new RefundDetailRow();
                r.id = ids.nextId();
                r.orderNo = orderNo;
                r.itemId = e.itemId();
                r.bizType = bizType;
                r.bizNo = bizNo;
                // 退款总额为 0（如零元单取消，变更 iteration-5 #781）售后不建支付退款单，refundNo 为空：记空串（列 NOT NULL）
                r.refundNo = refundNo == null ? "" : refundNo;
                r.component = e.component();
                r.sourceId = source;
                r.bearer = e.bearer();
                r.amount = BigDecimal.ZERO;
                r.quantity = BigDecimal.ZERO;
                r.currency = SiteContext.currencyCode();
                r.createdAt = now;
                merged.put(key, r);
            }
            r.amount = r.amount.add(e.amount() == null ? BigDecimal.ZERO : e.amount());
            r.quantity = r.quantity.add(e.quantity() == null ? BigDecimal.ZERO : e.quantity());
        }
        for (RefundDetailRow r : merged.values()) {
            BigDecimal original = progress.originalOf(orderNo, r.itemId, r.component, r.sourceId);
            BigDecimal refunded = progress.refundedOf(orderNo, r.itemId, r.component, r.sourceId);
            if (exceeds(original, refunded.add(r.amount))) {
                // 参数为单号、行号与组件名（不含个人信息）；可能为空的保持原 %s / %d 的 "null" 渲染
                throw new BizException(
                        TradeError.TRADE_STATUS_INVALID,
                        MessageText.variant(
                                TradeError.TRADE_STATUS_INVALID,
                                "refundExceedsComponent",
                                String.valueOf(orderNo),
                                String.valueOf(r.itemId),
                                String.valueOf(r.component)));
            }
        }
        merged.values().forEach(rows::insert);
        BigDecimal total = progress.refundedTotal(orderNo);
        if (progress.syncRefunded(orderNo, total, now) == 0) {
            throw new BizException(
                    TradeError.TRADE_STATUS_INVALID,
                    MessageText.variant(
                            TradeError.TRADE_STATUS_INVALID, "refundExceedsPayAmount", String.valueOf(orderNo)));
        }
        return true;
    }

    /** 累计已退超过原值：同号时按绝对值比较；原值为 0 而已退非 0、或符号相反都视为超出。 */
    static boolean exceeds(BigDecimal original, BigDecimal cumulative) {
        if (cumulative.signum() == 0) {
            return false;
        }
        if (original.signum() == 0 || original.signum() != cumulative.signum()) {
            return true;
        }
        return cumulative.abs().compareTo(original.abs()) > 0;
    }
}
