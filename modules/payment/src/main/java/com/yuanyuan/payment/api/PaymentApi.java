package com.yuanyuan.payment.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.common.paytoken.RiskTicket;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 收银台与退款（支付“服务接口（Java）”PaymentApi）。下单即支付由交易 CheckoutApplicationService 在落单事务提交后依次调用：
 * startPayment(payableToken) → preparePaymentMethod → 交易 checkPaymentRisk 签发 riskTicket → confirmPayment。
 * 支付不调用交易：应付金额只取 payableToken，风控结论只取 riskTicket；支付结果以 webhook 为准并发 PaySucceeded / PayFailed。
 *
 * <p>迭代 2 范围：以上收银台方法、queryByParentOrder、tryClose；refund / queryRefund 供关单后到账自动退款（内部）与后续售后、改地址差额退款。
 * 订阅代扣 offSessionCharge、资金指令 FundTransferApi、已保存支付方式 SavedMethodApi、管理后台 PaymentAdminApi 随后续迭代加入。
 */
public interface PaymentApi {

    /**
     * 创建或复用支付单与支付尝试。验签 payableToken，金额只取令牌中的值，并校验 payDeadline 未过（过期 PAY_DEADLINE_EXCEEDED）；
     * 同一 parentOrderNo 只有一张支付单；pay_no 级分布式锁防多端并发；可复用则返回原前端动作，处理中抛 PAY_IN_PROGRESS。幂等键 requestId。
     */
    PaymentStartView startPayment(StartPaymentCommand cmd);

    /**
     * 平台入驻商家的订单付款（iteration-5 #1071）：只走能把货款给到商家的渠道（合单分账，或收款后再转账），其他方式按不支持拒绝。
     *
     * @param shares 每张交易子单一条，金额合计须等于应付
     */
    PaymentStartView startPayment(StartPaymentCommand cmd, List<SellerShare> shares);

    /**
     * @param amount 买家为这张子单付的钱
     * @param platformSubsidy 平台出资的优惠，结算时由平台补给商家
     */
    record SellerShare(String orderNo, long sellerId, Money amount, Money platformSubsidy) {}

    /** 服务端确认第一步：失败计数 / 拦截检查（需要时要求 captchaToken）后 inspect 确认令牌，写入支付方式身份并返回；不扣款。 */
    PaymentMethodPreviewView preparePaymentMethod(PreparePaymentMethodCommand cmd);

    /**
     * 服务端确认第二步：验签 riskTicket 并核对 txnNo 与支付方式身份；BLOCK 置尝试 FAILED(RISK_BLOCKED) 并返回通用提示，ALLOW 用确认令牌确认；
     * 按支付单 expire_at + 1 分钟宽限再校验一次截止时间。幂等键 txnNo + confirmationToken。
     */
    PaymentConfirmView confirmPayment(ConfirmPaymentCommand cmd);

    /** 支付结果页轮询、订单详情的支付方式摘要；不存在抛 PAY_ORDER_NOT_FOUND。 */
    PayOrderView queryByParentOrder(String parentOrderNo);

    /**
     * 支付结果页主动查单（中国站 C3-1c，cn-#31）：支付单待支付、最后一笔尝试未终结且是没有服务端确认的前端动作（微信 JSAPI / 扫码）时，
     * 向渠道查一次并按结果推进（回调丢失或未到时买家不用干等），同一尝试每 {@code 3} 秒最多查一次；查询失败不影响返回。
     * 之后同 {@link #queryByParentOrder}。
     */
    default PayOrderView syncByParentOrder(String parentOrderNo) {
        return queryByParentOrder(parentOrderNo);
    }

    /**
     * 按支付尝试流水号取父单号（微信支付的商户订单号就是它，微信“小程序购物订单”跳回小程序时只带这个号，cn-#124）；不存在为空。
     * 不校验归属，调用方须再按本人取订单。
     */
    default Optional<String> parentOrderNoOfTxn(String txnNo) {
        return Optional.empty();
    }

    /**
     * 交易关单前调用：未终结尝试先查询再取消，全部终结且未成功才关闭支付单并返回 CLOSABLE；已支付或仍有处理中（如 3DS 进行中）返回 PAYING。
     * 没有支付单（从未发起支付）也返回 CLOSABLE。幂等。
     */
    CloseOutcome tryClose(String parentOrderNo, String reason);

    /**
     * 同 {@link #tryClose(String, String)}，带父单业务身份（平台 SPI A4，platform-spi #18）：从未发起支付时落的墓碑支付单写入该身份。
     * 已有支付单时忽略（建单后不变）。
     */
    default CloseOutcome tryClose(String parentOrderNo, String reason, String bizCode) {
        return tryClose(parentOrderNo, reason);
    }

    /**
     * 退款：幂等键 (bizType, bizNo)；按所属成功交易校验可退余额（实收 − 已退 − 退款中 − 拒付已扣回）、拒付暂停与渠道能力；
     * 每次渠道请求新建 refund_attempt。结果以 RefundSucceeded / RefundFailed 为准。
     */
    RefundView refund(RefundRequestCommand cmd);

