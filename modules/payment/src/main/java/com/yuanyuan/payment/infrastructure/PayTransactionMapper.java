package com.yuanyuan.payment.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 支付尝试。状态机（设计 TxnStatus）：CREATED → PROCESSING → SUCCEEDED / FAILED / CANCELED；FAILED 的尝试可复用（换卡再确认，回到 PROCESSING）；
 * 已 SUCCEEDED 不再迁移。所有迁移以 WHERE status IN (...) AND version 条件更新，乱序、重复的渠道事件影响 0 行即忽略。
 */
@Mapper
public interface PayTransactionMapper extends BaseMapper<PayTransactionRow> {

    @Select("SELECT * FROM pay_transaction WHERE txn_no = #{txnNo}")
    PayTransactionRow findByTxnNo(@Param("txnNo") String txnNo);

    @Select("SELECT * FROM pay_transaction WHERE txn_no = #{txnNo} FOR UPDATE")
    PayTransactionRow lockByTxnNo(@Param("txnNo") String txnNo);

    @Select("SELECT * FROM pay_transaction WHERE pay_no = #{payNo} ORDER BY id")
    List<PayTransactionRow> listByPayNo(@Param("payNo") String payNo);

    @Select("SELECT * FROM pay_transaction WHERE provider = #{provider} AND channel_payment_id = #{id}")
    PayTransactionRow findByChannelPayment(@Param("provider") String provider, @Param("id") String channelPaymentId);

    @Select("SELECT * FROM pay_transaction WHERE provider = #{provider} AND channel_charge_id = #{id} LIMIT 1")
    PayTransactionRow findByCharge(@Param("provider") String provider, @Param("id") String chargeId);

    /**
     * 记下收款连接（平台 SPI 计划 M5）：只写空值行，不改 version / updated_at（副本列，不参与并发判定）。
     */
    @Update("UPDATE pay_transaction SET connection_id = #{connectionId} WHERE txn_no = #{txnNo} AND connection_id = ''")
    int recordConnection(@Param("txnNo") String txnNo, @Param("connectionId") String connectionId);

    /** 绑定渠道支付单与前端动作（类型为空即 CLIENT_SECRET；中国站 cn-#29 加类型）。 */
    @Update("UPDATE pay_transaction SET channel_payment_id = #{channelPaymentId}, client_secret_enc = #{secret},"
            + " front_action_type = #{actionType}, updated_at = #{now}, version = version + 1"
            + " WHERE txn_no = #{txnNo} AND status = 'CREATED'")
    int bindChannelPayment(
            @Param("txnNo") String txnNo,
            @Param("channelPaymentId") String channelPaymentId,
            @Param("actionType") String frontActionType,
            @Param("secret") String clientSecretEnc,
            @Param("now") LocalDateTime now);

    /**
     * PayPal（迭代 5 切片 5E）：把已批准的渠道订单绑定到尚未绑定（或已绑定同一订单）的 CREATED 尝试；同一渠道订单只能绑定一笔尝试
     * （uk_channel_payment）。
     */
    @Update(
            "UPDATE pay_transaction SET channel_payment_id = #{channelPaymentId}, updated_at = #{now}, version = version + 1"
                    + " WHERE txn_no = #{txnNo} AND status = 'CREATED'"
                    + " AND (channel_payment_id IS NULL OR channel_payment_id = #{channelPaymentId})")
    int bindWalletOrder(
            @Param("txnNo") String txnNo,
            @Param("channelPaymentId") String channelPaymentId,
            @Param("now") LocalDateTime now);

    @Update("UPDATE pay_transaction SET method = #{method}, card_fingerprint = #{identity}, card_brand = #{brand},"
            + " card_last4 = #{last4}, updated_at = #{now}, version = version + 1"
            + " WHERE txn_no = #{txnNo} AND status IN ('CREATED', 'FAILED')")
    int updatePaymentMethod(
            @Param("txnNo") String txnNo,
            @Param("method") String method,
            @Param("identity") String identity,
            @Param("brand") String brand,
            @Param("last4") String last4,
            @Param("now") LocalDateTime now);

