package com.yuanyuan.trade.api;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.paytoken.PayableToken;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * 买家订单（交易“服务接口”BuyerOrderApi；调用方 web-buyer，userId 由接口层从登录态填入）。订单不属于该用户时 TRADE_ORDER_NOT_FOUND。
 *
 * <p>迭代 2：list、detail、cancel（仅待支付）、checkPayable。迭代 3：cancel 扩展到付款后（签名不变）、改地址 previewAddressChange / changeAddress
 * （实现随切片 4，变更 iteration-3 #23）；rebuy、receipt 未排入迭代 3。
 */
public interface BuyerOrderApi {

    /** 子单卡片列表（按创建时间倒序）。 */
    PageResult<OrderCardView> list(long userId, BuyerOrderTab tab, PageQuery page);

    /**
     * 各页签的子单数量（小程序个人中心角标与订单列表页签，cn-#56）：判定与 {@link #list} 的页签同一套条件，售后页签与状态页签可以重叠。
     */
    default OrderCounts counts(long userId) {
        return OrderCounts.EMPTY;
    }

    /**
     * 子单数；aftersale 为有售后或退款记录的子单数（与 {@link BuyerOrderTab#AFTERSALE} 相同，含已处理完的）。
     *
     * @param aftersaleInProgress 其中还在处理的（售后处理中或取消处理中），个人中心“退款/售后”角标用（cn-#130）
     */
    record OrderCounts(
            long waitPay, long waitShip, long shipped, long completed, long aftersale, long aftersaleInProgress) {
        public static final OrderCounts EMPTY = new OrderCounts(0, 0, 0, 0, 0, 0);
    }

    /** 子单详情，含 actions。 */
    OrderDetailView detail(long userId, String orderNo);

    /**
     * 子单是否属于该买家：不存在或不属于本人抛 TRADE_ORDER_NOT_FOUND（与 {@link #detail} 同一判定）。
     * 物流轨迹、延迟通知等不经交易取数的买家接口先调它，越权与不存在的订单统一 404（staging 走查 SEC2-1，变更 iteration-5 #792）。
     */
    default void requireOwned(long userId, String orderNo) {
        detail(userId, orderNo);
    }

    /**
     * 父单下全部子单号（按子单号升序，不含买家已删除的）：父单不存在或不属于该买家抛 TRADE_ORDER_NOT_FOUND（与 {@link #checkPayable} 同一判定）。
     * 支付结果页按它取子单，不再翻买家订单列表（全局 review 2026-12-13，变更 iteration-5 #1001）。
     */
    List<String> subOrderNos(long userId, String parentOrderNo);

    /**
     * 取消。待支付：先调支付 tryClose，CLOSABLE 则按父单关闭全部子单、释放库存与营销占用、发 OrderClosed（reason = BUYER_CANCEL）；
     * PAYING 抛 TRADE_PAYMENT_IN_PROGRESS。已付款未出库（迭代 3）：冷静期内发 OrderCancelRequested（BUYER_CANCEL_IN_COOLING，售后免审拦截后立即退款），
     * 冷静期后发 OrderCancelRequested（BUYER_CANCEL_REQUEST，拦截成功才退款，失败转退货并告知）；已有包裹出库抛 TRADE_CANCEL_NOT_ALLOWED。
     * 部分商品取消一期不支持。幂等：订单号 + 状态（已关闭或已有取消请求直接返回）。
     */
    void cancel(long userId, String orderNo, String reason);

    /**
     * 确认收货（中国站 §5.11 第 3 条，C4-1a，cn-#40）：先过 OrderActionPolicy（CONFIRM_RECEIPT：已发货、无暂停原因），再把子单 SHIPPED → COMPLETED
     * （complete_type BUYER_CONFIRMED）并发 OrderCompleted。已完成的直接返回（幂等）；暂停中或订单已变化抛 TRADE_ACTION_NOT_ALLOWED。
     */
    void confirmReceipt(long userId, String orderNo);

    /**
     * 买家删除订单（变更 iteration-5 #1057）：先过 OrderActionPolicy（DELETE：已完成或已取消，没有处理中的售后与拒付），再写 buyer_deleted_at。
     * 只对买家隐藏：本接口的 list / counts / detail / requireOwned 等不再返回该子单，订单数据、后台、客服、财务与对账不变；一期不能恢复。
     * 幂等：已删除的直接返回首次删除时间。不满足条件抛 TRADE_ACTION_NOT_ALLOWED。
     */
    DeletedOrderView delete(long userId, String orderNo);

    record DeletedOrderView(String orderNo, Instant deletedAt) {}

