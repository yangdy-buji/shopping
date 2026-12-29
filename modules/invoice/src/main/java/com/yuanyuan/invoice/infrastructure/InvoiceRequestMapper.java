package com.yuanyuan.invoice.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 开票申请（cn-#39）。状态迁移在行锁（{@link #lockByOrder}）内进行，并带 version 条件。 */
@Mapper
public interface InvoiceRequestMapper {

    @Insert(
            "INSERT INTO invoice_request (order_no, parent_order_no, user_id, biz_code, special, title_type, title_name, tax_no,"
                    + " address, phone, bank_name, bank_account, mobile, email, title_rev, title_changes, status, seller_id, created_at, updated_at, version)"
                    + " VALUES (#{r.orderNo}, #{r.parentOrderNo}, #{r.userId}, #{r.bizCode}, #{r.special}, #{r.titleType}, #{r.titleName},"
                    + " #{r.taxNo}, #{r.address}, #{r.phone}, #{r.bankName}, #{r.bankAccount}, #{r.mobile}, #{r.email}, 1, 0, #{r.status},"
                    + " #{r.sellerId}, #{r.createdAt}, #{r.updatedAt}, 0)")
    @Options(useGeneratedKeys = true, keyProperty = "r.id", keyColumn = "id")
    int insert(@Param("r") InvoiceRequestRow r);

    @Select("SELECT * FROM invoice_request WHERE order_no = #{orderNo}")
    InvoiceRequestRow findByOrder(@Param("orderNo") String orderNo);

    /** 锁定读（读到最新提交），同一申请的状态推进串行。 */
    @Select("SELECT * FROM invoice_request WHERE order_no = #{orderNo} FOR UPDATE")
    InvoiceRequestRow lockByOrder(@Param("orderNo") String orderNo);

    @Select("SELECT * FROM invoice_request WHERE user_id = #{userId} ORDER BY created_at DESC, id DESC LIMIT #{limit}")
    List<InvoiceRequestRow> listByUser(@Param("userId") long userId, @Param("limit") int limit);

    @Select("<script>SELECT * FROM invoice_request <where>"
            + "<if test='status != null'>status = #{status}</if>"
            + "<if test='orderNo != null'> AND order_no = #{orderNo}</if>"
            + "</where> ORDER BY updated_at DESC, id DESC LIMIT #{limit}</script>")
    List<InvoiceRequestRow> list(
            @Param("status") String status, @Param("orderNo") String orderNo, @Param("limit") int limit);

    String SELLER_FILTER = " FROM invoice_request WHERE seller_id = #{sellerId}"
            + "<if test='todo'> AND status IN ('ISSUING', 'RED_MANUAL')</if>"
            + "<if test='orderNo != null'> AND order_no = #{orderNo}</if>";

    /** 商家待办：早申请的在前；全部：最近更新的在前。 */
    @Select("<script>SELECT *" + SELLER_FILTER
            + " ORDER BY <choose><when test='todo'>updated_at, id</when><otherwise>updated_at DESC, id DESC</otherwise></choose>"
            + " LIMIT #{size} OFFSET #{offset}</script>")
    List<InvoiceRequestRow> listBySeller(
            @Param("sellerId") long sellerId,
            @Param("todo") boolean todo,
            @Param("orderNo") String orderNo,
            @Param("size") int size,
            @Param("offset") long offset);

    @Select("<script>SELECT COUNT(*)" + SELLER_FILTER + "</script>")
    long countBySeller(@Param("sellerId") long sellerId, @Param("todo") boolean todo, @Param("orderNo") String orderNo);

    @Update(
            "UPDATE invoice_request SET special = #{r.special}, title_type = #{r.titleType}, title_name = #{r.titleName},"
                    + " tax_no = #{r.taxNo}, address = #{r.address}, phone = #{r.phone}, bank_name = #{r.bankName},"
                    + " bank_account = #{r.bankAccount}, mobile = #{r.mobile}, email = #{r.email}, title_rev = title_rev + 1,"
                    + " title_changes = #{r.titleChanges}, updated_at = #{r.updatedAt}, version = version + 1"
                    + " WHERE id = #{r.id} AND version = #{r.version}")
    int updateTitle(@Param("r") InvoiceRequestRow r);

    @Update(
            "UPDATE invoice_request SET status = #{status}, current_record_no = #{currentRecordNo}, fail_reason = #{failReason},"
                    + " updated_at = #{now}, version = version + 1 WHERE id = #{id} AND version = #{version}")
    int transition(
            @Param("id") long id,
            @Param("version") int version,
            @Param("status") String status,
            @Param("currentRecordNo") String currentRecordNo,
            @Param("failReason") String failReason,
            @Param("now") LocalDateTime now);
}
