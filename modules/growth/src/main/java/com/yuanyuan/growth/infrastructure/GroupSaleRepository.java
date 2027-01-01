package com.yuanyuan.growth.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 群选（cn-#168）的表读写：grw_group_sale、_channel、_order、_order_line。时间一律 UTC。 */
@Repository
public class GroupSaleRepository {

    private final JdbcClient jdbc;

    public GroupSaleRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record SaleRow(
            long id,
            String title,
            String messageText,
            String productIdsJson,
            String cardImageUrl,
            String cardSnapshot,
            LocalDateTime endsAt,
            String status,
            LocalDateTime publishedAt,
            int version,
            String deliveryModes) {}

    public record ChannelRow(long id, long saleId, String code, String name, long openCount) {}

    /** 一组已付款订单的合计；saleId 与 channelId 为分组键。 */
    public record StatRow(long saleId, long channelId, long orders, BigDecimal sales) {}

    public record RecordRow(String parentOrderNo, LocalDateTime paidAt) {}

    public record LineRow(String parentOrderNo, String title, BigDecimal quantity) {}

    private static final String SALE_COLS =
            "id, title, message_text, CAST(product_ids AS CHAR) AS product_ids_json, card_image_url, card_snapshot,"
                    + " ends_at, status, published_at, version, delivery_modes";

    private static final String CHANNEL_COLS = "id, sale_id, code, name, open_count";

    public void insertSale(SaleRow r, long createdBy, LocalDateTime now) {
        jdbc.sql("INSERT INTO grw_group_sale (id, title, message_text, product_ids, card_image_url, card_snapshot,"
                        + " ends_at, status, created_by, version, created_at, updated_at, delivery_modes)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?)")
                .params(
                        r.id(),
                        r.title(),
                        r.messageText(),
                        r.productIdsJson(),
                        r.cardImageUrl(),
                        r.cardSnapshot(),
                        r.endsAt(),
                        r.status(),
                        createdBy,
                        now,
                        now,
                        r.deliveryModes())
                .update();
    }