    /**
     * 按父单删除（买家端把同一父单的子单合并成一张卡，一次删掉整张卡，变更 iteration-5 #1057）：逐个子单按 {@link #delete} 的规则判定，
     * 能删的删掉，还不能删的（未完成、售后或拒付处理中）保留并在 remainingOrderNos 返回。一个都没删掉时抛第一个子单的不可删原因。
     * 幂等：之前已删除的子单也算在 deletedOrderNos 里。父单不存在或不属于该买家抛 TRADE_ORDER_NOT_FOUND。
     */
    DeletedParentOrderView deleteByParent(long userId, String parentOrderNo);

    /** 子单号均按下单顺序；remainingOrderNos 为空表示整张卡已删除。 */
    record DeletedParentOrderView(String parentOrderNo, List<String> deletedOrderNos, List<String> remainingOrderNos) {}

    /** 给定子单号中该买家已删除的（发票、待评价等不经交易取数的买家列表据此过滤）。 */
    default Set<String> deletedOrderNos(long userId, Collection<String> orderNos) {
        return Set.of();
    }

    /** 该买家已删除的订单抛 TRADE_ORDER_NOT_FOUND；其他情况（含不存在、不属于本人）放行，由各接口按自己的规则判定。 */
    default void requireNotDeleted(long userId, String orderNo) {
        if (orderNo != null && deletedOrderNos(userId, List.of(orderNo)).contains(orderNo)) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
    }

    /** 同 {@link #detail}，但含买家已删除的：客服工单、已有售后单等不受删除影响的场景用。 */
    default OrderDetailView detailIncludingDeleted(long userId, String orderNo) {
        return detail(userId, orderNo);
    }

    /** 全部订单，含买家已删除的：客服侧栏与个人信息导出用。 */
    default PageResult<OrderCardView> listIncludingDeleted(long userId, PageQuery page) {
        return list(userId, BuyerOrderTab.ALL, page);
    }

    /** 去支付前校验（待支付父单重新支付）：返回应付与剩余时间，payable 时签发 payableToken。 */
    PayableView checkPayable(long userId, String parentOrderNo);

    /**
     * 重新支付（待支付父单“去支付”；切片 4 追加，契约原只有 checkPayable）：校验仍可支付后按“下单即支付”同一编排调用支付
     * startPayment(payableToken) → preparePaymentMethod → checkPaymentRisk → confirmPayment；不新建订单、不延长 pay_deadline。
     * 不可支付时 TRADE_PAY_DEADLINE_PASSED / TRADE_STATUS_INVALID。
     */
    CheckoutApi.SubmitOrderView pay(PayCommand cmd);

    /**
     * 重新支付选 PayPal（迭代 5 切片 5E）：校验仍可支付后按父单应付金额经支付建 PayPal 订单（绑定买家），买家批准后带订单号调 {@link #pay}。
     * 不可支付时 TRADE_PAY_DEADLINE_PASSED / TRADE_STATUS_INVALID。每次调用都是新的 PayPal 订单（幂等键带随机串）。
     */
    CheckoutApi.WalletOrderView createPayPalOrder(long userId, String parentOrderNo);

    /** 父单里有没有平台入驻商家的子单，见 {@link CheckoutApi#marketplace}（iteration-5 #1071）。 */
    boolean marketplace(long userId, String parentOrderNo);

    /**
     * 再次购买（phase1-closeout A12，iteration-4 #335；06-交易“收据与再次购买”）：先过 OrderActionPolicy（REBUY），再把该子单仍在售的商品行
     * 按原数量、当前价逐行加入买家购物车（与加购同一校验，数量按可售量与限购截断）；赠品行与服务行不单独加回。
     * 下架、无货、限购已满等不能加入的行返回标题供提示。
     */
    RebuyView rebuy(long userId, String orderNo);

    /**
     * 收据（iteration-4 #335）：付款后按订单快照即时生成（父单下全部子单的商品、单价、优惠、运费、销售税、州规定费用、应付与已退款），
     * 不另存 PDF（设计 order_receipt + 对象存储 PDF 的偏差：一期由买家端渲染可打印页，浏览器另存为 PDF）。未付款 TRADE_ACTION_NOT_ALLOWED。
     */
    ReceiptView receipt(long userId, String parentOrderNo);

    /** @param unavailableTitles 未能加入购物车的商品标题 */
    record RebuyView(int added, List<String> unavailableTitles) {}

