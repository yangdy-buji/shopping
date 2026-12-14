package com.yuanyuan.payment.infrastructure;

import com.yuanyuan.payment.infrastructure.RefundRows.RefundAttemptRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundOrderRow;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 退款单（(biz_type, biz_no) 唯一保证幂等）与退款尝试（attempt_no 作渠道 Idempotency-Key，每次渠道请求新建）。 */
@Mapper
public interface RefundMapper {

    @Insert(
            "INSERT IGNORE INTO refund_order (id, refund_no, pay_no, txn_no, biz_type, biz_no, biz_code, amount, currency, provider,"
                    + " connection_id, refund_method, status, reason, attempt_count, created_at, updated_at, version) VALUES (#{r.id}, #{r.refundNo},"
                    + " #{r.payNo}, #{r.txnNo}, #{r.bizType}, #{r.bizNo}, IFNULL(#{r.bizCode}, ''), #{r.amount}, #{r.currency}, #{r.provider},"
                    + " IFNULL(#{r.connectionId}, ''), 'ONLINE',"
                    + " 'PROCESSING', #{r.reason}, 1, #{r.createdAt}, #{r.createdAt}, 0)")
    int insertIgnoreOrder(@Param("r") RefundOrderRow row);

    @Select("SELECT * FROM refund_order WHERE biz_type = #{bizType} AND biz_no = #{bizNo}")
    RefundOrderRow findByBiz(@Param("bizType") String bizType, @Param("bizNo") String bizNo);

    @Select("SELECT * FROM refund_order WHERE refund_no = #{refundNo}")
    RefundOrderRow findByRefundNo(@Param("refundNo") String refundNo);

    @Select("SELECT * FROM refund_order WHERE refund_no = #{refundNo} FOR UPDATE")
    RefundOrderRow lockByRefundNo(@Param("refundNo") String refundNo);

    @Update("UPDATE refund_order SET channel_refund_id = #{channelRefundId}, updated_at = #{now}"
            + " WHERE refund_no = #{refundNo} AND status = 'PROCESSING'")
    int bindOrderChannelRefund(
            @Param("refundNo") String refundNo,
            @Param("channelRefundId") String channelRefundId,
            @Param("now") LocalDateTime now);

    @Update(
            "UPDATE refund_order SET status = #{status}, fail_code = #{failCode}, finished_at = #{now}, updated_at = #{now},"
                    + " version = version + 1 WHERE refund_no = #{refundNo} AND status = 'PROCESSING'")
    int finishOrder(
            @Param("refundNo") String refundNo,
            @Param("status") String status,
            @Param("failCode") String failCode,
            @Param("now") LocalDateTime now);

    @Insert(
            "INSERT INTO refund_attempt (id, attempt_no, refund_no, seq, status, permanent_failure, operator_id, created_at,"
                    + " updated_at) VALUES (#{a.id}, #{a.attemptNo}, #{a.refundNo}, #{a.seq}, 'PROCESSING', 0, #{a.operatorId},"
                    + " #{a.createdAt}, #{a.createdAt})")
    int insertAttempt(@Param("a") RefundAttemptRow row);

    @Select("SELECT * FROM refund_attempt WHERE attempt_no = #{attemptNo}")
    RefundAttemptRow findAttempt(@Param("attemptNo") String attemptNo);

    @Select("SELECT * FROM refund_attempt WHERE channel_refund_id = #{channelRefundId} LIMIT 1")
    RefundAttemptRow findAttemptByChannelRefund(@Param("channelRefundId") String channelRefundId);

    @Select("SELECT * FROM refund_attempt WHERE refund_no = #{refundNo} ORDER BY seq DESC LIMIT 1")
    RefundAttemptRow latestAttempt(@Param("refundNo") String refundNo);

    @Update("UPDATE refund_attempt SET channel_refund_id = #{channelRefundId}, updated_at = #{now}"
            + " WHERE attempt_no = #{attemptNo} AND status = 'PROCESSING'")
    int bindAttemptChannelRefund(
            @Param("attemptNo") String attemptNo,
            @Param("channelRefundId") String channelRefundId,
            @Param("now") LocalDateTime now);

    @Update("UPDATE refund_attempt SET status = #{status}, fail_code = #{failCode}, permanent_failure = #{permanent},"
            + " updated_at = #{now} WHERE attempt_no = #{attemptNo} AND status = 'PROCESSING'")
    int finishAttempt(
            @Param("attemptNo") String attemptNo,
            @Param("status") String status,
            @Param("failCode") String failCode,
            @Param("permanent") boolean permanent,
            @Param("now") LocalDateTime now);

    /**
     * 兜底：未拿到渠道退款 ID 的尝试（渠道调用失败或进程中断）按同一 attemptNo 重发；处理中超时的按渠道退款 ID 查询。
     * 渠道暂不可用后按 next_retry_at 退避；已转人工（有未处理的退款异常）的退款不再自动处理；“处理中过久”待办只是告警，照常查询（M1）。
     */
    @Select("""
            SELECT a.* FROM refund_attempt a
            WHERE a.status = 'PROCESSING'
              AND ((a.channel_refund_id IS NULL AND a.created_at < #{unsubmittedBefore})
                OR (a.channel_refund_id IS NOT NULL AND a.updated_at < #{pendingBefore}))
              AND (a.next_retry_at IS NULL OR a.next_retry_at <= #{now})
              AND NOT EXISTS (SELECT 1 FROM pay_refund_exception e
                              WHERE e.refund_no = a.refund_no AND e.status = 'OPEN' AND e.type <> 'PENDING_TOO_LONG')
            ORDER BY a.id LIMIT #{limit}
            """)
    List<RefundAttemptRow> findStaleAttempts(
            @Param("unsubmittedBefore") LocalDateTime unsubmittedBefore,
            @Param("pendingBefore") LocalDateTime pendingBefore,
            @Param("now") LocalDateTime now,
            @Param("limit") int limit);

