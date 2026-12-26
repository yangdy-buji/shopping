package com.yuanyuan.user.application;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.aftersale.AftersaleCreated;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.AftersaleStatusChanged;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.user.api.RiskApi.RefundRiskView;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 退款风险分与滥用名单（用户“风控”：refund_risk；迭代 2 #74 推到迭代 3，随售后实现，变更 iteration-3 #85）。
 *
 * <p>计数流水 refund_risk_event 来自事件：OrderPaid（实付，算退款率的分母）、AftersaleCreated（原因 NOT_RECEIVED 记一次 INR）、
 * AftersaleRefunded（退款金额）、AftersaleStatusChanged（inspectResult = MISMATCH 记验收非原物）。读时按 sys_config 阈值判定：
 * 90 天内 INR ≥ 2 次，或 365 天退款率 ≥ 50% 且退款金额 ≥ $200，或验收非原物 ≥ 1 次 → 列入名单（HIGH）；有 INR 或退款率 ≥ 30% → MEDIUM；否则 LOW。
 *
 * <p>退款率口径（迭代 3 #143 → 迭代 4 #122，参考亚马逊“发货前取消不计入退货 / 退款率”）：只统计发货后的退款（退货退款、仅退款、未收到货）；
 * 发货前取消（冷静期一键取消、申请取消、早期欺诈预警系统取消、FTC 超期取消，均为售后类型 REFUND_ONLY_UNSHIPPED，
 * 事件 shippedBeforeRefund = false）记为 CANCEL：不进分子，并从分母（实付）中扣除——否则“大额下单再取消”可以稀释退款率。
 * 客服解除（manual_status = CLEARED）只豁免解除时刻之前的记录。一期收尾 A7 起按合并身份统计：本账号与 365 天内共享地址 / 设备 / 支付方式身份（risk_identity_link）的其他账号（最多 20 个）合并计数（变更 iteration-4 #323）。
 */
@Component
class RefundRiskService {

    private final JdbcClient jdbc;
    private final ConsumedEventGuard guard;
    private final IdGenerator ids;
    private final SysConfig config;
    private final Clock clock;

    RefundRiskService(JdbcClient jdbc, ConsumedEventGuard guard, IdGenerator ids, SysConfig config, Clock clock) {
        this.jdbc = jdbc;
        this.guard = guard;
        this.ids = ids;
        this.config = config;
        this.clock = clock;
    }

    /** 合并身份最多纳入的账号数（同一身份关联超过此数视为共享身份，如转运地址，只取最近的）。 */
    static final int MAX_LINKED_ACCOUNTS = 20;

    RefundRiskView view(long buyerId) {
        Instant now = clock.instant();
        Map<String, Object> manual = jdbc
                .sql("SELECT manual_status, manual_at FROM refund_risk WHERE user_id = ?")
                .param(buyerId)
                .query()
                .listOfRows()
                .stream()
                .findFirst()
                .orElse(Map.of());
        String status = manual.get("manual_status") == null
                ? "NONE"
                : manual.get("manual_status").toString();
        LocalDateTime since = "CLEARED".equals(status) && manual.get("manual_at") != null
                ? toLdt(manual.get("manual_at"))
                : LocalDateTime.of(1970, 1, 1, 0, 0);
        LocalDateTime d90 = max(utc(now.minus(Duration.ofDays(90))), since);
        LocalDateTime d365 = max(utc(now.minus(Duration.ofDays(365))), since);
        // 按合并身份统计（账号 + 共享地址 / 设备 / 支付方式的其他账号；变更 iteration-4 #323）
        List<Long> ids = linkedAccounts(buyerId, utc(now.minus(Duration.ofDays(365))));
        int inr = count(ids, "INR", d90);
        int mismatch = count(ids, "MISMATCH", since);
        BigDecimal refunded = sum(ids, "REFUND", d365);
        // 分母 = 实付 − 发货前取消的退款（取消的订单从未发货，不算“成交”）
        BigDecimal paid = sum(ids, "PAID", d365).subtract(sum(ids, "CANCEL", d365));
        BigDecimal rate = paid.signum() <= 0 ? BigDecimal.ZERO : refunded.divide(paid, 4, RoundingMode.HALF_UP);
        boolean listed = "LISTED".equals(status)
                || inr >= config.getInt("risk.refund.inr-90d", 2)
                || mismatch >= config.getInt("risk.refund.mismatch", 1)
                || (rate.compareTo(decimal("risk.refund.rate", "0.5")) >= 0
                        && refunded.compareTo(decimal("risk.refund.amount-min", "200")) >= 0);
        String level = listed
                ? "HIGH"
                : inr > 0 || rate.compareTo(decimal("risk.refund.medium-rate", "0.3")) >= 0 ? "MEDIUM" : "LOW";
        return new RefundRiskView(buyerId, level, listed, inr, rate);
    }

