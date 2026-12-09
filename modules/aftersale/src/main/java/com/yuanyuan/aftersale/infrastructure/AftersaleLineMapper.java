package com.yuanyuan.aftersale.infrastructure;

import com.yuanyuan.aftersale.infrastructure.AftersaleRows.GiftRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.SplitRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 售后行、赠品、退款拆分、行锁与子单运费锁。 */
@Mapper
public interface AftersaleLineMapper {

    @Insert(
            "INSERT INTO aftersale_item (id, aftersale_no, item_id, offer_id, product_id, title, item_type, parent_item_id,"
                    + " work_order_no, quantity, line_quantity, line_pay_amount, line_refunded_before, max_refundable, apply_amount,"
                    + " approved_amount, inspected_amount, virtual_uses, restock, restock_condition, restocked, currency, created_at,"
                    + " updated_at)"
                    + " VALUES (#{r.id}, #{r.aftersaleNo}, #{r.itemId}, #{r.offerId}, #{r.productId}, #{r.title}, #{r.itemType},"
                    + " #{r.parentItemId}, #{r.workOrderNo}, #{r.quantity}, #{r.lineQuantity}, #{r.linePayAmount},"
                    + " #{r.lineRefundedBefore}, #{r.maxRefundable}, #{r.applyAmount}, #{r.approvedAmount}, #{r.inspectedAmount},"
                    + " #{r.virtualUses},"
                    + " #{r.restock}, #{r.restockCondition}, 0, #{r.currency}, #{r.createdAt}, #{r.updatedAt})")
    int insertItem(@Param("r") ItemRow row);

    @Select("SELECT * FROM aftersale_item WHERE aftersale_no = #{no} ORDER BY id")
    List<ItemRow> items(@Param("no") String aftersaleNo);

    /** 列表页一次取一页售后单的行（全局 review，变更 iteration-5 #854）。 */
    @Select("<script>SELECT * FROM aftersale_item WHERE aftersale_no IN"
            + "<foreach collection='nos' item='n' open='(' separator=',' close=')'>#{n}</foreach>"
            + " ORDER BY id</script>")
    List<ItemRow> itemsOf(@Param("nos") Collection<String> aftersaleNos);

    @Update("UPDATE aftersale_item SET quantity = #{r.quantity}, max_refundable = #{r.maxRefundable},"
            + " apply_amount = #{r.applyAmount}, approved_amount = #{r.approvedAmount}, inspected_amount = #{r.inspectedAmount},"
            + " restock = #{r.restock}, restock_condition = #{r.restockCondition}, updated_at = #{r.updatedAt}"
            + " WHERE id = #{r.id}")
    int updateItem(@Param("r") ItemRow row);

    /** 回补库存只调用一次（restocked 0 → 1）。 */
    @Update("UPDATE aftersale_item SET restocked = 1, updated_at = #{now} WHERE id = #{id} AND restocked = 0")
    int markRestocked(@Param("id") long id, @Param("now") LocalDateTime now);

    @Delete("DELETE FROM aftersale_item WHERE aftersale_no = #{no} AND item_id = #{itemId}")
    int deleteItem(@Param("no") String aftersaleNo, @Param("itemId") long itemId);

    @Insert(
            "INSERT INTO aftersale_gift (id, aftersale_no, gift_item_id, promotion_id, offer_id, title, quantity, deduct_value,"
                    + " handling, result, currency, created_at, updated_at) VALUES (#{r.id}, #{r.aftersaleNo}, #{r.giftItemId},"
                    + " #{r.promotionId}, #{r.offerId}, #{r.title}, #{r.quantity}, #{r.deductValue}, #{r.handling}, #{r.result},"
                    + " #{r.currency}, #{r.createdAt}, #{r.updatedAt})")
    int insertGift(@Param("r") GiftRow row);