    RefundView queryRefund(String refundNo);

    /**
     * 退款失败后人工重试（设计 PaymentAdminApi.retryRefund；售后 AftersaleAdminApi.retryRefund 转调，迭代 3 切片 3 追加，变更 iteration-3 #86）：
     * FAILED 的退款单重新按所属交易预留可退余额并新建渠道尝试（记操作人）；处理中或已成功直接返回当前状态（幂等）。
     * 余额不足抛 PAY_REFUND_EXCEEDED，拒付中抛 PAY_REFUND_ON_HOLD。
     */
    RefundView retryRefund(String refundNo, long operatorId);

    // ---------------------------------------------------------------- 迭代 5 切片 5E（PayPal，变更 iteration-5 #100–#119）

    /**
     * 钱包类支付（PayPal）落单前建渠道订单（支付“PayPal 渠道”支付时序第 1 步）：交易按结算会话应付金额（或重新支付时 checkPayable 的金额）调用，
     * 渠道订单绑定付款方（custom_id = 付款方 HMAC），返回给前端让买家在 PayPal 批准；批准后前端带渠道订单号提交，落单后 preparePaymentMethod
     * 核对状态、金额与绑定再扣款。幂等键 requestId（交易用 结算会话 + submitToken，或 父单号 + 随机串）。
     * 只支持 PAYPAL；渠道未就绪或金额不在路由范围抛 PAY_CAPABILITY_UNSUPPORTED。
     */
    WalletOrderStartView createWalletOrder(CreateWalletOrderCommand cmd);

    /**
     * 收银台可用的支付方式（来自渠道路由，只含密钥已配置的渠道）与前端组件的公开参数（PayPal clientId 与环境）。
     *
     * @param amount 当前应付金额（可空：只按支付方式判断）
     */
    default List<PaymentOptionView> paymentOptions(long userId, Money amount) {
        return List.of();
    }

    /** 同上；{@code marketplace} 为真时只列平台入驻订单能用的方式（iteration-5 #1071）。 */
    List<PaymentOptionView> paymentOptions(long userId, Money amount, boolean marketplace);

    // ---------------------------------------------------------------- 零元单（变更 iteration-5 #781）

    /**
     * 该支付单名下是否还有因拒付暂停退款的交易（还有进行中的正式拒付）。售后收到 DisputeClosed 时据此判断能否解除自己的暂停：
     * 同一笔扣款上有多张拒付时，关掉一张不代表可以退款（全局 review 2026-12-19 C-07 的相邻问题）。
     */
    boolean refundOnHold(String payNo);

    /**
     * 应付为 0 的订单（如补偿券抵扣全部商品且免运费）不调渠道，内部记“无需支付”：验签 payableToken，令牌金额必须恰好为 0
     * （否则 PAY_CAPABILITY_UNSUPPORTED）；同一父单一张支付单，pay_no 锁内建 provider = internal、method = NONE 的尝试并按成功推进，
     * 支付单 PAID 并发一次 PaySucceeded（与卡支付同一下游）；金额为 0 不写 COLLECT 流水、不发 PayFlowRecorded。
     * 幂等：支付单已支付直接返回当前视图；已关闭抛 PAY_ORDER_CLOSED。
     */
    PaymentStartView settleWithoutCharge(SettleZeroCommand cmd);

    /**
     * @param requestId 幂等键（交易用 父单号:submitToken 或重新支付的请求号）
     * @param bizCode 父单业务身份（各子单身份的最近公共祖先，平台 SPI A4，platform-spi #16）；建支付单时写入，之后不变；null 归一为空串
     */
    record SettleZeroCommand(
            String requestId, PayableToken payableToken, String clientIp, String sessionId, String bizCode) {
        public SettleZeroCommand {
            bizCode = bizCode == null ? "" : bizCode;
        }
    }

    /**
     * @param method 一期只有 PAYPAL
     * @param returnUrl / cancelUrl 跳转式批准的回跳地址（弹窗与 JS SDK 不需要，可空）
     */
    record CreateWalletOrderCommand(
            String requestId,
            PaymentMethodType method,
            long userId,
            Money amount,
            String returnUrl,
            String cancelUrl) {}

    /**
     * @param channelOrderId PayPal 订单号（前端 JS SDK createOrder 的返回值，买家批准后作为 confirmationRef 提交）
     * @param approveUrl 批准页（mock 环境的模拟批准页；真实环境前端用 JS SDK，不用它）
     */
    record WalletOrderStartView(String provider, String channelOrderId, String approveUrl, Money amount) {}

    /** @param clientConfig 前端加载渠道组件的公开参数（不含密钥），PayPal 为 clientId、environment（live / sandbox / mock） */
    record PaymentOptionView(PaymentMethodType method, String provider, java.util.Map<String, String> clientConfig) {}