    /** 本账号 + 365 天内与本账号共享任一身份（地址 / 设备 / 支付方式）的其他账号，最多 {@link #MAX_LINKED_ACCOUNTS} 个。 */
    List<Long> linkedAccounts(long buyerId, LocalDateTime since) {
        List<Long> linked = jdbc.sql("""
                        SELECT l2.user_id FROM risk_identity_link l1
                          JOIN risk_identity_link l2 ON l2.identity_type = l1.identity_type AND l2.identity_hash = l1.identity_hash
                         WHERE l1.user_id = ? AND l2.user_id <> ? AND l2.last_seen_at >= ?
                         GROUP BY l2.user_id ORDER BY MAX(l2.last_seen_at) DESC LIMIT ?""")
                .params(buyerId, buyerId, since, MAX_LINKED_ACCOUNTS)
                .query(Long.class)
                .list();
        List<Long> out = new java.util.ArrayList<>(linked.size() + 1);
        out.add(buyerId);
        out.addAll(linked);
        return out;
    }

    /** 客服解除或手工列入（审计由调用方记）。 */
    void setManual(long buyerId, String status, Long operatorId, String reason) {
        LocalDateTime now = utc(clock.instant());
        jdbc.sql("""
                        INSERT INTO refund_risk (user_id, manual_status, manual_reason, manual_by, manual_at, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE manual_status = VALUES(manual_status),
                        manual_reason = VALUES(manual_reason), manual_by = VALUES(manual_by), manual_at = VALUES(manual_at),
                        updated_at = VALUES(updated_at)""").params(buyerId, status, reason, operatorId, now, now, now).update();
    }

    @ApplicationModuleListener
    void on(OrderPaid e) {
        // 测试单反复下单退款是正常操作，付款与退款都不计入退款滥用
        if (!e.testOrder() && guard.firstTime(e.eventId(), "user.refundRisk.paid")) {
            record(e.userId(), "PAID", e.bizNo(), e.payAmount().amount(), e.occurredAt());
        }
    }

    @ApplicationModuleListener
    void on(AftersaleCreated e) {
        if ("NOT_RECEIVED".equals(e.reasonCode()) && guard.firstTime(e.eventId(), "user.refundRisk.inr")) {
            record(e.userId(), "INR", e.aftersaleNo(), BigDecimal.ZERO, e.occurredAt());
        }
    }

    @ApplicationModuleListener
    void on(AftersaleRefunded e) {
        if (!e.testOrder() && guard.firstTime(e.eventId(), "user.refundRisk.refund")) {
            // shippedBeforeRefund 由售后按类型给出（REFUND_ONLY_UNSHIPPED = false）：发货前取消不计退款率（#122）
            record(e.userId(), kind(e), e.aftersaleNo(), e.refundTotal().amount(), e.occurredAt());
        }
    }

    @ApplicationModuleListener
    void on(AftersaleStatusChanged e) {
        if ("MISMATCH".equals(e.inspectResult()) && guard.firstTime(e.eventId(), "user.refundRisk.mismatch")) {
            record(e.userId(), "MISMATCH", e.aftersaleNo(), BigDecimal.ZERO, e.occurredAt());
        }
    }

    /** 发货前取消记 CANCEL（不计退款率，并从分母扣除），发货后退款记 REFUND。 */
    static String kind(AftersaleRefunded e) {
        return e.shippedBeforeRefund() ? "REFUND" : "CANCEL";
    }

    private void record(long userId, String kind, String bizNo, BigDecimal amount, Instant at) {
        jdbc.sql("""
            INSERT IGNORE INTO refund_risk_event (id, user_id, kind, biz_no, amount, currency, occurred_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)""")
                .params(
                        ids.nextId(),
                        userId,
                        kind,
                        bizNo,
                        amount,
                        SiteContext.currencyCode(),
                        utc(at == null ? clock.instant() : at))
                .update();
    }

    private int count(List<Long> userIds, String kind, LocalDateTime since) {
        return jdbc.sql("SELECT COUNT(*) FROM refund_risk_event WHERE user_id IN (:ids) AND kind = :kind"
                        + " AND occurred_at >= :since")
                .param("ids", userIds)
                .param("kind", kind)
                .param("since", since)
                .query(Integer.class)
                .single();
    }

    private BigDecimal sum(List<Long> userIds, String kind, LocalDateTime since) {
        BigDecimal v = jdbc.sql("SELECT COALESCE(SUM(amount), 0) FROM refund_risk_event WHERE user_id IN (:ids)"
                        + " AND kind = :kind AND occurred_at >= :since")
                .param("ids", userIds)
                .param("kind", kind)
                .param("since", since)
                .query(BigDecimal.class)
                .single();
        return v == null ? BigDecimal.ZERO : v;
    }

    private BigDecimal decimal(String key, String def) {
        return new BigDecimal(config.getString(key, def).trim());
    }

    private static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static LocalDateTime max(LocalDateTime a, LocalDateTime b) {
        return a.isAfter(b) ? a : b;
    }

    private static LocalDateTime toLdt(Object v) {
        if (v instanceof LocalDateTime t) {
            return t;
        }
        if (v instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        return LocalDateTime.parse(v.toString().replace(' ', 'T'));
    }
}
