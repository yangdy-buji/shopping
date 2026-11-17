package com.yuanyuan.payment.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 支付单：一个父单一张（uk_parent_order）；状态迁移一律条件更新（WHERE status + version）。 */
@Mapper
public interface PayOrderMapper {

    /** 按父单幂等建单（先建行再加锁，避免对不存在的行 FOR UPDATE 的间隙锁死锁）。 */
    @Insert(
            "INSERT IGNORE INTO pay_order (id, pay_no, parent_order_no, biz_type, biz_code, payer_type, user_id, amount, currency, status,"
                    + " paid_amount, refunded_amount, expire_at, closed_at, close_reason, created_at, updated_at, version)"
                    + " VALUES (#{r.id}, #{r.payNo}, #{r.parentOrderNo}, #{r.bizType}, IFNULL(#{r.bizCode}, ''), #{r.payerType}, #{r.userId}, #{r.amount},"
                    + " #{r.currency}, #{r.status}, 0, 0, #{r.expireAt}, #{r.closedAt}, #{r.closeReason}, #{r.createdAt},"
                    + " #{r.updatedAt}, 0)")
    int insertIgnore(@Param("r") PayOrderRow row);

    @Select("SELECT * FROM pay_order WHERE parent_order_no = #{parentOrderNo}")
    PayOrderRow findByParent(@Param("parentOrderNo") String parentOrderNo);

    @Select("SELECT * FROM pay_order WHERE pay_no = #{payNo}")
    PayOrderRow findByPayNo(@Param("payNo") String payNo);

    @Select("SELECT * FROM pay_order WHERE pay_no = #{payNo} FOR UPDATE")
    PayOrderRow lockByPayNo(@Param("payNo") String payNo);

    /** 交易改价后重签 payableToken：只在待支付时更新应付金额与截止时间。 */
    @Update(
            "UPDATE pay_order SET amount = #{amount}, expire_at = #{expireAt}, updated_at = #{now}, version = version + 1"
                    + " WHERE id = #{id} AND version = #{version} AND status = 'WAIT_PAY'")
    int updateAmount(
            @Param("id") long id,
            @Param("version") int version,
            @Param("amount") BigDecimal amount,
            @Param("expireAt") LocalDateTime expireAt,
            @Param("now") LocalDateTime now);

    /** 只认一笔成功：待支付 → 已支付，影响 0 行即已被其他交易支付或已关闭（设计 PayOrder.markPaid）。 */
    @Update(
            "UPDATE pay_order SET status = 'PAID', paid_txn_no = #{txnNo}, paid_amount = #{amount}, paid_at = #{at},"
                    + " updated_at = #{now}, version = version + 1 WHERE id = #{id} AND version = #{version} AND status = 'WAIT_PAY'")
    int markPaid(
            @Param("id") long id,
            @Param("version") int version,
            @Param("txnNo") String txnNo,
            @Param("amount") BigDecimal amount,
            @Param("at") LocalDateTime at,
            @Param("now") LocalDateTime now);

    @Update("UPDATE pay_order SET status = 'CLOSED', closed_at = #{now}, close_reason = #{reason}, updated_at = #{now},"
            + " version = version + 1 WHERE id = #{id} AND version = #{version} AND status = 'WAIT_PAY'")
    int markClosed(
            @Param("id") long id,
            @Param("version") int version,
            @Param("reason") String reason,
            @Param("now") LocalDateTime now);

    /** 货款那笔（paid_txn_no）的成功退款汇总，仅展示。 */
    @Update(
            "UPDATE pay_order SET refunded_amount = refunded_amount + #{amount}, updated_at = #{now}, version = version + 1"
                    + " WHERE pay_no = #{payNo} AND paid_txn_no = #{txnNo}")
    int addRefunded(
            @Param("payNo") String payNo,
            @Param("txnNo") String txnNo,
            @Param("amount") BigDecimal amount,
            @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 后台查询（切片 P A17）

    /** 支付单搜索：payNos 非空时只取这些（关键字已解析为支付单号），否则按状态与创建时间（UTC，[from, to)）；墓碑行（user_id = 0）不列。 */
    @Select("""
            <script>SELECT * FROM pay_order WHERE user_id &lt;&gt; 0
            <if test='payNos != null'> AND pay_no IN <foreach collection='payNos' item='p' open='(' separator=',' close=')'>#{p}</foreach></if>
            <if test='status != null'> AND status = #{status}</if>
            <if test='from != null'> AND created_at &gt;= #{from}</if>
            <if test='to != null'> AND created_at &lt; #{to}</if>
            ORDER BY created_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}</script>
            """)
    List<PayOrderRow> search(
            @Param("payNos") List<String> payNos,
            @Param("status") String status,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("limit") int limit,
            @Param("offset") long offset);

    @Select("""
            <script>SELECT COUNT(*) FROM pay_order WHERE user_id &lt;&gt; 0
            <if test='payNos != null'> AND pay_no IN <foreach collection='payNos' item='p' open='(' separator=',' close=')'>#{p}</foreach></if>
            <if test='status != null'> AND status = #{status}</if>
            <if test='from != null'> AND created_at &gt;= #{from}</if>
            <if test='to != null'> AND created_at &lt; #{to}</if></script>
            """)
    long count(
            @Param("payNos") List<String> payNos,
            @Param("status") String status,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to);
    // ---------------------------------------------------------------- 业务身份回填（平台 SPI A4，platform-spi #19）

    /**
     * 缺业务身份的父单号（按父单号升序、游标翻页）：支付单 biz_code 为空，或其下有 biz_code 为空的退款单。
     * 同模块两张表的关联，不涉及其他模块的表。
     */
    @Select("""
            SELECT no FROM (
              SELECT parent_order_no AS no FROM pay_order WHERE biz_code = '' AND parent_order_no > #{after}
              UNION
              SELECT p.parent_order_no AS no FROM refund_order r JOIN pay_order p ON p.pay_no = r.pay_no
              WHERE r.biz_code = '' AND p.parent_order_no > #{after}
            ) x ORDER BY no LIMIT #{limit}
            """)
    List<String> parentOrderNosMissingBizCode(@Param("after") String after, @Param("limit") int limit);

    /** 只写空值行；不改 updated_at 与 version（回填不是业务变更，也不能打断进行中的条件更新）。 */
    @Update("UPDATE pay_order SET biz_code = #{bizCode} WHERE parent_order_no = #{parentOrderNo} AND biz_code = ''")
    int fillBizCode(@Param("parentOrderNo") String parentOrderNo, @Param("bizCode") String bizCode);

    /** 该父单支付单下的空值退款单取支付单的 biz_code（退款单取原支付单）；同样不改 updated_at 与 version。 */
    @Update("UPDATE refund_order r JOIN pay_order p ON p.pay_no = r.pay_no SET r.biz_code = p.biz_code"
            + " WHERE p.parent_order_no = #{parentOrderNo} AND r.biz_code = '' AND p.biz_code <> ''")
    int fillRefundBizCodes(@Param("parentOrderNo") String parentOrderNo);
}
