package com.yuanyuan.product.infrastructure.review;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 评价资格与邀评（review_eligibility，历史表 review_invite_optout 只剩隐私删除）。从 {@link ReviewStore} 拆出（iteration-5 #885）。 */
@Repository
public class ReviewEligibilityStore {

    private final JdbcClient jdbc;

    public ReviewEligibilityStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 行

    public record EligibilityRow(
            long itemId,
            String orderNo,
            long userId,
            long sellerId,
            long productId,
            long familyId,
            long offerId,
            String offerSnapshot,
            String sourceEvent,
            String incentiveSource,
            LocalDateTime eligibleFrom,
            LocalDateTime expiresAt,
            String status,
            LocalDateTime invitedAt) {}

    private static final String ELIG_COLS = """
            item_id, order_no, user_id, seller_id, product_id, family_id, offer_id, CAST(offer_snapshot AS CHAR) AS offer_snapshot,
            source_event, incentive_source, eligible_from, expires_at, status, invited_at""";

    // ---------------------------------------------------------------- 资格

    /** 撤销首次核销后收回资格：只删未评价的（变更 iteration-5 #325）。 */
    public int deleteOpenEligibility(long itemId, String sourceEvent) {
        return jdbc.sql(
                        "DELETE FROM review_eligibility WHERE item_id = :id AND status = 'OPEN' AND source_event = :src")
                .param("id", itemId)
                .param("src", sourceEvent)
                .update();
    }

    /** 已存在（同一订单行）返回 false。 */
    public boolean insertEligibility(EligibilityRow e, LocalDateTime now) {
        try {
            return jdbc.sql("""
                            INSERT INTO review_eligibility (item_id, order_no, user_id, seller_id, product_id, family_id, offer_id,
                              offer_snapshot, source_event, incentive_source, eligible_from, expires_at, status, created_at, updated_at)
                            VALUES (:item, :order, :user, :seller, :product, :family, :offer, :snap, :src, :inc, :from, :exp, 'OPEN',
                              :now, :now)""")
                            .param("item", e.itemId())
                            .param("order", e.orderNo())
                            .param("user", e.userId())
                            .param("seller", e.sellerId())
                            .param("product", e.productId())
                            .param("family", e.familyId())
                            .param("offer", e.offerId())
                            .param("snap", e.offerSnapshot())
                            .param("src", e.sourceEvent())
                            .param("inc", e.incentiveSource())
                            .param("from", e.eligibleFrom())
                            .param("exp", e.expiresAt())
                            .param("now", now)
                            .update()
                    > 0;
        } catch (DuplicateKeyException dup) {
            return false;
        }
    }

    public Optional<EligibilityRow> eligibility(long itemId, boolean forUpdate) {
        return jdbc.sql("SELECT " + ELIG_COLS + " FROM review_eligibility WHERE item_id = :id"
                        + (forUpdate ? " FOR UPDATE" : ""))
                .param("id", itemId)
                .query(EligibilityRow.class)
                .optional();
    }

    public List<EligibilityRow> eligibilitiesOf(long userId, LocalDateTime now) {
        return jdbc.sql("SELECT " + ELIG_COLS
                        + " FROM review_eligibility WHERE user_id = :u AND status <> 'EXPIRED' AND expires_at > :now"
                        + " ORDER BY eligible_from DESC LIMIT 200")
                .param("u", userId)
                .param("now", now)
                .query(EligibilityRow.class)
                .list();
    }

    public void setEligibilityStatus(long itemId, String status, LocalDateTime now) {
        jdbc.sql(
                        "UPDATE review_eligibility SET status = :s, updated_at = :now WHERE item_id = :id AND status <> 'EXPIRED'")
                .param("s", status)
                .param("now", now)
                .param("id", itemId)
                .update();
    }

    public int expireEligibilities(LocalDateTime now, int limit) {
        return jdbc.sql("""
                        UPDATE review_eligibility SET status = 'EXPIRED', updated_at = :now
                         WHERE status IN ('OPEN', 'REVIEWED') AND expires_at <= :now LIMIT :lim""").param("now", now).param("lim", limit).update();
    }

    /** 留存清理：过期满 30 天的资格行、处理完满 2 年的举报（data_inventory 口径）。返回删除行数。 */
    public int purgeExpired(LocalDateTime now, int limit) {
        int n = jdbc.sql("DELETE FROM review_eligibility WHERE status = 'EXPIRED' AND expires_at < :cut LIMIT :lim")
                .param("cut", now.minusDays(30))
                .param("lim", limit)
                .update();
        n += jdbc.sql("DELETE FROM review_report WHERE status <> 'OPEN' AND updated_at < :cut LIMIT :lim")
                .param("cut", now.minusYears(2))
                .param("lim", limit)
                .update();
        return n;
    }

    /** 邀评候选：可评价、未邀请、已到邀请时点、未过期（按子单）。 */
    public List<String> inviteDueOrders(LocalDateTime dueBefore, LocalDateTime now, int limit) {
        return jdbc.sql("""
                        SELECT DISTINCT order_no FROM review_eligibility
                         WHERE status = 'OPEN' AND invited_at IS NULL AND eligible_from <= :due AND expires_at > :now
                         LIMIT :lim""")
                .param("due", dueBefore)
                .param("now", now)
                .param("lim", limit)
                .query(String.class)
                .list();
    }

    public List<EligibilityRow> eligibilitiesOfOrder(String orderNo) {
        return jdbc.sql("SELECT " + ELIG_COLS + " FROM review_eligibility WHERE order_no = :o ORDER BY item_id")
                .param("o", orderNo)
                .query(EligibilityRow.class)
                .list();
    }

    /** 整单写 invited_at（只写尚未邀请的行，返回影响行数；为 0 表示并发的另一实例已处理）。 */
    public int markInvited(String orderNo, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE review_eligibility SET invited_at = :now, updated_at = :now WHERE order_no = :o AND invited_at IS NULL")
                .param("now", now)
                .param("o", orderNo)
                .update();
    }

    // ---------------------------------------------------------------- 隐私

    /** 历史行的隐私删除（退出状态已迁入通知模块，本表不再写入，变更 iteration-5 #157）。 */
    public int deleteOptOut(long userId) {
        return jdbc.sql("DELETE FROM review_invite_optout WHERE user_id = :u")
                .param("u", userId)
                .update();
    }

    public int deleteEligibilities(long userId) {
        return jdbc.sql("DELETE FROM review_eligibility WHERE user_id = :u")
                .param("u", userId)
                .update();
    }
}