    /** 提交确认：CREATED / FAILED（复用）→ PROCESSING，记录确认令牌哈希与提交时间。 */
    @Update("UPDATE pay_transaction SET status = 'PROCESSING', confirm_token_hash = #{tokenHash},"
            + " confirm_submitted_at = #{now}, fail_code = NULL, channel_fail_code = NULL, client_ip = #{ip},"
            + " session_id = #{sessionId}, updated_at = #{now}, version = version + 1"
            + " WHERE txn_no = #{txnNo} AND status IN ('CREATED', 'FAILED')")
    int markConfirmSubmitted(
            @Param("txnNo") String txnNo,
            @Param("tokenHash") String tokenHash,
            @Param("ip") String ip,
            @Param("sessionId") String sessionId,
            @Param("now") LocalDateTime now);

    /** 撤回提交确认：请求确定没发给渠道（熔断挡下）。只撤回本次提交（同一令牌哈希且仍在处理中），回到可直接重试的 CREATED，不计付款失败。 */
    @Update("UPDATE pay_transaction SET status = 'CREATED', confirm_submitted_at = NULL, updated_at = #{now},"
            + " version = version + 1 WHERE txn_no = #{txnNo} AND status = 'PROCESSING'"
            + " AND confirm_token_hash = #{tokenHash}")
    int revertConfirmSubmitted(
            @Param("txnNo") String txnNo, @Param("tokenHash") String tokenHash, @Param("now") LocalDateTime now);

    /** 本次提交（同一令牌哈希）的同步结果是失败，但尝试已被迟到的旧失败事件置为 FAILED：换成本次的失败原因（变更 iteration-5 #1021）。 */
    @Update("UPDATE pay_transaction SET fail_code = #{failCode}, channel_fail_code = #{channelFailCode},"
            + " updated_at = #{now}, version = version + 1 WHERE txn_no = #{txnNo} AND status = 'FAILED'"
            + " AND confirm_token_hash = #{tokenHash}")
    int replaceFailure(
            @Param("txnNo") String txnNo,
            @Param("tokenHash") String tokenHash,
            @Param("failCode") String failCode,
            @Param("channelFailCode") String channelFailCode,
            @Param("now") LocalDateTime now);

    /** 本次提交（同一令牌哈希）的同步结果是处理中 / 3DS，但尝试已被迟到的旧失败事件置为 FAILED：恢复处理中（变更 iteration-5 #1021）。 */
    @Update("UPDATE pay_transaction SET status = 'PROCESSING', fail_code = NULL, channel_fail_code = NULL,"
            + " updated_at = #{now}, version = version + 1 WHERE txn_no = #{txnNo} AND status = 'FAILED'"
            + " AND confirm_token_hash = #{tokenHash}")
    int resumeProcessing(
            @Param("txnNo") String txnNo, @Param("tokenHash") String tokenHash, @Param("now") LocalDateTime now);

    @Update("UPDATE pay_transaction SET status = 'PROCESSING', updated_at = #{now}, version = version + 1"
            + " WHERE id = #{id} AND version = #{version} AND status = 'CREATED'")
    int markProcessing(@Param("id") long id, @Param("version") int version, @Param("now") LocalDateTime now);

    @Update(
            "UPDATE pay_transaction SET status = 'SUCCEEDED', channel_charge_id = COALESCE(#{chargeId}, channel_charge_id),"
                    + " balance_txn_id = COALESCE(#{balanceTxnId}, balance_txn_id), fail_code = NULL, succeeded_at = #{now},"
                    + " updated_at = #{now}, version = version + 1"
                    + " WHERE id = #{id} AND version = #{version} AND status <> 'SUCCEEDED'")
    int markSucceeded(
            @Param("id") long id,
            @Param("version") int version,
            @Param("chargeId") String chargeId,
            @Param("balanceTxnId") String balanceTxnId,
            @Param("now") LocalDateTime now);

    @Update(
            "UPDATE pay_transaction SET status = 'FAILED', fail_code = #{failCode}, channel_fail_code = #{channelFailCode},"
                    + " updated_at = #{now}, version = version + 1"
                    + " WHERE id = #{id} AND version = #{version} AND status IN ('CREATED', 'PROCESSING')")
    int markFailed(
            @Param("id") long id,
            @Param("version") int version,
            @Param("failCode") String failCode,
            @Param("channelFailCode") String channelFailCode,
            @Param("now") LocalDateTime now);

