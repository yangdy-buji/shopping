package com.yuanyuan.settlement.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 直发成本暂存（平台 SPI S7，V202612229414）：采购单实付、直发包裹出库、索赔结果。配对前先 {@link #lockDelivery} 锁发货单行，之后的读一律加锁读
 * （REPEATABLE READ 下快照读看不到对方刚提交的暂存）。
 */
@Mapper
public interface DropshipCostMapper {

    /** 发货单锁行：两个监听器先 upsert 本行（第二个会等第一个提交），再读写暂存。 */
    @Insert("INSERT INTO ledger_dropship_delivery (delivery_no, created_at) VALUES (#{deliveryNo}, #{now})"
            + " ON DUPLICATE KEY UPDATE delivery_no = delivery_no")
    int lockDelivery(@Param("deliveryNo") String deliveryNo, @Param("now") LocalDateTime now);

    @Insert(
            "INSERT IGNORE INTO ledger_supplier_cost (id, po_no, delivery_no, order_no, seller_id, supplier_id, payment_mode,"
                    + " biz_code, amount, currency, line_items, source_event_id, incurred_at, created_at) VALUES (#{id}, #{poNo},"
                    + " #{deliveryNo}, #{orderNo}, #{sellerId}, #{supplierId}, #{paymentMode}, #{bizCode}, #{amount}, #{currency},"
                    + " #{lines}, #{eventId}, #{at}, #{now})")
    int insertCost(
            @Param("id") long id,
            @Param("poNo") String poNo,
            @Param("deliveryNo") String deliveryNo,
            @Param("orderNo") String orderNo,
            @Param("sellerId") long sellerId,
            @Param("supplierId") long supplierId,
            @Param("paymentMode") String paymentMode,
            @Param("bizCode") String bizCode,
            @Param("amount") BigDecimal amount,
            @Param("currency") String currency,
            @Param("lines") String linesJson,
            @Param("eventId") String eventId,
            @Param("at") LocalDateTime at,
            @Param("now") LocalDateTime now);

    @Insert(
            "INSERT IGNORE INTO ledger_dropship_package (id, package_no, delivery_no, order_no, parent_order_no, biz_code,"
                    + " line_items, shipped_at, created_at) VALUES (#{id}, #{packageNo}, #{deliveryNo}, #{orderNo}, #{parentOrderNo},"
                    + " #{bizCode}, #{lines}, #{at}, #{now})")
    int insertPackage(
            @Param("id") long id,
            @Param("packageNo") String packageNo,
            @Param("deliveryNo") String deliveryNo,
            @Param("orderNo") String orderNo,
            @Param("parentOrderNo") String parentOrderNo,
            @Param("bizCode") String bizCode,
            @Param("lines") String linesJson,
            @Param("at") LocalDateTime at,
            @Param("now") LocalDateTime now);

    /** 发货单最新的一张采购单实付（同一发货单换源后只有受理的那张有实付；受理后取消再换单的取最新）。加锁读。 */
    @Select("SELECT * FROM ledger_supplier_cost WHERE delivery_no = #{deliveryNo} ORDER BY incurred_at DESC, id DESC"
            + " LIMIT 1 FOR UPDATE")
    CostRow latestCostForUpdate(@Param("deliveryNo") String deliveryNo);

    /** 发货单的全部直发包裹（先到先配，按 id）。加锁读。 */
    @Select("SELECT * FROM ledger_dropship_package WHERE delivery_no = #{deliveryNo} ORDER BY id FOR UPDATE")
    List<PackageRow> packagesForUpdate(@Param("deliveryNo") String deliveryNo);

    @Update(
            "UPDATE ledger_dropship_package SET posted_po_no = #{poNo}, posted_amount = #{amount}, posted_journal_no = #{journalNo},"
                    + " posted_at = #{now} WHERE id = #{id} AND posted_at IS NULL")
    int markPackagePosted(
            @Param("id") long id,
            @Param("poNo") String poNo,
            @Param("amount") BigDecimal amount,
            @Param("journalNo") String journalNo,
            @Param("now") LocalDateTime now);

    /** 有待配对包裹、且采购单实付已到的发货单（补记用；incurred_at ≤ asOf）。 */
    @Select("SELECT DISTINCT p.delivery_no FROM ledger_dropship_package p JOIN ledger_supplier_cost c"
            + " ON c.delivery_no = p.delivery_no WHERE p.posted_at IS NULL AND c.incurred_at <= #{asOf}"
            + " ORDER BY p.delivery_no LIMIT #{limit}")
    List<String> pendingDeliveries(@Param("asOf") LocalDateTime asOf, @Param("limit") int limit);

    /** 子单已出直发成本凭证的包裹（S11：退货冲回前判断；索引 idx_order）。 */
    @Select(
            "SELECT * FROM ledger_dropship_package WHERE order_no = #{orderNo} AND posted_journal_no IS NOT NULL ORDER BY id")
    List<PackageRow> postedPackagesOfOrder(@Param("orderNo") String orderNo);

    /** 待配对包裹数（只有包裹、没有实付的发货单也计入）。 */
    @Select("SELECT COUNT(*) FROM ledger_dropship_package WHERE posted_at IS NULL")
    long countPendingPackages();

    /** 索赔结果暂存：同一索赔后到的结果覆盖未处理的旧结果（如先驳回、申诉后同意）；已处理的不再改。 */
    @Insert(
            "INSERT INTO ledger_supplier_claim (id, claim_no, po_no, order_no, aftersale_no, supplier_id, settlement_type, amount,"
                    + " currency, biz_code, source_event_id, settled_at, created_at, updated_at) VALUES (#{id}, #{claimNo}, #{poNo},"
                    + " #{orderNo}, #{aftersaleNo}, #{supplierId}, #{type}, #{amount}, #{currency}, #{bizCode}, #{eventId}, #{at}, #{now},"
                    + " #{now}) ON DUPLICATE KEY UPDATE"
                    + " settlement_type = IF(posted_at IS NULL, VALUES(settlement_type), settlement_type),"
                    + " amount = IF(posted_at IS NULL, VALUES(amount), amount),"
                    + " currency = IF(posted_at IS NULL, VALUES(currency), currency),"
                    + " source_event_id = IF(posted_at IS NULL, VALUES(source_event_id), source_event_id),"
                    + " settled_at = IF(posted_at IS NULL, VALUES(settled_at), settled_at),"
                    + " updated_at = VALUES(updated_at)")
    int upsertClaim(
            @Param("id") long id,
            @Param("claimNo") String claimNo,
            @Param("poNo") String poNo,
            @Param("orderNo") String orderNo,
            @Param("aftersaleNo") String aftersaleNo,
            @Param("supplierId") long supplierId,
            @Param("type") String settlementType,
            @Param("amount") BigDecimal amount,
            @Param("currency") String currency,
            @Param("bizCode") String bizCode,
            @Param("eventId") String eventId,
            @Param("at") LocalDateTime at,
            @Param("now") LocalDateTime now);

    @Select("SELECT * FROM ledger_supplier_claim WHERE claim_no = #{claimNo} FOR UPDATE")
    ClaimRow claimForUpdate(@Param("claimNo") String claimNo);

    @Update("UPDATE ledger_supplier_claim SET posted_journal_no = #{journalNo}, posted_at = #{now}, updated_at = #{now}"
            + " WHERE id = #{id} AND posted_at IS NULL")
    int markClaimPosted(@Param("id") long id, @Param("journalNo") String journalNo, @Param("now") LocalDateTime now);

    /** 待处理的索赔结果（补记用）。 */
    @Select("SELECT claim_no FROM ledger_supplier_claim WHERE posted_at IS NULL AND settled_at <= #{asOf}"
            + " ORDER BY id LIMIT #{limit}")
    List<String> pendingClaims(@Param("asOf") LocalDateTime asOf, @Param("limit") int limit);

    class CostRow {
        public long id;
        public String poNo;
        public String deliveryNo;
        public String orderNo;
        public long sellerId;
        public long supplierId;
        public String paymentMode;
        public String bizCode;
        public BigDecimal amount;
        public String currency;
        public String lineItems;
        public LocalDateTime incurredAt;
    }

    class PackageRow {
        public long id;
        public String packageNo;
        public String deliveryNo;
        public String orderNo;
        public String parentOrderNo;
        public String bizCode;
        public String lineItems;
        public LocalDateTime shippedAt;
        public String postedPoNo;
        public BigDecimal postedAmount;
        public String postedJournalNo;
        public LocalDateTime postedAt;
    }

    class ClaimRow {
        public long id;
        public String claimNo;
        public String poNo;
        public String orderNo;
        public String aftersaleNo;
        public long supplierId;
        public String settlementType;
        public BigDecimal amount;
        public String currency;
        public String bizCode;
        public LocalDateTime settledAt;
        public String postedJournalNo;
        public LocalDateTime postedAt;
    }
}