    /** 渠道暂不可用：记重发次数与下次重发时间（仍处理中才更新）。 */
    @Update("""
            UPDATE refund_attempt SET retry_count = #{retryCount}, next_retry_at = #{nextRetryAt}, updated_at = #{now}
            WHERE attempt_no = #{attemptNo} AND status = 'PROCESSING'
            """)
    int scheduleRetry(
            @Param("attemptNo") String attemptNo,
            @Param("retryCount") int retryCount,
            @Param("nextRetryAt") LocalDateTime nextRetryAt,
            @Param("now") LocalDateTime now);

    /** 重新提交前清零自动重发计数（人工 RESUBMIT）。 */
    @Update("""
            UPDATE refund_attempt SET retry_count = 0, next_retry_at = NULL, updated_at = #{now}
            WHERE attempt_no = #{attemptNo} AND status = 'PROCESSING'
            """)
    int resetRetry(@Param("attemptNo") String attemptNo, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 线下退款与后台查询（切片 P A17）

    /** 发起线下退款登记：FAILED → OFFLINE_PENDING（影响 0 行表示状态已变）。 */
    @Update("""
            UPDATE refund_order SET status = 'OFFLINE_PENDING', refund_method = 'OFFLINE', offline_channel = #{channel},
              offline_ref = #{ref}, offline_remark = #{remark}, offline_requested_by = #{operator}, offline_requested_at = #{now},
              offline_approved_by = NULL, offline_reviewed_at = NULL, updated_at = #{now}, version = version + 1
            WHERE refund_no = #{refundNo} AND status = 'FAILED'
            """)
    int startOffline(
            @Param("refundNo") String refundNo,
            @Param("channel") String channel,
            @Param("ref") String ref,
            @Param("remark") String remark,
            @Param("operator") long operator,
            @Param("now") LocalDateTime now);

    /** 复核通过：OFFLINE_PENDING → OFFLINE_DONE（复核人 ≠ 发起人由调用方校验，SQL 再兜底一次）。 */
    @Update("""
            UPDATE refund_order SET status = 'OFFLINE_DONE', offline_approved_by = #{reviewer}, offline_reviewed_at = #{now},
              finished_at = #{now}, fail_code = NULL, updated_at = #{now}, version = version + 1
            WHERE refund_no = #{refundNo} AND status = 'OFFLINE_PENDING' AND offline_requested_by <> #{reviewer}
            """)
    int approveOffline(
            @Param("refundNo") String refundNo, @Param("reviewer") long reviewer, @Param("now") LocalDateTime now);

    /** 复核驳回：OFFLINE_PENDING → FAILED（登记信息保留备查，复核人记在 offline_approved_by 为空、只记复核时间）。 */
    @Update("""
            UPDATE refund_order SET status = 'FAILED', refund_method = 'ONLINE', offline_reviewed_at = #{now},
              updated_at = #{now}, version = version + 1
            WHERE refund_no = #{refundNo} AND status = 'OFFLINE_PENDING' AND offline_requested_by <> #{reviewer}
            """)
    int rejectOffline(
            @Param("refundNo") String refundNo, @Param("reviewer") long reviewer, @Param("now") LocalDateTime now);

    @Select("SELECT * FROM refund_attempt WHERE refund_no = #{refundNo} ORDER BY seq")
    List<RefundAttemptRow> attemptsOf(@Param("refundNo") String refundNo);

    @Select("SELECT * FROM refund_order WHERE pay_no = #{payNo} ORDER BY id")
    List<RefundOrderRow> refundsOfPay(@Param("payNo") String payNo);

    @Select("""
            <script>SELECT * FROM refund_order WHERE 1 = 1
            <if test='status != null'> AND status = #{status}</if>
            <if test='bizType != null'> AND biz_type = #{bizType}</if>
            <if test='keyword != null'> AND (refund_no = #{keyword} OR pay_no = #{keyword} OR biz_no = #{keyword}
              OR txn_no = #{keyword} OR channel_refund_id = #{keyword})</if>
            ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}</script>
            """)
    List<RefundOrderRow> search(
            @Param("status") String status,
            @Param("bizType") String bizType,
            @Param("keyword") String keyword,
            @Param("limit") int limit,
            @Param("offset") long offset);

    @Select("""
            <script>SELECT COUNT(*) FROM refund_order WHERE 1 = 1
            <if test='status != null'> AND status = #{status}</if>
            <if test='bizType != null'> AND biz_type = #{bizType}</if>
            <if test='keyword != null'> AND (refund_no = #{keyword} OR pay_no = #{keyword} OR biz_no = #{keyword}
              OR txn_no = #{keyword} OR channel_refund_id = #{keyword})</if></script>
            """)
    long count(@Param("status") String status, @Param("bizType") String bizType, @Param("keyword") String keyword);

    /** 人工重试：FAILED 的退款单回到 PROCESSING（尝试次数 + 1）；影响 0 行表示状态已变。 */
    @Update("UPDATE refund_order SET status = 'PROCESSING', fail_code = NULL, finished_at = NULL,"
            + " attempt_count = attempt_count + 1, updated_at = #{now}, version = version + 1"
            + " WHERE refund_no = #{refundNo} AND status = 'FAILED'")
    int reopenOrder(@Param("refundNo") String refundNo, @Param("now") LocalDateTime now);
}
