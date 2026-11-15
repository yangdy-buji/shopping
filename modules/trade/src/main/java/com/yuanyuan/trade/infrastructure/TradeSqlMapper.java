package com.yuanyuan.trade.infrastructure;

import com.yuanyuan.trade.api.CountDimension;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 交易的条件更新与聚合查询。状态迁移一律 WHERE 当前状态（+ version），影响 0 行即冲突（专题“交易状态机与钱货一致性”§5）。
 * 先建行用 INSERT … ON DUPLICATE KEY，避免对不存在的行 SELECT … FOR UPDATE 的间隙锁死锁。
 */
@Mapper
public interface TradeSqlMapper {

    // ---------------------------------------------------------------- 购物车版本

    @Insert("""
            INSERT INTO cart_meta (user_id, version, updated_at) VALUES (#{userId}, 1, #{now})
            ON DUPLICATE KEY UPDATE version = version + 1, updated_at = #{now}
            """)
    int bumpCartVersion(@Param("userId") long userId, @Param("now") LocalDateTime now);

    @Select("SELECT version FROM cart_meta WHERE user_id = #{userId}")
    Long cartVersion(@Param("userId") long userId);

    /** 建 cart_meta 行（已存在则不动）；在写购物车的事务之外自动提交执行（iteration-4 #284）。 */
    @Insert("INSERT IGNORE INTO cart_meta (user_id, version, updated_at) VALUES (#{userId}, 0, #{now})")
    int ensureCartMeta(@Param("userId") long userId, @Param("now") LocalDateTime now);

    /** 按读到的版本递增：影响 0 行表示购物车已被并发修改（iteration-4 #284）。 */
    @Update(
            "UPDATE cart_meta SET version = version + 1, updated_at = #{now} WHERE user_id = #{userId} AND version = #{expected}")
    int casCartVersion(@Param("userId") long userId, @Param("expected") long expected, @Param("now") LocalDateTime now);

    /** 弃购邮件候选：最近更新时间在 [from, to) 的买家，按 user_id 分页（空购物车也可能出现，由发送前复核排除）。 */
    @Select("""
            SELECT user_id, updated_at FROM cart_meta
             WHERE updated_at >= #{from} AND updated_at < #{to} AND user_id > #{after}
             ORDER BY user_id LIMIT #{limit}""")
    List<CartMetaTimeRow> cartsUpdatedBetween(
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("after") long afterUserId,
            @Param("limit") int limit);

    @Select("SELECT updated_at FROM cart_meta WHERE user_id = #{userId}")
    LocalDateTime cartUpdatedAt(@Param("userId") long userId);

    @Select("SELECT COUNT(*) FROM parent_order WHERE user_id = #{userId} AND created_at >= #{since}")
    int countParentOrdersSince(@Param("userId") long userId, @Param("since") LocalDateTime since);

    /** 零元单计数（每账号每业务日上限，变更 iteration-5 #781）：应付为 0、未在待支付时关闭的父单；走 idx_user_created。 */
    @Select("SELECT COUNT(*) FROM parent_order WHERE user_id = #{userId} AND created_at >= #{since}"
            + " AND total_pay_amount = 0 AND pay_status <> 'CLOSED'")
    int countZeroPayOrdersSince(@Param("userId") long userId, @Param("since") LocalDateTime since);

    @Select("SELECT ext_attrs FROM cart_meta WHERE user_id = #{userId}")
    String cartExtAttrs(@Param("userId") long userId);

    @Select("SELECT seller_attrs FROM cart_meta WHERE user_id = #{userId}")
    String cartSellerAttrs(@Param("userId") long userId);