    /** 已结束的不更新。 */
    public int updateSale(SaleRow r, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_group_sale SET title = ?, message_text = ?, product_ids = ?, card_image_url = ?,"
                        + " card_snapshot = ?, ends_at = ?, delivery_modes = ?, version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND version = ? AND status <> 'ENDED'")
                .params(
                        r.title(),
                        r.messageText(),
                        r.productIdsJson(),
                        r.cardImageUrl(),
                        r.cardSnapshot(),
                        r.endsAt(),
                        r.deliveryModes(),
                        now,
                        r.id(),
                        r.version())
                .update();
    }

    public int publish(long id, int version, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_group_sale SET status = 'PUBLISHED', published_at = ?, version = version + 1,"
                        + " updated_at = ? WHERE id = ? AND version = ? AND status = 'DRAFT'")
                .params(now, now, id, version)
                .update();
    }

    public int end(long id, int version, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_group_sale SET status = 'ENDED', version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND version = ? AND status = 'PUBLISHED'")
                .params(now, id, version)
                .update();
    }

    public Optional<SaleRow> findSale(long id) {
        return jdbc.sql("SELECT " + SALE_COLS + " FROM grw_group_sale WHERE id = ?")
                .param(id)
                .query(SaleRow.class)
                .optional();
    }

    public List<SaleRow> listSales(int limit) {
        return jdbc.sql("SELECT " + SALE_COLS + " FROM grw_group_sale ORDER BY id DESC LIMIT ?")
                .param(limit)
                .query(SaleRow.class)
                .list();
    }

    /** 同名的群里其他还能下单的群选，最近发布的在前。 */
    public List<SaleRow> otherOpenSales(String groupName, long exceptSaleId, LocalDateTime now, int limit) {
        return jdbc.sql("SELECT " + SALE_COLS + " FROM grw_group_sale WHERE status = 'PUBLISHED' AND ends_at > ?"
                        + " AND id <> ? AND id IN (SELECT sale_id FROM grw_group_sale_channel WHERE name = ?)"
                        + " ORDER BY published_at DESC, id DESC LIMIT ?")
                .params(now, exceptSaleId, groupName, limit)
                .query(SaleRow.class)
                .list();
    }

    // ---------------------------------------------------------------- 群

    public void insertChannel(ChannelRow r, LocalDateTime now) {
        jdbc.sql("INSERT INTO grw_group_sale_channel (id, sale_id, code, name, open_count, created_at)"
                        + " VALUES (?, ?, ?, ?, 0, ?)")
                .params(r.id(), r.saleId(), r.code(), r.name(), now)
                .update();
    }

    public Optional<ChannelRow> findChannel(String code) {
        return jdbc.sql("SELECT " + CHANNEL_COLS + " FROM grw_group_sale_channel WHERE code = ?")
                .param(code)
                .query(ChannelRow.class)
                .optional();
    }

    public List<ChannelRow> channelsOf(Collection<Long> saleIds) {
        if (saleIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + CHANNEL_COLS + " FROM grw_group_sale_channel WHERE sale_id IN (:ids) ORDER BY id")
                .param("ids", saleIds)
                .query(ChannelRow.class)
                .list();
    }

    /** 只计已发布过的。 */
    public int addOpen(String code) {
        return jdbc.sql("UPDATE grw_group_sale_channel c JOIN grw_group_sale s ON s.id = c.sale_id"
                        + " SET c.open_count = c.open_count + 1 WHERE c.code = ? AND s.status <> 'DRAFT'")
                .param(code)
                .update();
    }

    // ---------------------------------------------------------------- 订单

    /** 同一子单只记第一次。 */
    public int insertOrder(String orderNo, String parentOrderNo, long saleId, long channelId, LocalDateTime now) {
        return jdbc.sql("INSERT IGNORE INTO grw_group_sale_order (order_no, parent_order_no, sale_id, channel_id,"
                        + " created_at) VALUES (?, ?, ?, ?, ?)")
                .params(orderNo, parentOrderNo, saleId, channelId, now)
                .update();
    }

    /** 子单是否已付款；不是从群选下的为空。 */
    public Optional<Boolean> orderPaid(String orderNo) {
        return jdbc.sql("SELECT paid_at IS NOT NULL FROM grw_group_sale_order WHERE order_no = ?")
                .param(orderNo)
                .query(Boolean.class)
                .optional();
    }

    public int markPaid(String orderNo, BigDecimal payAmount, String currency, LocalDateTime paidAt) {
        return jdbc.sql("UPDATE grw_group_sale_order SET pay_amount = ?, currency = ?, paid_at = ?"
                        + " WHERE order_no = ? AND paid_at IS NULL")
                .params(payAmount, currency, paidAt, orderNo)
                .update();
    }

    public void insertLine(long itemId, String orderNo, String title, BigDecimal quantity) {
        jdbc.sql("INSERT IGNORE INTO grw_group_sale_order_line (item_id, order_no, title, quantity)"
                        + " VALUES (?, ?, ?, ?)")
                .params(itemId, orderNo, title, quantity)
                .update();
    }

    public void addRefund(String orderNo, BigDecimal amount) {
        jdbc.sql("UPDATE grw_group_sale_order SET refunded_amount = refunded_amount + ? WHERE order_no = ?")
                .params(amount, orderNo)
                .update();
    }

    public void addRefundedQuantity(long itemId, BigDecimal quantity) {
        jdbc.sql("UPDATE grw_group_sale_order_line SET refunded_quantity = LEAST(quantity, refunded_quantity + ?)"
                        + " WHERE item_id = ?")
                .params(quantity, itemId)
                .update();
    }

    /** 已付款且没全额退款的订单，按群合计；零元单也算一单。 */
    public List<StatRow> stats(Collection<Long> saleIds) {
        if (saleIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT sale_id, channel_id, COUNT(DISTINCT parent_order_no) AS orders,"
                        + " SUM(pay_amount - refunded_amount) AS sales FROM grw_group_sale_order"
                        + " WHERE sale_id IN (:ids) AND paid_at IS NOT NULL"
                        + " AND (refunded_amount < pay_amount OR pay_amount = 0) GROUP BY sale_id, channel_id")
                .param("ids", saleIds)
                .query(StatRow.class)
                .list();
    }

    private static final String LIVE_RECORDS = " FROM grw_group_sale_order o JOIN grw_group_sale_order_line l"
            + " ON l.order_no = o.order_no WHERE o.channel_id = ? AND o.paid_at IS NOT NULL"
            + " AND l.quantity > l.refunded_quantity";

    public long countRecords(long channelId) {
        return jdbc.sql("SELECT COUNT(DISTINCT o.parent_order_no)" + LIVE_RECORDS)
                .param(channelId)
                .query(Long.class)
                .single();
    }

    public List<RecordRow> records(long channelId, int limit) {
        return jdbc.sql("SELECT o.parent_order_no, MIN(o.paid_at) AS paid_at" + LIVE_RECORDS
                        + " GROUP BY o.parent_order_no ORDER BY MIN(o.paid_at) DESC, o.parent_order_no DESC LIMIT ?")
                .params(channelId, limit)
                .query(RecordRow.class)
                .list();
    }

    public List<LineRow> recordLines(Collection<String> parentOrderNos) {
        if (parentOrderNos.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT o.parent_order_no, l.title, l.quantity - l.refunded_quantity AS quantity"
                        + " FROM grw_group_sale_order o JOIN grw_group_sale_order_line l ON l.order_no = o.order_no"
                        + " WHERE o.parent_order_no IN (:nos) AND o.paid_at IS NOT NULL"
                        + " AND l.quantity > l.refunded_quantity ORDER BY l.item_id")
                .param("nos", parentOrderNos)
                .query(LineRow.class)
                .list();
    }
}
