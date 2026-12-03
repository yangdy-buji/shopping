package com.yuanyuan.payment.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 小程序发货信息上传（cn-#36）。状态迁移一律条件更新（WHERE status + version）。 */
@Mapper
public interface ShippingUploadMapper {

    /** 幂等登记：同一支付尝试已有行时影响 0 行。 */
    @Insert(
            "INSERT IGNORE INTO pay_shipping_upload (txn_no, parent_order_no, provider, user_id, logistics_type, all_delivered,"
                    + " packages_json, status, attempts, next_retry_at, created_at, updated_at, version)"
                    + " VALUES (#{r.txnNo}, #{r.parentOrderNo}, #{r.provider}, #{r.userId}, #{r.logisticsType}, #{r.allDelivered},"
                    + " #{r.packagesJson}, #{r.status}, 0, #{r.nextRetryAt}, #{r.createdAt}, #{r.updatedAt}, 0)")
    int insertIgnore(@Param("r") ShippingUploadRow r);

    @Select("SELECT * FROM pay_shipping_upload WHERE txn_no = #{txnNo}")
    ShippingUploadRow find(@Param("txnNo") String txnNo);

    @Select("SELECT * FROM pay_shipping_upload WHERE status = 'PENDING' AND next_retry_at <= #{now}"
            + " ORDER BY next_retry_at LIMIT #{limit}")
    List<ShippingUploadRow> due(@Param("now") LocalDateTime now, @Param("limit") int limit);

    @Select("<script>SELECT * FROM pay_shipping_upload <if test='status != null'>WHERE status = #{status}</if>"
            + " ORDER BY created_at DESC LIMIT #{limit}</script>")
    List<ShippingUploadRow> list(@Param("status") String status, @Param("limit") int limit);

    /**
     * 发送前占住一行（租约）：把下次时间推到 leaseUntil 并加版本，影响 0 行说明别的节点（任务 / 提交后上传 / 后台重试）已占住，不发。
     * 发送途中节点挂掉时租约到期后任务自然接手。
     */
    @Update("UPDATE pay_shipping_upload SET next_retry_at = #{leaseUntil}, updated_at = #{now}, version = version + 1"
            + " WHERE txn_no = #{txnNo} AND status = 'PENDING' AND version = #{version}")
    int claim(
            @Param("txnNo") String txnNo,
            @Param("version") int version,
            @Param("leaseUntil") LocalDateTime leaseUntil,
            @Param("now") LocalDateTime now);

    /** 记一次上传结果；status 为结果状态，nextRetryAt 只在仍为 PENDING 时有值。 */
    @Update("UPDATE pay_shipping_upload SET status = #{status}, attempts = attempts + 1, last_code = #{code},"
            + " last_message = #{message}, next_retry_at = #{nextRetryAt}, uploaded_at = #{uploadedAt},"
            + " updated_at = #{now}, version = version + 1"
            + " WHERE txn_no = #{txnNo} AND status = 'PENDING' AND version = #{version}")
    int recordAttempt(
            @Param("txnNo") String txnNo,
            @Param("version") int version,
            @Param("status") String status,
            @Param("code") String code,
            @Param("message") String message,
            @Param("nextRetryAt") LocalDateTime nextRetryAt,
            @Param("uploadedAt") LocalDateTime uploadedAt,
            @Param("now") LocalDateTime now);

    /** 后台重试：FAILED → PENDING，立即排队（次数不清零，便于看历史）。 */
    @Update(
            "UPDATE pay_shipping_upload SET status = 'PENDING', next_retry_at = #{now}, updated_at = #{now}, version = version + 1"
                    + " WHERE txn_no = #{txnNo} AND status = 'FAILED'")
    int requeue(@Param("txnNo") String txnNo, @Param("now") LocalDateTime now);
}