    /** 风控拦截：未扣款的尝试（含复用中的 FAILED）置 FAILED(RISK_BLOCKED)，之后不再复用。 */
    @Update("UPDATE pay_transaction SET status = 'FAILED', fail_code = 'RISK_BLOCKED', updated_at = #{now},"
            + " version = version + 1 WHERE id = #{id} AND version = #{version} AND status IN ('CREATED', 'FAILED')")
    int markRiskBlocked(@Param("id") long id, @Param("version") int version, @Param("now") LocalDateTime now);

    @Update("UPDATE pay_transaction SET status = 'CANCELED', updated_at = #{now}, version = version + 1"
            + " WHERE id = #{id} AND version = #{version} AND status IN ('CREATED', 'PROCESSING', 'FAILED')")
    int markCanceled(@Param("id") long id, @Param("version") int version, @Param("now") LocalDateTime now);

    /**
     * 取消还没绑定渠道支付单的尝试（关单用，变更 iteration-5 #840）：不看版本、只在仍未绑定时取消。发起支付刚绑定渠道单时影响 0 行，
     * 由关单按渠道状态处理，不会把买家手上可付的尝试取消掉。
     */
    @Update(
            "UPDATE pay_transaction SET status = 'CANCELED', updated_at = #{now}, version = version + 1"
                    + " WHERE txn_no = #{txnNo} AND channel_payment_id IS NULL AND status IN ('CREATED', 'PROCESSING', 'FAILED')")
    int markCanceledIfUnbound(@Param("txnNo") String txnNo, @Param("now") LocalDateTime now);

    /**
     * 建渠道单期间尝试已被取消时，仍把渠道单号记到这条尝试上（变更 iteration-5 #840）：撤单失败或渠道单建出即已扣款时，
     * 回调与查询按渠道单号能找到它，到账按“关闭后到账 / 重复支付”自动退款。不改状态。
     */
    @Update(
            "UPDATE pay_transaction SET channel_payment_id = #{channelPaymentId}, updated_at = #{now}, version = version + 1"
                    + " WHERE txn_no = #{txnNo} AND channel_payment_id IS NULL")
    int recordAbandonedChannelPayment(
            @Param("txnNo") String txnNo,
            @Param("channelPaymentId") String channelPaymentId,
            @Param("now") LocalDateTime now);

    /** 退款预留：可退 = 实收 − 已退 − 退款中 − 拒付已扣回；拒付中（refund_hold）不允许。影响 0 行即超额或暂停。 */
    @Update("UPDATE pay_transaction SET refunding_amount = refunding_amount + #{amount}, updated_at = #{now},"
            + " version = version + 1 WHERE txn_no = #{txnNo} AND status = 'SUCCEEDED' AND refund_hold = 0"
            + " AND amount - refunded_amount - refunding_amount - dispute_lost_amount >= #{amount}")
    int reserveRefund(
            @Param("txnNo") String txnNo, @Param("amount") BigDecimal amount, @Param("now") LocalDateTime now);

    @Update(
            "UPDATE pay_transaction SET refunding_amount = refunding_amount - #{amount}, refunded_amount = refunded_amount"
                    + " + #{amount}, updated_at = #{now}, version = version + 1 WHERE txn_no = #{txnNo}"
                    + " AND refunding_amount >= #{amount}")
    int confirmRefund(
            @Param("txnNo") String txnNo, @Param("amount") BigDecimal amount, @Param("now") LocalDateTime now);

    @Update("UPDATE pay_transaction SET refunding_amount = refunding_amount - #{amount}, updated_at = #{now},"
            + " version = version + 1 WHERE txn_no = #{txnNo} AND refunding_amount >= #{amount}")
    int releaseRefund(
            @Param("txnNo") String txnNo, @Param("amount") BigDecimal amount, @Param("now") LocalDateTime now);

    /** 支付单名下仍被拒付暂停退款的交易数。 */
    @Select("SELECT COUNT(*) FROM pay_transaction WHERE pay_no = #{payNo} AND refund_hold = 1")
    int countRefundHoldByPay(@Param("payNo") String payNo);

