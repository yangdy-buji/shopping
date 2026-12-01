package com.yuanyuan.payment.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;

/**
 * 管理后台“支付与退款”（管理后台 #12；支付“服务接口”PaymentAdminApi 的 searchPayOrders / retryRefund / 线下退款部分，切片 P A17，
 * 变更 iteration-4 #361、#362）。调用方：web-admin（资金类操作的审计由 web-admin 在调用后记录：支付模块不依赖 user）。
 *
 * <p>拒付部分在 {@link PaymentAdminApi}，退款异常在 {@link RefundExceptionAdminApi}，对账差异在 {@code ReconcileAdminApi}。
 *
 * <p>线下退款（支票或银行转账）：设计为发起 → 复核 → 登记结果三步，实现合并为两步（与接受拒付 #42 同口径）——财务完成线下打款后登记渠道与支票号 / 转账流水号
 * （FAILED → OFFLINE_PENDING，重新预留可退余额），另一人复核（复核人 ≠ 发起人）：通过 → OFFLINE_DONE，记 REFUND 资金流水（provider = offline，
 * 账本贷 PLATFORM_BANK）并发 RefundSucceeded(method = OFFLINE)；驳回 → 释放预留回到 FAILED。
 */
public interface PaymentOpsAdminApi {

    /** 线下退款资金流水的 provider（账本贷 PLATFORM_BANK，日对账不参与）。 */
    String OFFLINE_PROVIDER = "offline";

    /**
     * 支付单搜索。keyword 可为支付单号、父单号、支付尝试流水号、渠道 PaymentIntent / Charge ID。
     *
     * @param status WAIT_PAY / PAID / CLOSED，空 = 全部
     */
    PageResult<PayOrderRowView> searchPayOrders(PayOrderSearchQuery q);

    /** 支付单详情：支付尝试、资金流水、退款单。 @throws com.yuanyuan.common.BizException PAY_ORDER_NOT_FOUND */
    PayOrderDetailView getPayOrder(String payNo);

    /** 退款单搜索。keyword 可为退款单号、支付单号、业务单号（售后单号 / 交易流水号 / 改地址变更单号）、交易流水号、渠道退款 ID。 */
    PageResult<RefundRowView> searchRefunds(RefundSearchQuery q);

    /** 退款单详情（含每次渠道尝试与线下退款登记）。 @throws com.yuanyuan.common.BizException PAY_REFUND_NOT_FOUND */
    RefundDetailView getRefund(String refundNo);

    /**
     * 退款失败重试（全平台唯一重试入口，转调 {@link PaymentApi#retryRefund}）：FAILED 的退款单新建渠道尝试；
     * 其他状态抛 PAY_REFUND_STATE（后台按钮只在 FAILED 时出现）。
     */
    RefundDetailView retryRefund(String refundNo, long operatorId);

    /**
     * 登记线下退款（FAILED → OFFLINE_PENDING），重新预留可退余额。
     *
     * @throws com.yuanyuan.common.BizException PAY_REFUND_STATE（非 FAILED）、PAY_OFFLINE_REFUND_INVALID（渠道或流水号缺失）、
     *     PAY_REFUND_EXCEEDED / PAY_REFUND_ON_HOLD（可退余额不足或拒付中）
     */
    RefundDetailView requestOfflineRefund(OfflineRefundCommand cmd);

    /**
     * 复核线下退款：approved = true → OFFLINE_DONE + REFUND 流水 + RefundSucceeded(OFFLINE)；false → 释放预留回到 FAILED。
     *
     * @throws com.yuanyuan.common.BizException PAY_REVIEW_REQUIRED（复核人 = 发起人）、PAY_REFUND_STATE（非 OFFLINE_PENDING）
     */
    RefundDetailView reviewOfflineRefund(String refundNo, boolean approved, long reviewerId);

    /** 待办计数（工作台与菜单角标）：失败待处理的退款、待复核的线下退款。 */
    OpsCounts counts();

    /** @param from 创建时间下界（含），to 上界（不含），UTC */
    record PayOrderSearchQuery(String keyword, String status, Instant from, Instant to, PageQuery page) {}

    /** @param status PROCESSING / SUCCEEDED / FAILED / OFFLINE_PENDING / OFFLINE_DONE，空 = 全部 */
    record RefundSearchQuery(String keyword, String status, String bizType, PageQuery page) {}

    /**
     * @param channel CHECK / BANK_TRANSFER
     * @param offlineRef 支票号或转账流水号（不填账号、收款人等个人信息）
     */
    record OfflineRefundCommand(String refundNo, String channel, String offlineRef, String remark, long operatorId) {}

