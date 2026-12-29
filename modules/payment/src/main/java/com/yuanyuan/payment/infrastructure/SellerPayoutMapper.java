package com.yuanyuan.payment.infrastructure;

import com.yuanyuan.payment.infrastructure.SellerPayoutRows.AccountRow;
import com.yuanyuan.payment.infrastructure.SellerPayoutRows.TransferRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 商家收款账户 pay_seller_account 与转账 pay_seller_transfer（iteration-5 #1068）。 */
@Mapper
public interface SellerPayoutMapper {

    @Select("SELECT * FROM pay_seller_account WHERE seller_id = #{sellerId}")
    AccountRow account(@Param("sellerId") long sellerId);

    /** 已有账户时只更新状态，不换账户号。 */
    @Insert("INSERT INTO pay_seller_account (seller_id, provider, channel_account_id, status, requirements, checked_at,"
            + " created_at, updated_at) VALUES (#{a.sellerId}, #{a.provider}, #{a.channelAccountId}, #{a.status},"
            + " #{a.requirements}, #{a.checkedAt}, #{a.checkedAt}, #{a.checkedAt})"
            + " ON DUPLICATE KEY UPDATE status = VALUES(status), requirements = VALUES(requirements),"
            + " checked_at = VALUES(checked_at), updated_at = VALUES(updated_at)")
    int saveAccount(@Param("a") AccountRow row);

    @Insert("INSERT IGNORE INTO pay_seller_transfer (id, transfer_no, kind, request_no, biz_no, seller_id, provider,"
            + " channel_account_id, source_channel_id, amount, currency, status, created_by, created_at, updated_at)"
            + " VALUES (#{t.id}, #{t.transferNo}, #{t.kind}, #{t.requestNo}, #{t.bizNo}, #{t.sellerId}, #{t.provider},"
            + " #{t.channelAccountId}, #{t.sourceChannelId}, #{t.amount}, #{t.currency}, 'PENDING', #{t.createdBy},"
            + " #{t.createdAt}, #{t.createdAt})")
    int insertTransfer(@Param("t") TransferRow row);

    @Select("SELECT * FROM pay_seller_transfer WHERE kind = #{kind} AND request_no = #{requestNo}")
    TransferRow transfer(@Param("kind") String kind, @Param("requestNo") String requestNo);

    @Select("SELECT * FROM pay_seller_transfer WHERE kind = 'TRANSFER' AND request_no = #{billNo} FOR UPDATE")
    TransferRow lockTransfer(@Param("billNo") String billNo);

    /** 该结算单已撤回与撤回中的合计（不含 excludeRequestNo 自己与已失败的）。 */
    @Select("SELECT COALESCE(SUM(amount), 0) FROM pay_seller_transfer WHERE kind = 'REVERSAL' AND biz_no = #{billNo}"
            + " AND status <> 'FAILED' AND request_no <> #{excludeRequestNo}")
    BigDecimal reversed(@Param("billNo") String billNo, @Param("excludeRequestNo") String excludeRequestNo);

    /** 占住再发：被拒的重新进入处理中；影响 0 行说明已完成或别处正在发。 */
    @Update("UPDATE pay_seller_transfer SET status = 'PENDING', sends = sends + 1, lease_until = #{leaseUntil},"
            + " fail_code = NULL, updated_at = #{now} WHERE id = #{id} AND status IN ('PENDING', 'FAILED')"
            + " AND (lease_until IS NULL OR lease_until < #{now})")
    int claim(@Param("id") long id, @Param("leaseUntil") LocalDateTime leaseUntil, @Param("now") LocalDateTime now);

    @Update("UPDATE pay_seller_transfer SET status = 'DONE', channel_id = #{channelId}, lease_until = NULL,"
            + " finished_at = #{now}, updated_at = #{now} WHERE id = #{id} AND status = 'PENDING'")
    int done(@Param("id") long id, @Param("channelId") String channelId, @Param("now") LocalDateTime now);

    @Update("UPDATE pay_seller_transfer SET status = 'FAILED', fail_code = #{code}, attempt = attempt + 1,"
            + " lease_until = NULL, updated_at = #{now} WHERE id = #{id} AND status = 'PENDING'")
    int failed(@Param("id") long id, @Param("code") String code, @Param("now") LocalDateTime now);

    /** 结果未知：放开租约，等下次重发。 */
    @Update("UPDATE pay_seller_transfer SET lease_until = NULL, updated_at = #{now} WHERE id = #{id}"
            + " AND status = 'PENDING'")
    int release(@Param("id") long id, @Param("now") LocalDateTime now);

    /** 分账还没完成：放开租约并记下原因，仍是处理中（钱可能已动了一部分，不能退回重来）。 */
    @Update("UPDATE pay_seller_transfer SET lease_until = NULL, fail_code = #{code}, updated_at = #{now}"
            + " WHERE id = #{id} AND status = 'PENDING'")
    int stillPending(@Param("id") long id, @Param("code") String code, @Param("now") LocalDateTime now);

    @Select("SELECT * FROM pay_seller_transfer WHERE kind = 'REVERSAL' AND status = 'PENDING'"
            + " AND updated_at < #{before} ORDER BY id LIMIT 100")
    List<TransferRow> pendingReversals(@Param("before") LocalDateTime before);

    @Select("SELECT * FROM pay_seller_transfer WHERE seller_id = #{sellerId} ORDER BY id DESC LIMIT #{limit}")
    List<TransferRow> transfers(@Param("sellerId") long sellerId, @Param("limit") int limit);
}
