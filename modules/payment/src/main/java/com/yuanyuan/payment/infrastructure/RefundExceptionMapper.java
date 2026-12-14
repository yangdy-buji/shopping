package com.yuanyuan.payment.infrastructure;

import com.yuanyuan.payment.infrastructure.RefundRows.RefundExceptionRow;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 退款异常待办 pay_refund_exception（(refund_no, type) 唯一：重放与补拉只登记一次）。 */
@Mapper
public interface RefundExceptionMapper {

    @Insert("""
            INSERT IGNORE INTO pay_refund_exception (id, refund_no, attempt_no, type, fail_code, amount, currency, status,
              created_at, updated_at, version)
            VALUES (#{r.id}, #{r.refundNo}, #{r.attemptNo}, #{r.type}, #{r.failCode}, #{r.amount}, #{r.currency}, 'OPEN',
              #{r.createdAt}, #{r.createdAt}, 0)
            """)
    int insertIgnore(@Param("r") RefundExceptionRow row);

    @Select("SELECT * FROM pay_refund_exception WHERE id = #{id} FOR UPDATE")
    RefundExceptionRow lock(@Param("id") long id);

    @Select("SELECT * FROM pay_refund_exception WHERE id = #{id}")
    RefundExceptionRow find(@Param("id") long id);

    @Select("""
            <script>
            SELECT * FROM pay_refund_exception
            <where><if test="status != null">status = #{status}</if></where>
            ORDER BY created_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<RefundExceptionRow> search(
            @Param("status") String status, @Param("limit") int limit, @Param("offset") long offset);

    @Select("""
            <script>
            SELECT COUNT(*) FROM pay_refund_exception
            <where><if test="status != null">status = #{status}</if></where>
            </script>
            """)
    long count(@Param("status") String status);

    /** 人工处理：只从 OPEN 迁移（条件更新 + version）。 */
    @Update("""
            UPDATE pay_refund_exception SET status = 'RESOLVED', resolution = #{resolution}, remark = #{remark},
              resolved_by = #{by}, resolved_at = #{now}, updated_at = #{now}, version = version + 1
            WHERE id = #{id} AND version = #{version} AND status = 'OPEN'
            """)
    int resolve(
            @Param("id") long id,
            @Param("version") int version,
            @Param("resolution") String resolution,
            @Param("remark") String remark,
            @Param("by") long by,
            @Param("now") LocalDateTime now);

    /**
     * 同一退款单同类异常再次发生（处理后又重发超限、标记失败后重试又遇渠道已退）：已处理的待办重新打开并指向新的尝试。
     * 已是 OPEN 的不动（影响 0 行，重放幂等）。
     */
    @Update("""
            UPDATE pay_refund_exception SET status = 'OPEN', attempt_no = #{attemptNo}, fail_code = #{failCode},
              resolution = NULL, remark = NULL, resolved_by = NULL, resolved_at = NULL, updated_at = #{now},
              version = version + 1
            WHERE refund_no = #{refundNo} AND type = #{type} AND status = 'RESOLVED'
            """)
    int reopen(
            @Param("refundNo") String refundNo,
            @Param("type") String type,
            @Param("attemptNo") String attemptNo,
            @Param("failCode") String failCode,
            @Param("now") LocalDateTime now);

    /** 渠道结果到达（webhook / 查询）后自动关闭仍在等待核对的“超限 / 渠道已退 / 处理中过久”待办（成功后又失败的待办须人工确认，不自动关）。 */
    @Update("""
            UPDATE pay_refund_exception SET status = 'RESOLVED', resolution = 'AUTO', resolved_at = #{now}, updated_at = #{now},
              version = version + 1
            WHERE refund_no = #{refundNo} AND status = 'OPEN' AND type IN ('RETRY_EXHAUSTED', 'CHANNEL_ALREADY_REFUNDED', 'PENDING_TOO_LONG')
            """)
    int autoResolve(@Param("refundNo") String refundNo, @Param("now") LocalDateTime now);
}