    record OpsCounts(long failedRefunds, long offlinePending) {}

    record PayOrderRowView(
            String payNo,
            String parentOrderNo,
            String status,
            Money amount,
            Money paidAmount,
            Money refundedAmount,
            String paidTxnNo,
            int attemptCount,
            Instant createdAt,
            Instant paidAt,
            Instant closedAt) {}

    /** @param cardLast4 只有尾号与品牌，不含完整卡号 */
    record TxnRowView(
            String txnNo,
            String provider,
            String method,
            String status,
            Money amount,
            Money refundedAmount,
            Money refundingAmount,
            Money disputeLostAmount,
            boolean refundHold,
            String cardBrand,
            String cardLast4,
            String failCode,
            String channelFailCode,
            String channelPaymentId,
            String channelChargeId,
            boolean savedMethod,
            Instant createdAt,
            Instant succeededAt,
            CardChecksView cardChecks) {

        /** 卡校验结果加入前（变更 iteration-5 #805）的构造器，保持源码兼容。 */
        public TxnRowView(
                String txnNo,
                String provider,
                String method,
                String status,
                Money amount,
                Money refundedAmount,
                Money refundingAmount,
                Money disputeLostAmount,
                boolean refundHold,
                String cardBrand,
                String cardLast4,
                String failCode,
                String channelFailCode,
                String channelPaymentId,
                String channelChargeId,
                boolean savedMethod,
                Instant createdAt,
                Instant succeededAt) {
            this(
                    txnNo,
                    provider,
                    method,
                    status,
                    amount,
                    refundedAmount,
                    refundingAmount,
                    disputeLostAmount,
                    refundHold,
                    cardBrand,
                    cardLast4,
                    failCode,
                    channelFailCode,
                    channelPaymentId,
                    channelChargeId,
                    savedMethod,
                    createdAt,
                    succeededAt,
                    null);
        }
    }

    /**
     * 卡校验结果（变更 iteration-5 #805）：单项 MATCH / PARTIAL / NO_MATCH / UNAVAILABLE / UNCHECKED；3DS AUTHENTICATED / ATTEMPTED / FAILED /
     * NOT_PERFORMED；原始码供申诉原样引用。不含卡号与安全码。没有记录（历史尝试、PayPal 钱包、零元单）时整个为空。
     *
     * @param charge 所属渠道扣款（Stripe charge / PayPal capture）
     * @param liabilityShift 3DS 是否责任转移（Stripe 按 result 推导）
     */
    record CardChecksView(
            String charge,
            String avs,
            String addressLine,
            String postalCode,
            String avsRaw,
            String cvc,
            String cvcRaw,
            String threeDs,
            Boolean liabilityShift,
            String threeDsVersion,
            String threeDsRaw,
            String riskLevel,
            Integer riskScore,
            Instant recordedAt) {}

    /** @param type COLLECT / REFUND / FEE / DISPUTE / DISPUTE_REVERSAL / PAYOUT；direction 1 流入、-1 流出 */
    record FlowView(
            String flowNo,
            String type,
            int direction,
            Money amount,
            String provider,
            String channelRef,
            String bizNo,
            boolean reconciled,
            Instant occurredAt) {}

    record PayOrderDetailView(
            PayOrderRowView order, List<TxnRowView> transactions, List<FlowView> flows, List<RefundRowView> refunds) {}

    record RefundRowView(
            String refundNo,
            String payNo,
            String txnNo,
            String bizType,
            String bizNo,
            Money amount,
            String provider,
            String method,
            String status,
            String failCode,
            int attemptCount,
            String channelRefundId,
            Instant createdAt,
            Instant finishedAt) {}

    /** @param status PROCESSING / SUCCEEDED / FAILED */
    record RefundAttemptView(
            String attemptNo,
            int seq,
            String status,
            String channelRefundId,
            String failCode,
            boolean permanentFailure,
            int retryCount,
            Instant nextRetryAt,
            Long operatorId,
            Instant createdAt,
            Instant updatedAt) {}

    record OfflineRefundView(
            String channel,
            String offlineRef,
            String remark,
            Long requestedBy,
            Instant requestedAt,
            Long approvedBy,
            Instant reviewedAt) {}

    /**
     * @param reason 退款原因（内部）
     * @param allowedActions 当前可执行：RETRY / OFFLINE_REQUEST（FAILED 时）、OFFLINE_REVIEW（OFFLINE_PENDING 时）
     */
    record RefundDetailView(
            RefundRowView refund,
            String parentOrderNo,
            String reason,
            List<RefundAttemptView> attempts,
            OfflineRefundView offline,
            List<String> allowedActions) {}
}
