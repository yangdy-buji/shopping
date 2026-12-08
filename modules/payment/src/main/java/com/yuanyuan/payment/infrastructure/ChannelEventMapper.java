package com.yuanyuan.payment.infrastructure;

import com.yuanyuan.payment.infrastructure.RefundRows.ChannelEventRow;
import com.yuanyuan.payment.infrastructure.RefundRows.PayFlowRow;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 已消费渠道事件（(provider, event_id) 去重，webhook 与补拉共用）与资金流水（(provider, channel_ref, type) 唯一）。 */
@Mapper
public interface ChannelEventMapper {

    @Insert("INSERT IGNORE INTO channel_event (id, provider, event_id, event_type, raw_type, payload, process_status,"
            + " retry_count, received_at) VALUES (#{e.id}, #{e.provider}, #{e.eventId}, #{e.eventType}, #{e.rawType},"
            + " #{e.payload}, 'PENDING', 0, #{e.receivedAt})")
    int insertIgnore(@Param("e") ChannelEventRow row);

    @Select("SELECT * FROM channel_event WHERE id = #{id} FOR UPDATE")
    ChannelEventRow lock(@Param("id") long id);

    @Update("UPDATE channel_event SET process_status = #{status}, process_note = #{note}, processed_at = #{now},"
            + " retry_count = retry_count + #{retryInc} WHERE id = #{id}")
    int markProcessed(
            @Param("id") long id,
            @Param("status") String status,
            @Param("note") String note,
            @Param("retryInc") int retryInc,
            @Param("now") LocalDateTime now);

    /** 重试：FAILED（如事件先于本地记录渠道单号到达）与进程中断遗留的 PENDING。 */
    @Select("SELECT * FROM channel_event WHERE ((process_status = 'FAILED' AND retry_count < #{maxRetry})"
            + " OR (process_status = 'PENDING' AND received_at < #{pendingBefore})) ORDER BY id LIMIT #{limit}")
    List<ChannelEventRow> findRetryable(
            @Param("maxRetry") int maxRetry,
            @Param("pendingBefore") LocalDateTime pendingBefore,
            @Param("limit") int limit);

    /** 到期删除已终结的渠道事件（变更 iteration-5 #842，ChannelEventRetentionJob）：FAILED、AMOUNT_MISMATCH、PENDING 不删。 */
    @Delete(
            "DELETE FROM channel_event WHERE process_status IN ('DONE', 'IGNORED') AND received_at < #{cutoff} LIMIT #{limit}")
    int deleteSettledBefore(@Param("cutoff") LocalDateTime cutoff, @Param("limit") int limit);

    /** 到期删除重试已用尽的 FAILED 渠道事件（变更 iteration-5 #842）：保留期更长，留给运营排查；还能重试的不删。 */
    @Delete("DELETE FROM channel_event WHERE process_status = 'FAILED' AND retry_count >= #{maxRetry}"
            + " AND received_at < #{cutoff} LIMIT #{limit}")
    int deleteExhaustedFailedBefore(
            @Param("cutoff") LocalDateTime cutoff, @Param("maxRetry") int maxRetry, @Param("limit") int limit);

    @Insert("INSERT IGNORE INTO pay_flow (id, flow_no, type, direction, amount, currency, provider, channel_ref,"
            + " balance_txn_id, pay_no, biz_no, reconciled, occurred_at, created_at) VALUES (#{f.id}, #{f.flowNo}, #{f.type},"
            + " #{f.direction}, #{f.amount}, #{f.currency}, #{f.provider}, #{f.channelRef}, #{f.balanceTxnId}, #{f.payNo},"
            + " #{f.bizNo}, 0, #{f.occurredAt}, #{f.createdAt})")
    int insertFlowIgnore(@Param("f") PayFlowRow row);

    @Select("SELECT * FROM pay_flow WHERE pay_no = #{payNo} ORDER BY id")
    List<PayFlowRow> flowsByPayNo(@Param("payNo") String payNo);
}
