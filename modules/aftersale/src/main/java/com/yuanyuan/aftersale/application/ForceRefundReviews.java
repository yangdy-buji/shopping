package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAdminApi.ForceRefundReviewView;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.aftersale.domain.ForceRefundReviewStatus;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

/** 强制退款复核记录（表 aftersale_force_refund_review，迭代 4 #123）的读写。 */
@Component
class ForceRefundReviews {

    private final JdbcClient jdbc;
    private final AftersaleSupport s;

    ForceRefundReviews(JdbcClient jdbc, AftersaleSupport s) {
        this.jdbc = jdbc;
        this.s = s;
    }

    /** 新记录。 */
    record NewReview(
            String reviewNo,
            String requestKey,
            String orderNo,
            AftersaleType type,
            List<ItemApply> items,
            String reasonCode,
            String description,
            String caseNo,
            Money amount,
            BigDecimal orderForcedTotal,
            Money threshold,
            ForceRefundReviewStatus status,
            long requestedBy) {}

    /** 库里的一行（含 version）。 */
    record Row(ForceRefundReviewView view, int version) {}

    void insert(NewReview r) {
        LocalDateTime now = s.nowUtc();
        jdbc.sql("""
                        INSERT INTO aftersale_force_refund_review (id, review_no, request_key, order_no, aftersale_type, items,
                          reason_code, description, case_no, amount, order_forced_total, threshold, currency, status,
                          requested_by, requested_at, version, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                        """)
                .params(
                        s.id(),
                        r.reviewNo(),
                        r.requestKey(),
                        r.orderNo(),
                        r.type().name(),
                        AftersaleSupport.json(
                                r.items().stream().map(ForceRefundReviews::item).toList()),
                        r.reasonCode(),
                        AftersaleStore.truncate(r.description(), 1000),
                        r.caseNo(),
                        r.amount().amount(),
                        r.orderForcedTotal(),
                        r.threshold().amount(),
                        r.amount().currency().getCurrencyCode(),
                        r.status().name(),
                        r.requestedBy(),
                        now,
                        now,
                        now)
                .update();
    }

    /** 该订单已执行与待复核的强制退款累计。 */
    BigDecimal orderForcedTotal(String orderNo) {
        // 驳回的不计；调用方已按订单加锁，读到的累计与本次登记原子
        BigDecimal v = jdbc.sql("""
                        SELECT COALESCE(SUM(amount), 0) FROM aftersale_force_refund_review
                        WHERE order_no = ? AND status IN ('PENDING', 'APPROVED', 'AUTO_APPROVED')
                        """).param(orderNo).query(BigDecimal.class).single();
        return v == null ? BigDecimal.ZERO : v;
    }

    Optional<Row> byKey(String requestKey) {
        return jdbc.sql("SELECT * FROM aftersale_force_refund_review WHERE request_key = ?")
                .param(requestKey)
                .query(ForceRefundReviews::map)
                .optional();
    }

    Optional<Row> byNo(String reviewNo) {
        return jdbc.sql("SELECT * FROM aftersale_force_refund_review WHERE review_no = ?")
                .param(reviewNo)
                .query(ForceRefundReviews::map)
                .optional();
    }

    List<ForceRefundReviewView> list(ForceRefundReviewStatus status) {
        return jdbc.sql("""
                        SELECT * FROM aftersale_force_refund_review WHERE status = ?
                        ORDER BY requested_at DESC, id DESC LIMIT 200
                        """).param(status.name()).query(ForceRefundReviews::map).list().stream()
                .map(Row::view)
                .toList();
    }

    /** 复核结论：只从 PENDING 按版本迁移，影响 0 行即并发冲突。 */
    int review(String reviewNo, int version, ForceRefundReviewStatus status, long reviewerId, String remark) {
        LocalDateTime now = s.nowUtc();
        return jdbc.sql("""
                        UPDATE aftersale_force_refund_review SET status = ?, reviewed_by = ?, reviewed_at = ?,
                          review_remark = ?, version = version + 1, updated_at = ?
                        WHERE review_no = ? AND status = 'PENDING' AND version = ?
                        """)
                .params(status.name(), reviewerId, now, AftersaleStore.truncate(remark, 255), now, reviewNo, version)
                .update();
    }

    void bindAftersale(String reviewNo, String aftersaleNo) {
        jdbc.sql("""
                        UPDATE aftersale_force_refund_review SET aftersale_no = ?, version = version + 1, updated_at = ?
                        WHERE review_no = ?
                        """).params(aftersaleNo, s.nowUtc(), reviewNo).update();
    }

    private static Map<String, String> item(ItemApply i) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("itemId", String.valueOf(i.itemId()));
        m.put("quantity", i.quantity() == null ? null : i.quantity().value().toPlainString());
        m.put("amount", i.amount() == null ? null : i.amount().amount().toPlainString());
        return m;
    }

    static List<ItemApply> items(String json) {
        List<Map<String, String>> raw =
                AftersaleSupport.readJson(json, new TypeReference<List<Map<String, String>>>() {});
        List<ItemApply> out = new ArrayList<>();
        for (Map<String, String> m : raw == null ? List.<Map<String, String>>of() : raw) {
            out.add(new ItemApply(
                    Long.parseLong(m.get("itemId")),
                    m.get("quantity") == null ? null : new Quantity(new BigDecimal(m.get("quantity"))),
                    m.get("amount") == null ? null : Money.of(m.get("amount"), SiteContext.currency())));
        }
        return out;
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        long reviewedBy = rs.getLong("reviewed_by");
        Long reviewer = rs.wasNull() ? null : reviewedBy;
        return new Row(
                new ForceRefundReviewView(
                        rs.getString("review_no"),
                        rs.getString("order_no"),
                        AftersaleType.valueOf(rs.getString("aftersale_type")),
                        items(rs.getString("items")),
                        rs.getString("reason_code"),
                        rs.getString("description"),
                        rs.getString("case_no"),
                        Money.of(rs.getBigDecimal("amount"), SiteContext.currency()),
                        Money.of(rs.getBigDecimal("order_forced_total"), SiteContext.currency()),
                        Money.of(rs.getBigDecimal("threshold"), SiteContext.currency()),
                        rs.getString("status"),
                        rs.getLong("requested_by"),
                        AftersaleSupport.instant(rs.getObject("requested_at", LocalDateTime.class)),
                        reviewer,
                        AftersaleSupport.instant(rs.getObject("reviewed_at", LocalDateTime.class)),
                        rs.getString("review_remark"),
                        rs.getString("aftersale_no")),
                rs.getInt("version"));
    }
}