    @Update(
            "UPDATE cart_meta SET ext_attrs = #{ext}, seller_attrs = #{seller}, updated_at = #{now} WHERE user_id = #{userId}")
    int updateCartAttrs(
            @Param("userId") long userId,
            @Param("ext") String ext,
            @Param("seller") String seller,
            @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 父单与子单状态

    @Update("""
            UPDATE parent_order SET pay_status = 'PAID', pay_no = #{payNo}, payment_brief = #{brief}, paid_at = #{paidAt},
            version = version + 1, updated_at = #{now} WHERE parent_order_no = #{no} AND pay_status = 'UNPAID'
            """)
    int markParentPaid(
            @Param("no") String parentOrderNo,
            @Param("payNo") String payNo,
            @Param("brief") String brief,
            @Param("paidAt") LocalDateTime paidAt,
            @Param("now") LocalDateTime now);

    @Update("""
            UPDATE parent_order SET pay_status = 'CLOSED', version = version + 1, updated_at = #{now}
            WHERE parent_order_no = #{no} AND pay_status = 'UNPAID'
            """)
    int markParentClosed(@Param("no") String parentOrderNo, @Param("now") LocalDateTime now);

    @Update("""
            UPDATE parent_order SET close_retry_at = #{retryAt}, close_retry_count = close_retry_count + 1,
            version = version + 1, updated_at = #{now} WHERE parent_order_no = #{no} AND pay_status = 'UNPAID'
            """)
    int postponeClose(
            @Param("no") String parentOrderNo,
            @Param("retryAt") LocalDateTime retryAt,
            @Param("now") LocalDateTime now);

    @Update(
            "UPDATE parent_order SET pay_no = #{payNo}, updated_at = #{now} WHERE parent_order_no = #{no} AND pay_no IS NULL")
    int setPayNo(@Param("no") String parentOrderNo, @Param("payNo") String payNo, @Param("now") LocalDateTime now);

    @Update("UPDATE parent_order SET risk_identity = #{identity}, updated_at = #{now} WHERE parent_order_no = #{no}")
    int setRiskIdentity(
            @Param("no") String parentOrderNo, @Param("identity") String identity, @Param("now") LocalDateTime now);

    /** 超时关单扫描：pay_deadline 已到（含宽限）且顺延时间已到的待付款父单，按截止时间升序。 */
    @Select("""
            SELECT parent_order_no FROM parent_order WHERE pay_status = 'UNPAID' AND biz_type = 'NORMAL'
            AND pay_deadline <= #{dueBefore} AND (close_retry_at IS NULL OR close_retry_at <= #{now})
            ORDER BY pay_deadline LIMIT #{limit}
            """)
    List<String> dueUnpaid(
            @Param("dueBefore") LocalDateTime dueBefore, @Param("now") LocalDateTime now, @Param("limit") int limit);

    @Update("""
            UPDATE trade_order SET status = 'WAIT_SHIP', stage = 'WAIT_SHIP', stage_entered_at = #{now}, pay_no = #{payNo},
            paid_at = #{paidAt}, version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND status = 'WAIT_PAY' AND version = #{version}
            """)
    int markOrderPaid(
            @Param("no") String orderNo,
            @Param("version") int version,
            @Param("payNo") String payNo,
            @Param("paidAt") LocalDateTime paidAt,
            @Param("now") LocalDateTime now);

    @Update("""
            UPDATE trade_order SET status = 'CLOSED', stage = 'CLOSED', stage_entered_at = #{now}, closed_at = #{now},
            close_reason = #{reason}, version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND status = 'WAIT_PAY' AND version = #{version}
            """)
    int closeUnpaidOrder(
            @Param("no") String orderNo,
            @Param("version") int version,
            @Param("reason") String reason,
            @Param("now") LocalDateTime now);

    /** 待付款配额校正：全部待付款父单的买家与合并身份（{addressHash, deviceHash}），走 idx_unpaid_deadline。 */
    @Select(
            "SELECT user_id AS userId, CAST(risk_identity AS CHAR) AS riskIdentity FROM parent_order WHERE pay_status = 'UNPAID'")
    List<java.util.Map<String, Object>> unpaidIdentities();

    // ---------------------------------------------------------------- 限购

    /**
     * 某限购规则某窗口内、某计数维度取值的已计数量。维度 → 列在 SQL 内按枚举选择（不再用 ${column} 拼接列名，杜绝注入面）。
     */
    @Select("""
            <script>SELECT COALESCE(SUM(quantity), 0) FROM purchase_record
            WHERE limit_id = #{limitId} AND window_key = #{window} AND status = 'COUNTED' AND
            <choose>
              <when test="dim.name() == 'ACCOUNT'">user_id</when>
              <when test="dim.name() == 'ADDRESS'">address_hash</when>
              <when test="dim.name() == 'DEVICE'">device_hash</when>
              <otherwise>card_fingerprint</otherwise>
            </choose> = #{value}
            <if test="excludeParent != null"> AND parent_order_no &lt;&gt; #{excludeParent}</if></script>
            """)
    BigDecimal countedQuantity(
            @Param("limitId") long limitId,
            @Param("window") String window,
            @Param("dim") CountDimension dimension,
            @Param("value") String value,
            @Param("excludeParent") String excludeParent);

    @Update("""
            UPDATE purchase_record SET status = 'RETURNED', updated_at = #{now} WHERE parent_order_no = #{parent}
            AND order_no = #{orderNo} AND status = 'COUNTED'
            """)
    int returnPurchaseRecords(
            @Param("parent") String parentOrderNo, @Param("orderNo") String orderNo, @Param("now") LocalDateTime now);

    @Update("""
            UPDATE purchase_record SET card_fingerprint = #{card}, updated_at = #{now} WHERE parent_order_no = #{parent}
            AND status = 'COUNTED'
            """)
    int fillCardFingerprint(
            @Param("parent") String parentOrderNo, @Param("card") String card, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 买家已付统计

    @Insert("""
            INSERT INTO buyer_trade_stats (identity_type, identity_key, paid_order_count, first_order_no, first_paid_at,
            last_paid_at, updated_at) VALUES (#{type}, #{key}, 0, #{orderNo}, #{paidAt}, #{paidAt}, #{now})
            ON DUPLICATE KEY UPDATE identity_key = identity_key
            """)
    int ensureStats(
            @Param("type") String type,
            @Param("key") String key,
            @Param("orderNo") String parentOrderNo,
            @Param("paidAt") LocalDateTime paidAt,
            @Param("now") LocalDateTime now);

    @Select(
            "SELECT paid_order_count FROM buyer_trade_stats WHERE identity_type = #{type} AND identity_key = #{key} FOR UPDATE")
    Integer lockStats(@Param("type") String type, @Param("key") String key);

    @Update("""
            UPDATE buyer_trade_stats SET paid_order_count = paid_order_count + 1, last_paid_at = #{paidAt}, updated_at = #{now}
            WHERE identity_type = #{type} AND identity_key = #{key}
            """)
    int incrementStats(
            @Param("type") String type,
            @Param("key") String key,
            @Param("paidAt") LocalDateTime paidAt,
            @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 提交记录

    @Insert("""
            INSERT INTO submit_saga (parent_order_no, submit_token, user_id, abort_reason, status, created_at, updated_at)
            VALUES (#{parent}, #{token}, #{userId}, #{reason}, #{status}, #{now}, #{now})
            ON DUPLICATE KEY UPDATE parent_order_no = parent_order_no
            """)
    int insertSaga(
            @Param("parent") String parentOrderNo,
            @Param("token") String submitToken,
            @Param("userId") long userId,
            @Param("reason") String reason,
            @Param("status") String status,
            @Param("now") LocalDateTime now);

    @Select(
            "SELECT abort_reason FROM submit_saga WHERE submit_token = #{token} AND user_id = #{userId} AND status = 'COMPENSATED'")
    String abortReason(@Param("token") String submitToken, @Param("userId") long userId);

    // ---------------------------------------------------------------- 运营统计

    @Select("SELECT COUNT(*) FROM trade_order WHERE parent_order_no = #{parent}")
    int countOrders(@Param("parent") String parentOrderNo);
}
