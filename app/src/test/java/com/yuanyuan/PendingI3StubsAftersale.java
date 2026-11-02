package com.yuanyuan;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.cs.api.CsCaseInternalApi;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.ComponentBalance;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.AutoCompleteHoldReason;
import com.yuanyuan.trade.api.OrderRefundStatus;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.api.TradeInternalApi;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 迭代 3 切片 3（售后）依赖但尚未实现的接口的测试替身（合并时由协调人删除）：
 *
 * <ul>
 *   <li>{@link TradeInternalApi}（实现属切片 4）：直接读交易表（trade_order、order_item、order_amount_detail、order_refund_detail），
 *       让售后在真实订单上计算可退余额；暂停 / 恢复自动完成只记录调用
 *   <li>{@link CsCaseInternalApi}（实现属切片 5）：返回确定的工单号并记录调用
 * </ul>
 *
 * 履约与营销已有实现类（迭代 3 方法为 default 未实现），由售后自己的集成测试以 @Primary 替身包装；这里不全局替换。
 */
@Configuration(proxyBeanMethods = false)
public class PendingI3StubsAftersale {

    @Bean
    @ConditionalOnMissingBean(TradeInternalApi.class)
    JdbcTradeInternalApi pendingTradeInternalApi(JdbcClient jdbc) {
        return new JdbcTradeInternalApi(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean(CsCaseInternalApi.class)
    RecordingCsCases pendingCsCaseInternalApi() {
        return new RecordingCsCases();
    }

    /** 读交易表的 TradeInternalApi 替身。 */
    public static class JdbcTradeInternalApi implements TradeInternalApi {

        private static final ZoneId LA = ZoneId.of("America/Los_Angeles");
        public final List<String> holds = new CopyOnWriteArrayList<>();
        private final JdbcClient jdbc;

        public JdbcTradeInternalApi(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public boolean pauseAutoComplete(String orderNo, AutoCompleteHoldReason reason, String bizNo) {
            holds.add("pause:" + orderNo + ":" + reason + ":" + bizNo);
            return true;
        }

        @Override
        public void resumeAutoComplete(String orderNo, AutoCompleteHoldReason reason, String bizNo) {
            holds.add("resume:" + orderNo + ":" + reason + ":" + bizNo);
        }

        @Override
        public OrderForAftersaleView getOrderForAftersale(String orderNo, List<Long> itemIds) {
            Map<String, Object> o = order(orderNo);
            List<ItemForAftersale> items = new ArrayList<>();
            for (Map<String, Object> i : jdbc.sql("SELECT * FROM order_item WHERE order_no = ? ORDER BY item_id")
                    .param(orderNo)
                    .query()
                    .listOfRows()) {
                long itemId = ((Number) i.get("item_id")).longValue();
                if (itemIds != null && !itemIds.isEmpty() && !itemIds.contains(itemId)) {
                    continue;
                }
                ItemType type = ItemType.valueOf((String) i.get("item_type"));
                BigDecimal qty = dec(i, "quantity");
                items.add(new ItemForAftersale(
                        itemId,
                        type,
                        i.get("parent_item_id") == null ? null : ((Number) i.get("parent_item_id")).longValue(),
                        ((Number) i.get("offer_id")).longValue(),
                        ((Number) i.get("product_id")).longValue(),
                        (String) i.get("title"),
                        i.get("gift_promotion_id") == null ? null : ((Number) i.get("gift_promotion_id")).longValue(),
                        (String) i.get("gift_line_key"),
                        type == ItemType.GIFT
                                ? Money.usd(dec(i, "regular_price").multiply(qty))
                                : null,
                        new Quantity(qty),
                        new Quantity(dec(i, "refunded_quantity")),
                        Money.usd(dec(i, "pay_amount")),
                        Money.usd(dec(i, "refunded_amount")),
                        Money.usd(dec(i, "tax_amount")),
                        String.valueOf(i.get("after_sale_policy")),
                        instant(o.get("shipped_at")),
                        instant(i.get("signed_at")),
                        Map.of()));
            }
            LocalDate to = o.get("promised_delivery_to") == null
                    ? null
                    : ((java.sql.Date) o.get("promised_delivery_to")).toLocalDate();
            return new OrderForAftersaleView(
                    orderNo,
                    (String) o.get("parent_order_no"),
                    (String) o.get("pay_no"),
                    ((Number) o.get("user_id")).longValue(),
                    ((Number) o.get("seller_id")).longValue(),
                    OrderStatus.valueOf((String) o.get("status")),
                    OrderRefundStatus.valueOf((String) o.get("refund_status")),
                    (String) o.get("fulfillment_type"),
                    (String) o.get("delivery_by"),
                    false,
                    instant(o.get("paid_at")),
                    instant(o.get("shipped_at")),
                    instant(o.get("delivered_at")),
                    instant(o.get("completed_at")),
                    to == null ? null : to.atTime(LocalTime.MAX).atZone(LA).toInstant(),
                    Money.usd(dec(o, "freight_amount")),
                    Money.zero(),
                    Map.of(),
                    items);
        }

        @Override
        public RefundableView getRefundable(String orderNo) {
            Map<String, Object> o = order(orderNo);
            Map<String, BigDecimal> refunded = new LinkedHashMap<>();
            for (Map<String, Object> r : jdbc.sql(
                            "SELECT item_id, component, source_id, SUM(amount) AS amount FROM order_refund_detail"
                                    + " WHERE order_no = ? GROUP BY item_id, component, source_id")
                    .param(orderNo)
                    .query()
                    .listOfRows()) {
                refunded.put(
                        key(((Number) r.get("item_id")).longValue(), (String) r.get("component"), (String)
                                r.get("source_id")),
                        dec(r, "amount"));
            }
            Map<Long, List<ComponentBalance>> lines = new LinkedHashMap<>();
            List<ComponentBalance> freight = new ArrayList<>();
            Money freightPaid = Money.zero();
            Money freightRefunded = Money.zero();
            for (Map<String, Object> d : jdbc.sql(
                            "SELECT item_id, type, source_id, MAX(bearer) AS bearer, SUM(amount) AS amount FROM order_amount_detail"
                                    + " WHERE order_no = ? GROUP BY item_id, type, source_id ORDER BY item_id, type")
                    .param(orderNo)
                    .query()
                    .listOfRows()) {
                long itemId = d.get("item_id") == null ? 0L : ((Number) d.get("item_id")).longValue();
                String src = d.get("source_id") == null ? "" : (String) d.get("source_id");
                String type = (String) d.get("type");
                if ("REGULATORY_FEE".equals(type)) {
                    continue;
                }
                BigDecimal ref = refunded.getOrDefault(key(itemId, type, src), BigDecimal.ZERO);
                ComponentBalance b = new ComponentBalance(
                        AmountComponent.valueOf(type),
                        src,
                        (String) d.get("bearer"),
                        Money.usd(dec(d, "amount")),
                        Money.usd(ref));
                if (itemId == 0L) {
                    freight.add(b);
                    freightPaid = freightPaid.plus(b.original());
                    freightRefunded = freightRefunded.plus(b.refunded());
                } else {
                    lines.computeIfAbsent(itemId, k -> new ArrayList<>()).add(b);
                }
            }
            List<LineBalance> lb = new ArrayList<>();
            for (Map<String, Object> i : jdbc.sql("SELECT * FROM order_item WHERE order_no = ? ORDER BY item_id")
                    .param(orderNo)
                    .query()
                    .listOfRows()) {
                long itemId = ((Number) i.get("item_id")).longValue();
                lb.add(new LineBalance(
                        itemId,
                        ItemType.valueOf((String) i.get("item_type")),
                        i.get("parent_item_id") == null ? null : ((Number) i.get("parent_item_id")).longValue(),
                        new Quantity(dec(i, "quantity")),
                        new Quantity(dec(i, "refunded_quantity")),
                        Money.usd(dec(i, "pay_amount")),
                        Money.usd(dec(i, "refunded_amount")),
                        lines.getOrDefault(itemId, List.of())));
            }
            BigDecimal orderRefunded = jdbc.sql(
                            "SELECT COALESCE(SUM(amount), 0) FROM order_refund_detail WHERE order_no = ?")
                    .param(orderNo)
                    .query(BigDecimal.class)
                    .single();
            return new RefundableView(
                    orderNo,
                    (String) o.get("parent_order_no"),
                    (String) o.get("pay_no"),
                    Money.usd(dec(o, "pay_amount")),
                    Money.usd(orderRefunded),
                    new FreightBalance(freightPaid, freightRefunded, freight),
                    lb);
        }

        private Map<String, Object> order(String orderNo) {
            return jdbc.sql("SELECT * FROM trade_order WHERE order_no = ?").param(orderNo).query().listOfRows().stream()
                    .findFirst()
                    .orElseThrow(() -> new BizException(TradeError.TRADE_ORDER_NOT_FOUND));
        }

        private static String key(long itemId, String component, String source) {
            return itemId + "|" + component + "|" + (source == null ? "" : source);
        }

        private static BigDecimal dec(Map<String, Object> row, String col) {
            Object v = row.get(col);
            return v == null ? BigDecimal.ZERO : (BigDecimal) v;
        }

        private static Instant instant(Object v) {
            if (v == null) {
                return null;
            }
            if (v instanceof Timestamp t) {
                return t.toLocalDateTime().toInstant(ZoneOffset.UTC);
            }
            if (v instanceof java.time.LocalDateTime t) {
                return t.toInstant(ZoneOffset.UTC);
            }
            return null;
        }
    }

    /** 记录调用的客服工单替身。 */
    public static class RecordingCsCases implements CsCaseInternalApi {
        public final List<OpenSystemCaseCommand> opened = new CopyOnWriteArrayList<>();

        @Override
        public String openSystemCase(OpenSystemCaseCommand cmd) {
            opened.add(cmd);
            return "CS" + Math.abs((cmd.sourceType() + cmd.sourceNo()).hashCode());
        }
    }
}