    /** 拒付暂停 / 解除新退款（迭代 4）。 */
    @Update("UPDATE pay_transaction SET refund_hold = #{hold}, updated_at = #{now}, version = version + 1"
            + " WHERE txn_no = #{txnNo} AND refund_hold <> #{hold}")
    int setRefundHold(@Param("txnNo") String txnNo, @Param("hold") int hold, @Param("now") LocalDateTime now);

    /** 拒付败诉或接受：累加被扣回金额（之后不可再退，迭代 4）。 */
    @Update("UPDATE pay_transaction SET dispute_lost_amount = dispute_lost_amount + #{amount}, updated_at = #{now},"
            + " version = version + 1 WHERE txn_no = #{txnNo}")
    int addDisputeLost(
            @Param("txnNo") String txnNo, @Param("amount") BigDecimal amount, @Param("now") LocalDateTime now);

    /**
     * 兜底查询后仍处理中（或微信尝试仍未支付）：只刷新 updated_at（不改 version，不与状态迁移的条件更新冲突），让该尝试排到兜底查询队尾。
     */
    @Update(
            "UPDATE pay_transaction SET updated_at = #{now} WHERE id = #{id} AND (status = 'PROCESSING'"
                    + " OR (status = 'CREATED' AND front_action_type IN ('WECHAT_JSAPI', 'QR_CODE', 'APP_PARAMS', 'REDIRECT_URL')))")
    int touchProcessing(@Param("id") long id, @Param("now") LocalDateTime now);

    /**
     * 兜底查询：处理中超过阈值，或已提交确认仍为 CREATED 超过阈值，或已下发微信 / 扫码 / 支付宝跳转类前端动作（没有服务端确认，cn-#31、#32；
     * PayPal 的尝试不记 REDIRECT_URL，不会选中）仍为 CREATED
     * 且上次查询（updated_at）超过阈值——回调丢失时据此按渠道状态推进，不让收了钱的单到期关闭。
     */
    @Select("SELECT * FROM pay_transaction WHERE (status = 'PROCESSING' AND updated_at < #{before})"
            + " OR (status = 'CREATED' AND confirm_submitted_at IS NOT NULL AND confirm_submitted_at < #{before})"
            + " OR (status = 'CREATED' AND confirm_submitted_at IS NULL AND channel_payment_id IS NOT NULL"
            + " AND front_action_type IN ('WECHAT_JSAPI', 'QR_CODE', 'APP_PARAMS', 'REDIRECT_URL') AND updated_at < #{before})"
            + " ORDER BY id LIMIT #{limit}")
    List<PayTransactionRow> findStale(@Param("before") LocalDateTime before, @Param("limit") int limit);
    /**
     * 写卡校验结果（变更 iteration-5 #805）：调用方按 {@code CardCheckRules.merge} 算好合并值；以读到的 card_checks_at 做乐观并发
     * （并发写入影响 0 行即放弃，由下一次写入再合并）。不改 version 与 updated_at，不与状态迁移、退款的条件更新冲突。
     */
    @Update(
            "UPDATE pay_transaction SET card_checks_charge = #{v.charge}, avs_check = #{v.avs}, avs_line1_check = #{v.addressLine},"
                    + " avs_postal_check = #{v.postalCode}, avs_raw = #{v.avsRaw}, cvc_check = #{v.cvc}, cvc_raw = #{v.cvcRaw},"
                    + " three_ds_result = #{v.threeDs}, three_ds_liability_shift = #{v.liabilityShift}, three_ds_version = #{v.threeDsVersion},"
                    + " three_ds_raw = #{v.threeDsRaw}, channel_risk_level = #{v.riskLevel}, channel_risk_score = #{v.riskScore},"
                    + " card_checks_at = #{now} WHERE txn_no = #{txnNo} AND card_checks_at <=> #{prevAt,jdbcType=TIMESTAMP}")
    int writeCardChecks(
            @Param("txnNo") String txnNo,
            @Param("v") com.yuanyuan.payment.domain.CardCheckRules.Values values,
            @Param("prevAt") LocalDateTime prevAt,
            @Param("now") LocalDateTime now);
}