    /**
     * @param receiptNo R + 父单号
     * @param revision 1 为付款后首版，每有一笔退款记录 + 1（与设计 order_receipt.revision 同口径）
     * @param giftOrder 礼物订单：买家端打印时可隐藏价格（一期仍返回金额）
     * @param totals 父单合计（各子单相加）
     */
    record ReceiptView(
            String receiptNo,
            int revision,
            String parentOrderNo,
            Instant orderedAt,
            Instant paidAt,
            String paymentMethodBrief,
            boolean giftOrder,
            ReceiverSnapshot shipTo,
            List<ReceiptOrder> orders,
            PriceBreakdownView totals,
            Money refunded) {}

    /** 收据中的一张子单。 */
    record ReceiptOrder(
            String orderNo,
            long sellerId,
            OrderStatus status,
            List<LineView> lines,
            PriceBreakdownView price,
            Money refunded) {}

    /** @param requestId 前端幂等键（Idempotency-Key），同一键重复调用复用支付尝试 */
    record PayCommand(
            long userId,
            String parentOrderNo,
            CheckoutApi.PaymentMethodConfirmation paymentMethod,
            String captchaToken,
            String requestId,
            String clientIp,
            String sessionId,
            String deviceId) {}

    /**
     * @param statusText 按买家视角的阶段文案
     * @param bizCode 子单业务身份编码（平台 SPI 计划 A3）
     * @param subText 状态副标题（预计送达、取消处理中、已退款等），与详情 subText 同一判定，可空（cn-#130）
     * @param cancelRequested 付款后取消已发起、子单仍待发货（取消处理中）
     * @param parentOrderCount 同一父单的子单数：付款与未付款取消都按父单生效，大于 1 时客户端要说明会影响全部子单
     * @param parentPayAmount 父单应付合计（付款时实际支付的金额）
     */
    record OrderCardView(
            String orderNo,
            String parentOrderNo,
            OrderStatus status,
            String statusText,
            List<LineView> lines,
            Money payAmount,
            List<ActionView> actions,
            Instant createdAt,
            String bizCode,
            String subText,
            boolean cancelRequested,
            int parentOrderCount,
            Money parentPayAmount) {}

    /**
     * @param notPayableReason 如 CLOSED / PAID / DEADLINE_PASSED
     * @param bizType NORMAL / RENEWAL
     * @param payableToken payable 时签发
     */
    record PayableView(
            String parentOrderNo,
            long userId,
            Money amount,
            Instant payDeadline,
            boolean payable,
            String notPayableReason,
            String bizType,
            PayableToken payableToken) {}

    // ---------------- 迭代 3 追加：付款后改收货地址（专题“交易状态机与钱货一致性”§8） ----------------

    /**
     * 改地址预览：校验付款后、全部实物子单未出库、次数未满（履约 checkAddressModifiable、verifyAddress、可达性），按 ADDRESS_CHANGE 模式重算运费、
     * 销售税与预计送达。不可改时 modifiable = false 并给 reasonCode：OUTBOUND / LIMIT_REACHED / FEE_INCREASED / UNDELIVERABLE / SERVICE_NOT_COVERED / DISPUTE_HOLD。
     */
    AddressChangePreview previewAddressChange(long userId, String parentOrderNo, long addressId);

    /**
     * 改地址：RiskApi.assess（ORDER_ADDRESS_CHANGE）→ 履约 updateReceiver 更新全部未出库发货单 → 本地事务更新收货快照、address_version + 1、
     * 写 order_address_change、发 OrderAddressChanged；应付减少则以变更单号为 bizNo 调支付 refund（ADDRESS_CHANGE），成功后记退款账本并发 OrderAdjustmentRefunded。
     * 幂等键 requestId；版本不一致 TRADE_ADDRESS_VERSION_CONFLICT；风控 CHALLENGE 时 RISK_CHALLENGE_REQUIRED（带 challengeToken 重试）。
     */
    AddressChangeResult changeAddress(ChangeAddressCommand cmd);

    record ChangeAddressCommand(
            String requestId,
            long userId,
            String parentOrderNo,
            long addressId,
            int expectedVersion,
            String challengeToken,
            String clientIp,
            String deviceId) {}

    /** 子单费用差额（负数 = 减少）。 */
    record OrderFeeDiff(String orderNo, Money freightDiff, Money taxDiff) {}

    /**
     * @param refundAmount 应退差额（各子单减少之和），无则为 0
     * @param newLatestDelivery 新地址下的预计送达上限
     * @param remainingChanges 剩余可改次数
     */
    record AddressChangePreview(
            boolean modifiable,
            String reasonCode,
            List<OrderFeeDiff> diffs,
            Money refundAmount,
            LocalDate newLatestDelivery,
            int addressVersion,
            int remainingChanges) {}

    /** @param refundNo 有差额退款时的退款单号，退款结果异步 */
    record AddressChangeResult(String changeNo, int addressVersion, Money refundAmount, String refundNo) {}
}