    /**
     * @param requestId 幂等键（交易用父单号 + 提交令牌）
     * @param method CARD / APPLE_PAY / GOOGLE_PAY（Payment Element 收集）；PAYPAL（迭代 5，confirmationRef 为已批准的 PayPal 订单号）
     * @param savedMethodId 使用已保存的卡时填，一期为空
     * @param bizCode 父单业务身份（各子单身份的最近公共祖先，平台 SPI A4，platform-spi #16）；建支付单时写入，之后不变；null 归一为空串
     * @param goodsDescription 商品描述（cn-#128、cn-#133），只用于微信支付与支付宝下单（收银台、账单与微信「小程序购物订单」展示给买家）；为空用渠道的缺省文案
     */
    record StartPaymentCommand(
            String requestId,
            PayableToken payableToken,
            PaymentMethodType method,
            Long savedMethodId,
            boolean savePaymentMethod,
            String clientIp,
            String sessionId,
            String bizCode,
            String payerOpenId,
            String clientType,
            String goodsDescription) {
        public StartPaymentCommand {
            bizCode = bizCode == null ? "" : bizCode;
        }

        /*
         * payerOpenId：付款人在支付连接所用 AppID 下的 openid（中国站 C3-1c，cn-#31；交易经接口层查好传入，买家不能自报），有值时微信支付走
         * JSAPI；clientType：发起端 web / miniprogram / app。带 bizCode 的 api record 只留规范构造器（BizCodeConstructorGuardTest），
         * 非微信调用方两项传 null。
         */

        /** openid 属于个人标识，不进日志。 */
        @Override
        public String toString() {
            return "StartPaymentCommand[requestId=" + requestId + ", method=" + method + ", savedMethodId="
                    + savedMethodId
                    + ", bizCode=" + bizCode + ", payerOpenId=" + (payerOpenId == null ? null : "***") + ", clientType="
                    + clientType + "]";
        }
    }

    record PreparePaymentMethodCommand(
            long userId,
            String payNo,
            String txnNo,
            String confirmationToken,
            String captchaToken,
            String clientIp,
            String sessionId) {}

    record ConfirmPaymentCommand(
            long userId,
            String payNo,
            String txnNo,
            String confirmationToken,
            RiskTicket riskTicket,
            String clientIp,
            String sessionId) {}

    /**
     * @param txnNo 可空：默认支付单的 paid_txn_no
     * @param orderNo 退的是哪张交易子单；合单支付的钱在各商家账户里，必须指明（只有一张子单时可空）
     */
    record RefundRequestCommand(
            RefundBizType bizType,
            String bizNo,
            String payNo,
            String txnNo,
            Money amount,
            String reason,
            String orderNo) {

        /** 不指明子单。 */
        public RefundRequestCommand(
                RefundBizType bizType, String bizNo, String payNo, String txnNo, Money amount, String reason) {
            this(bizType, bizNo, payNo, txnNo, amount, reason, null);
        }
    }

    /**
     * @param serverConfirmation true：服务端用确认令牌确认（Stripe）
     * @param savedMethods 已保存的支付方式（一期一次性购买为空）
     */
    record PaymentStartView(
            String payNo,
            String txnNo,
            String provider,
            Money amount,
            Instant expireAt,
            boolean serverConfirmation,
            FrontAction frontAction,
            List<SavedMethodView> savedMethods) {}

    /**
     * @param paymentIdentity 支付方式身份哈希（交易据此限购、风控并写入 riskTicket）
     * @param captchaRequired 失败次数过多，须先完成人机验证再提交
     */
    record PaymentMethodPreviewView(
            String txnNo, String paymentIdentity, String brand, String last4, boolean captchaRequired) {}

    /** nextAction：REQUIRES_ACTION（3DS）时为 CLIENT_SECRET，前端 handleNextAction。message 为面向买家的通用英文提示。 */
    record PaymentConfirmView(
            String payNo,
            String txnNo,
            TxnStatus status,
            FrontAction nextAction,
            FailReason failReason,
            String message) {}

    record PayOrderView(
            String payNo,
            String parentOrderNo,
            PayOrderStatus status,
            Money amount,
            Money paidAmount,
            Money refundedAmount,
            String paidTxnNo,
            Instant paidAt,
            Instant expireAt,
            List<TxnView> transactions) {}

    record TxnView(
            String txnNo,
            String provider,
            PaymentMethodType method,
            TxnStatus status,
            String cardBrand,
            String cardLast4,
            Money refundedAmount,
            FailReason failReason,
            Instant createdAt) {}

    record RefundView(
            String refundNo,
            RefundBizType bizType,
            String bizNo,
            String txnNo,
            Money amount,
            RefundMethod method,
            RefundStatus status,
            int attemptCount,
            Instant finishedAt) {}

    record SavedMethodView(
            long id,
            PaymentMethodType method,
            String brand,
            String last4,
            Integer expMonth,
            Integer expYear,
            boolean isDefault,
            boolean usedBySubscription) {}

    /** 前端动作：Stripe 为 CLIENT_SECRET；跳转类渠道为 REDIRECT_URL。 */
    record FrontAction(String type, String value) {}
}