    @Select("SELECT * FROM aftersale_gift WHERE aftersale_no = #{no} ORDER BY id")
    List<GiftRow> gifts(@Param("no") String aftersaleNo);

    @Update(
            "UPDATE aftersale_gift SET handling = #{handling}, result = #{result}, updated_at = #{now} WHERE id = #{id}")
    int updateGift(
            @Param("id") long id,
            @Param("handling") String handling,
            @Param("result") String result,
            @Param("now") LocalDateTime now);

    @Delete("DELETE FROM aftersale_gift WHERE aftersale_no = #{no}")
    int deleteGifts(@Param("no") String aftersaleNo);

    @Insert(
            "INSERT INTO aftersale_refund_split (id, aftersale_no, item_id, component, source_id, bearer, purpose, amount,"
                    + " currency, created_at) VALUES (#{r.id}, #{r.aftersaleNo}, #{r.itemId}, #{r.component}, #{r.sourceId},"
                    + " #{r.bearer}, #{r.purpose}, #{r.amount}, #{r.currency}, #{r.createdAt})")
    int insertSplit(@Param("r") SplitRow row);

    @Select("SELECT * FROM aftersale_refund_split WHERE aftersale_no = #{no} ORDER BY item_id, id")
    List<SplitRow> splits(@Param("no") String aftersaleNo);

    @Delete("DELETE FROM aftersale_refund_split WHERE aftersale_no = #{no}")
    int deleteSplits(@Param("no") String aftersaleNo);

    /** 先建行锁（主键 item_id）；已被其他售后单持有时影响 0 行。 */
    @Insert(
            "INSERT IGNORE INTO aftersale_item_lock (item_id, aftersale_no, locked_at) VALUES (#{itemId}, #{no}, #{now})")
    int lockItem(@Param("itemId") long itemId, @Param("no") String aftersaleNo, @Param("now") LocalDateTime now);

    @Select("SELECT aftersale_no FROM aftersale_item_lock WHERE item_id = #{itemId}")
    String itemLockOwner(@Param("itemId") long itemId);

    @Delete("DELETE FROM aftersale_item_lock WHERE item_id = #{itemId} AND aftersale_no = #{no}")
    int unlockItem(@Param("itemId") long itemId, @Param("no") String aftersaleNo);

    @Delete("DELETE FROM aftersale_item_lock WHERE aftersale_no = #{no}")
    int unlockItems(@Param("no") String aftersaleNo);

    @Insert(
            "INSERT IGNORE INTO aftersale_freight_lock (order_no, aftersale_no, locked_at) VALUES (#{orderNo}, #{no}, #{now})")
    int lockFreight(@Param("orderNo") String orderNo, @Param("no") String aftersaleNo, @Param("now") LocalDateTime now);

    @Select("SELECT aftersale_no FROM aftersale_freight_lock WHERE order_no = #{orderNo}")
    String freightLockOwner(@Param("orderNo") String orderNo);

    @Delete("DELETE FROM aftersale_freight_lock WHERE aftersale_no = #{no}")
    int unlockFreight(@Param("no") String aftersaleNo);

    /** 本模块已退款成功的件数（订单行），用于“已退件数”的有效值。 */
    @Select(
            "SELECT COALESCE(SUM(i.quantity), 0) FROM aftersale_item i JOIN aftersale_order o ON o.aftersale_no = i.aftersale_no"
                    + " WHERE i.item_id = #{itemId} AND o.status = 'REFUNDED'")
    BigDecimal refundedQuantity(@Param("itemId") long itemId);

    /** 联动售后单指向主售后单（迭代 6 切片 6A）。 */
    @org.apache.ibatis.annotations.Update(
            "UPDATE aftersale_order SET linked_aftersale_no = #{linked} WHERE aftersale_no = #{no}")
    int setLinked(
            @org.apache.ibatis.annotations.Param("no") String no,
            @org.apache.ibatis.annotations.Param("linked") String linked);
}
