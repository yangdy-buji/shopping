package com.yuanyuan.channel.payment.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 出站支付渠道接口（专题“系统交互”§2 ChannelPaymentApi；支付“渠道扩展：Provider SPI”）。只被 payment 模块调用（ArchUnit 守护）。
 * 渠道模块内部按 provider 路由到 PaymentProvider 实现（stripe；paypal 为一期第二个渠道，迭代 5 切片 5E），所有写请求透传幂等键。
 * 金额只在与渠道交互的边界换算为最小货币单位。
 *
 * <p>迭代 2 范围：Stripe 卡、Apple Pay、Google Pay（先收集支付方式，服务端用 ConfirmationToken 确认）；开发期对接 stripe-mock。
 * 拒付查询、对账文件、买家不在场代扣、Connect 转账随后续迭代加入（设计中的 queryDispute / fetchSettlement / chargeOffSession / createTransfer 等）。
 */
public interface ChannelPaymentApi {

    /** 创建 PaymentIntent（自动确认方式，显式限定 payment_method_types；transfer_group = 父单号）。幂等键 txnNo。 */
    ChannelPaymentResult createPayment(ChannelCreatePaymentCommand cmd);

    /** 服务端确认第一步：解析前端生成的确认令牌（Stripe ConfirmationToken），取卡指纹、品牌、尾号，不扣款。 */
    PaymentMethodPreview inspectPaymentMethod(String provider, String confirmationToken);

    /** 服务端确认第二步：用确认令牌确认；REQUIRES_ACTION 时由前端 handleNextAction 完成 3DS。幂等键 txnNo（+ confirmationToken）。 */
    ChannelPaymentResult confirmPayment(ChannelConfirmCommand cmd);

    ChannelPaymentQueryResult queryPayment(String provider, String channelPaymentId);

    /** 取消未终结的 PaymentIntent（关单 tryClose）；已成功时抛 CHANNEL_PAYMENT_STATE。 */
    void cancelPayment(String provider, String channelPaymentId);

    /** 退款：可能同步成功，也可能 PENDING 等 webhook。幂等键 attemptNo（每次渠道请求新建 refund_attempt）。 */
    ChannelRefundResult refund(ChannelRefundCommand cmd);

    /** 退款处理中超时的兜底查询（设计 ChannelPaymentApi 未列，PaymentProvider 有；变更 #19）。 */
    ChannelRefundResult queryRefund(String provider, String channelRefundId);

    /** 按渠道事件 API 补拉遗漏事件（每小时）。只返回标准化结果，不发布事件、不写收件箱；由 payment 按 eventId 去重处理。 */
    List<ChannelEventView> listEvents(String provider, Instant since);

    /** 拒付补查（设计 PaymentProvider.queryDispute；迭代 4 追加，变更 iteration-4 #40）。 */
    DisputeQueryResult queryDispute(String provider, String channelDisputeId);

    /**
     * 提交拒付证据（Stripe POST /v1/disputes/{id}，submit = true）；只传运营复核后的文本证据，不含卡信息。迭代 4 追加。
     *
     * @return 提交后的渠道状态
     */
    DisputeQueryResult submitDisputeEvidence(DisputeEvidenceCommand cmd);

    /** 接受拒付（Stripe POST /v1/disputes/{id}/close），之后渠道发 charge.dispute.closed（lost）。迭代 4 追加。 */
    DisputeQueryResult acceptDispute(String provider, String channelDisputeId);

    // ---------------------------------------------------------------- 切片 P（变更 iteration-4 #363–#366）

    /**
     * 渠道日结算明细（设计 PaymentProvider.fetchSettlement；Stripe 为 Balance Transactions，按 UTC 日 [day, day + 1) 的 created 翻页拉取）。
     * 只返回标准化明细，不写库；由 payment 的日对账逐笔比对。
     */
    SettlementBatchView fetchSettlement(String provider, LocalDate day);

    /**
     * 确保付款方在渠道有 Customer（保存卡、使用已保存的卡时必需）。不传邮箱等个人信息，只在 metadata 放 payerRef。
     *
     * @param payerRef payerType + ":" + payerId，同时作 Idempotency-Key 的一部分
     * @return 渠道 Customer ID
     */
    String ensureCustomer(String provider, String payerRef);

    /** 解除已保存的支付方式与 Customer 的关联（买家删除卡）；已解除视为成功。 */
    void detachPaymentMethod(String provider, String channelPaymentMethodId);

    // ---------------------------------------------------------------- 平台 SPI 计划 M5（变更 platform-spi #852）

    /**
     * 渠道对象所属的收款连接（如 stripe-vsmall）：payment 写单据的 {@code connection_id} 副本用（路由以渠道模块的绑定为准）。
     *
     * @param objectType PAYMENT / CHARGE / REFUND / DISPUTE / CUSTOMER / WALLET_ORDER
     * @return 连接 id；不知道时为 {@code null}
     */
    default String connectionOf(String provider, String objectType, String objectId) {
        return null;
    }

    // ---------------------------------------------------------------- 迭代 5 切片 5E（PayPal，变更 iteration-5 #100–#119）

    /**
     * 渠道是否已配置可用（密钥齐全）。ChannelRouter 只把已就绪的渠道展示给收银台；未配置的渠道调用即报 CHANNEL_PAYMENT_UNAVAILABLE。
     */
    default boolean isReady(String provider) {
        return false;
    }

    /**
     * 渠道当前是否接受新请求（熔断未打开，变更 iteration-5 #450）。只读，不占半开名额。与 {@link #isReady} 分开：就绪决定收银台展示哪些方式，
     * 熔断是几十秒的瞬时状态，不该让支付方式忽隐忽现；付款入口与提交确认前看它，打开时报“支付暂不可用”，不留下处理中的尝试。
     */
    default boolean isAccepting(String provider) {
        return true;
    }

    /**
     * 前端加载渠道组件所需的公开参数（不含密钥）：PayPal 为 clientId 与 environment（live / sandbox / mock）。
     */
    default Map<String, String> clientConfig(String provider) {
        return Map.of();
    }

    /**
     * 小程序发货信息上传（中国站 cn-#36，支付契约 1.2 发货信息端口）：回到渠道支付号所属的连接；提供方没有该端口时返回 REJECTED（UNSUPPORTED）。
     * 渠道的业务结果放在返回值里（不抛异常），由 payment 按结果重试或列出。
     */
    ShippingUploadResult uploadShippingInfo(ShippingUploadCommand cmd);

    /**
     * @param channelPaymentId 渠道支付号（微信支付 out_trade_no = 平台 txnNo）
     * @param payerOpenId 付款人 openid（个人标识，toString 不输出）
     * @param logisticsType EXPRESS / SAME_CITY / VIRTUAL / PICKUP
     * @param packages 1–15 个包裹
     */
    record ShippingUploadCommand(
            String provider,
            String channelPaymentId,
            String payerOpenId,
            String logisticsType,
            boolean allDelivered,
            List<ShippingPackageDto> packages,
            Instant uploadTime) {

        public ShippingUploadCommand {
            packages = packages == null ? List.of() : List.copyOf(packages);
        }

        @Override
        public String toString() {
            return "ShippingUploadCommand[provider=" + provider + ", channelPaymentId=" + channelPaymentId
                    + ", logisticsType=" + logisticsType + ", packages=" + packages.size() + "]";
        }
    }

    /**
     * @param carrierCode 平台快递公司编码（渠道编码由接入包映射）
     * @param receiverContact 已掩码的收件人联系方式（顺丰必填）
     * @param splitNo 合单支付时包裹属于哪一笔子单，其他为空
     */
    record ShippingPackageDto(
            String trackingNo, String carrierCode, String itemDesc, String receiverContact, String splitNo) {}

    /**
     * @param outcome UPLOADED / ALREADY_UPLOADED / RETRY / REJECTED
     * @param code 渠道错误码
     */
    record ShippingUploadResult(String outcome, String code, String message) {

        public boolean done() {
            return "UPLOADED".equals(outcome) || "ALREADY_UPLOADED".equals(outcome);
        }

        public boolean retryable() {
            return "RETRY".equals(outcome);
        }
    }

    /**
     * 钱包类渠道“先建单、买家在渠道批准、再扣款”的第一步（PayPal Orders v2 create，intent = CAPTURE）：落单前按结算会话的应付金额建渠道订单，
     * 前端据 approveUrl / 渠道 JS SDK 让买家批准。幂等键 requestId（PayPal-Request-Id）。
     */
    WalletOrderView createWalletOrder(WalletOrderCommand cmd);

    /** 查询钱包订单（批准状态、金额、绑定的付款方标识与付款人身份），payment 落单后核对后再扣款。 */
    WalletOrderView queryWalletOrder(String provider, String channelOrderId);

    /**
     * @param requestId 幂等键（PayPal-Request-Id）
     * @param payerBinding 绑定付款方的不透明标识（payment 计算的 HMAC，不含个人信息），写入渠道订单的 custom_id，扣款前核对
     * @param returnUrl 跳转式批准完成后的回跳地址（可空：弹窗 / JS SDK 不需要）
     */
    record WalletOrderCommand(
            String provider,
            String requestId,
            Money amount,
            String payerBinding,
            String description,
            String returnUrl,
            String cancelUrl) {}

    /**
     * @param status 渠道订单状态原文（PayPal：CREATED / SAVED / APPROVED / VOIDED / COMPLETED / PAYER_ACTION_REQUIRED）
     * @param approved 买家已批准、尚未扣款
     * @param approveUrl 批准页地址（PayPal rel = approve）；已批准后为空
     * @param payer 付款人身份（批准后才有）：fingerprint = "paypal:" + payer id，不含姓名与邮箱
     */
    record WalletOrderView(
            String provider,
            String channelOrderId,
            String status,
            boolean approved,
            Money amount,
            String payerBinding,
            String approveUrl,
            PaymentMethodPreview payer,
            String connectionId) {

        /** M5 之前的构造器（无连接），保持源码兼容。 */
        public WalletOrderView(
                String provider,
                String channelOrderId,
                String status,
                boolean approved,
                Money amount,
                String payerBinding,
                String approveUrl,
                PaymentMethodPreview payer) {
            this(provider, channelOrderId, status, approved, amount, payerBinding, approveUrl, payer, null);
        }
    }

    /**
     * 渠道日结算批次。
     *
     * @param day UTC 日
     */
    record SettlementBatchView(String provider, LocalDate day, List<SettlementLineView> lines) {}

    /**
     * 一笔渠道余额交易。
     *
     * @param channelRef 来源对象 ID：CHARGE = charge id，REFUND = refund id，DISPUTE = dispute id，PAYOUT = payout id，其余为余额交易 ID
     * @param type CHARGE / REFUND / DISPUTE / PAYOUT / ADJUSTMENT
     * @param gross 带符号：流入为正、流出为负
     * @param fee 渠道收取的手续费（正 = 平台付出，负 = 退回）
     * @param net gross − fee
     * @param reportingCategory 渠道原始分类（如 charge、refund、dispute、dispute_reversal、payout），便于区分拒付与拒付返还
     * @param channelPaymentId 来源对象所属的 PaymentIntent（展开 source 时有），本地漏记 charge id 时据此补查
     */
    record SettlementLineView(
            String channelRef,
            String balanceTxnId,
            String type,
            Money gross,
            Money fee,
            Money net,
            Instant occurredAt,
            String reportingCategory,
            String channelPaymentId) {}

    /**
     * @param txnNo 支付尝试流水号，作 Idempotency-Key
     * @param allowedMethods 一期 CARD / APPLE_PAY / GOOGLE_PAY
     * @param channelCustomerId 保存卡或使用已保存的卡时必填，一期为空
     * @param transferGroup 父单号（资金与结算“一期预留”）
     * @param metadata 只放 pay_no、父单号等业务号，不放个人信息
     * @param payerOpenId 微信支付 JSAPI / 小程序的付款人 openid（支付契约 1.1，中国站 cn-#7），其他方式为空；不进日志
     * @param clientType 发起端 web / h5 / miniprogram / app（契约 1.1），为空按 web
     * @param payerClientIp 付款人浏览器的公网 IP（契约 1.3，中国站 cn-#87），微信 H5 支付用；其他方式可为空，不进日志
     * @param splits 合单支付的子单（契约 1.5，iteration-5 #1071），只有 {@link #supportsSplitPayment} 的渠道能带，其他为空
     */
    record ChannelCreatePaymentCommand(
            String provider,
            String txnNo,
            String payNo,
            Money amount,
            Set<PaymentMethodType> allowedMethods,
            String channelCustomerId,
            String channelPaymentMethodId,
            SetupFutureUsage setupFutureUsage,
            CaptureMode captureMode,
            String statementDescriptor,
            String transferGroup,
            Map<String, String> metadata,
            String payerOpenId,
            String clientType,
            String payerClientIp,
            List<SplitItem> splits) {

        public ChannelCreatePaymentCommand {
            splits = splits == null ? List.of() : List.copyOf(splits);
        }

        /** 契约 1.3 的形状（15 参）：不分账。 */
        public ChannelCreatePaymentCommand(
                String provider,
                String txnNo,
                String payNo,
                Money amount,
                Set<PaymentMethodType> allowedMethods,
                String channelCustomerId,
                String channelPaymentMethodId,
                SetupFutureUsage setupFutureUsage,
                CaptureMode captureMode,
                String statementDescriptor,
                String transferGroup,
                Map<String, String> metadata,
                String payerOpenId,
                String clientType,
                String payerClientIp) {
            this(
                    provider,
                    txnNo,
                    payNo,
                    amount,
                    allowedMethods,
                    channelCustomerId,
                    channelPaymentMethodId,
                    setupFutureUsage,
                    captureMode,
                    statementDescriptor,
                    transferGroup,
                    metadata,
                    payerOpenId,
                    clientType,
                    payerClientIp,
                    List.of());
        }

        /** 契约 1.1 的形状（14 参）：付款人 IP 为空。 */
        public ChannelCreatePaymentCommand(
                String provider,
                String txnNo,
                String payNo,
                Money amount,
                Set<PaymentMethodType> allowedMethods,
                String channelCustomerId,
                String channelPaymentMethodId,
                SetupFutureUsage setupFutureUsage,
                CaptureMode captureMode,
                String statementDescriptor,
                String transferGroup,
                Map<String, String> metadata,
                String payerOpenId,
                String clientType) {
            this(
                    provider,
                    txnNo,
                    payNo,
                    amount,
                    allowedMethods,
                    channelCustomerId,
                    channelPaymentMethodId,
                    setupFutureUsage,
                    captureMode,
                    statementDescriptor,
                    transferGroup,
                    metadata,
                    payerOpenId,
                    clientType,
                    null);
        }

        /** 契约 1.1 之前的形状（12 参）：付款人 openid、发起端与付款人 IP 为空。 */
        public ChannelCreatePaymentCommand(
                String provider,
                String txnNo,
                String payNo,
                Money amount,
                Set<PaymentMethodType> allowedMethods,
                String channelCustomerId,
                String channelPaymentMethodId,
                SetupFutureUsage setupFutureUsage,
                CaptureMode captureMode,
                String statementDescriptor,
                String transferGroup,
                Map<String, String> metadata) {
            this(
                    provider,
                    txnNo,
                    payNo,
                    amount,
                    allowedMethods,
                    channelCustomerId,
                    channelPaymentMethodId,
                    setupFutureUsage,
                    captureMode,
                    statementDescriptor,
                    transferGroup,
                    metadata,
                    null,
                    null,
                    null);
        }

        @Override
        public String toString() {
            return "ChannelCreatePaymentCommand[provider=" + provider + ", txnNo=" + txnNo + ", payNo=" + payNo
                    + ", amount=" + amount + ", allowedMethods=" + allowedMethods + ", payerOpenId="
                    + (payerOpenId == null ? null : "***") + ", clientType=" + clientType + "]";
        }
    }

    /**
     * @param confirmationToken 前端生成的确认令牌；使用已保存的卡时为空（PaymentIntent 创建时已带 customer 与 payment_method，直接确认，
     *     必要时仍返回 REQUIRES_ACTION 由前端完成 3DS）
     */
    record ChannelConfirmCommand(String provider, String txnNo, String channelPaymentId, String confirmationToken) {}

    /** frontAction：Stripe 为 CLIENT_SECRET（3DS 时前端 handleNextAction），跳转类渠道为 REDIRECT_URL。 */
    record ChannelPaymentResult(
            String channelPaymentId,
            ChannelStatus status,
            FrontAction frontAction,
            String channelFailCode,
            FailReason failReason,
            String connectionId) {

        /** M5 之前的构造器（无连接），保持源码兼容。 */
        public ChannelPaymentResult(
                String channelPaymentId,
                ChannelStatus status,
                FrontAction frontAction,
                String channelFailCode,
                FailReason failReason) {
            this(channelPaymentId, status, frontAction, channelFailCode, failReason, null);
        }
    }

    record ChannelPaymentQueryResult(
            String channelPaymentId,
            ChannelStatus status,
            Money amount,
            Money amountReceived,
            String channelChargeId,
            String balanceTxnId,
            String channelFailCode,
            FailReason failReason,
            PaymentMethodPreview paymentMethod,
            Money fee,
            String channelCustomerId,
            ChannelCardChecks cardChecks) {

        /** 一期收尾的构造器（无卡校验结果，变更 iteration-5 #805 前），保持源码兼容。 */
        public ChannelPaymentQueryResult(
                String channelPaymentId,
                ChannelStatus status,
                Money amount,
                Money amountReceived,
                String channelChargeId,
                String balanceTxnId,
                String channelFailCode,
                FailReason failReason,
                PaymentMethodPreview paymentMethod,
                Money fee,
                String channelCustomerId) {
            this(
                    channelPaymentId,
                    status,
                    amount,
                    amountReceived,
                    channelChargeId,
                    balanceTxnId,
                    channelFailCode,
                    failReason,
                    paymentMethod,
                    fee,
                    channelCustomerId,
                    null);
        }

        /** 迭代 2 的构造器（无手续费与 Customer），保持源码兼容。 */
        public ChannelPaymentQueryResult(
                String channelPaymentId,
                ChannelStatus status,
                Money amount,
                Money amountReceived,
                String channelChargeId,
                String balanceTxnId,
                String channelFailCode,
                FailReason failReason,
                PaymentMethodPreview paymentMethod) {
            this(
                    channelPaymentId,
                    status,
                    amount,
                    amountReceived,
                    channelChargeId,
                    balanceTxnId,
                    channelFailCode,
                    failReason,
                    paymentMethod,
                    null,
                    null,
                    null);
        }
    }

    /**
     * 最近一次扣款的卡校验结果（变更 iteration-5 #805），与契约 {@code CardChecks} 同口径。规范化值用名称：单项校验
     * MATCH / PARTIAL / NO_MATCH / UNAVAILABLE / UNCHECKED；3DS AUTHENTICATED / ATTEMPTED / FAILED / NOT_PERFORMED。原始码供申诉原样引用；
     * 不含卡号与安全码本身。
     */
    record ChannelCardChecks(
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
            Integer riskScore) {}

    /**
     * @param attemptNo Idempotency-Key，每次渠道请求新建
     * @param channelChargeId 渠道扣款号（Stripe charge、PayPal capture id）；PayPal 退款按 capture 发起，为空时适配器按订单查询
     * @param split 合单支付退哪一笔子单（契约 1.5），其他为空
     */
    record ChannelRefundCommand(
            String provider,
            String attemptNo,
            String refundNo,
            String channelPaymentId,
            Money amount,
            String reason,
            Map<String, String> metadata,
            String channelChargeId,
            SplitKey split) {

        /** 契约 1.5 之前的构造器（不指明子单），保持源码兼容。 */
        public ChannelRefundCommand(
                String provider,
                String attemptNo,
                String refundNo,
                String channelPaymentId,
                Money amount,
                String reason,
                Map<String, String> metadata,
                String channelChargeId) {
            this(provider, attemptNo, refundNo, channelPaymentId, amount, reason, metadata, channelChargeId, null);
        }

        /** 迭代 2 的构造器（无扣款号），保持源码兼容。 */
        public ChannelRefundCommand(
                String provider,
                String attemptNo,
                String refundNo,
                String channelPaymentId,
                Money amount,
                String reason,
                Map<String, String> metadata) {
            this(provider, attemptNo, refundNo, channelPaymentId, amount, reason, metadata, null);
        }
    }

    record ChannelRefundResult(
            String channelRefundId, RefundChannelStatus status, Money amount, String channelFailCode) {}

    /**
     * 前端动作（与契约同名同序；WECHAT_JSAPI、QR_CODE、APP_PARAMS 为支付契约 1.1，中国站 cn-#7）。value 是前端凭据，不进日志。
     */
    record FrontAction(Type type, String value) {
        public enum Type {
            CLIENT_SECRET,
            REDIRECT_URL,
            NONE,
            WECHAT_JSAPI,
            QR_CODE,
            APP_PARAMS
        }

        @Override
        public String toString() {
            return "FrontAction[type=" + type + ", value=" + (value == null ? null : "***") + "]";
        }
    }

    /**
     * 支付方式预览（不含完整卡号）。
     *
     * @param fingerprint 支付方式身份：卡与钱包为卡指纹，PayPal 为 payer id；payment 写入尝试前做哈希
     */
    record PaymentMethodPreview(
            String channelPaymentMethodId,
            PaymentMethodType method,
            String fingerprint,
            String brand,
            String last4,
            Integer expMonth,
            Integer expYear,
            String country) {}

    /**
     * 拒付查询结果。
     *
     * @param status 渠道状态原文
     */
    record DisputeQueryResult(
            String channelDisputeId,
            String channelChargeId,
            String channelPaymentId,
            String status,
            Money amount,
            String reason,
            Instant evidenceDueBy,
            List<DisputeFundsView> funds) {}

    /**
     * 提交拒付证据。字段对应 Stripe dispute evidence 的文本字段；为空的不提交。
     *
     * @param idempotencyKey 幂等键（提交记录号）
     * @param fields 证据字段名 → 文本，如 product_description、shipping_tracking_number、uncategorized_text
     */
    record DisputeEvidenceCommand(
            String provider,
            String channelDisputeId,
            String idempotencyKey,
            Map<String, String> fields,
            boolean submit) {}

    /** 拒付的一笔渠道余额交易：amount 负 = 扣款、正 = 返还；fee 正 = 平台付出、负 = 退回。 */
    record DisputeFundsView(String balanceTxnId, Money amount, Money fee) {}

    /** 标准化渠道事件（与 ChannelPaymentEvent 同口径），供补拉使用。迭代 4 追加拒付与欺诈预警字段。 */
    record ChannelEventView(
            String provider,
            String eventId,
            StandardEventType type,
            String rawType,
            String channelPaymentId,
            String channelChargeId,
            String channelRefundId,
            String channelDisputeId,
            String balanceTxnId,
            Money amount,
            Money fee,
            String channelFailCode,
            FailReason failReason,
            Instant occurredAt,
            String disputeStatus,
            String disputeReason,
            Instant evidenceDueBy,
            String warningId,
            String fraudType,
            List<DisputeFundsView> disputeFunds) {

        /** 迭代 2 的构造器（无拒付字段），保持源码兼容。 */
        public ChannelEventView(
                String provider,
                String eventId,
                StandardEventType type,
                String rawType,
                String channelPaymentId,
                String channelChargeId,
                String channelRefundId,
                String channelDisputeId,
                String balanceTxnId,
                Money amount,
                Money fee,
                String channelFailCode,
                FailReason failReason,
                Instant occurredAt) {
            this(
                    provider,
                    eventId,
                    type,
                    rawType,
                    channelPaymentId,
                    channelChargeId,
                    channelRefundId,
                    channelDisputeId,
                    balanceTxnId,
                    amount,
                    fee,
                    channelFailCode,
                    failReason,
                    occurredAt,
                    null,
                    null,
                    null,
                    null,
                    null,
                    List.of());
        }
    }

    // ---- 商家收款（支付契约 1.4，多商家美国站 iteration-5 #1068） ----

    /** 该渠道能否为商家开收款账户并转账。 */
    boolean supportsSellerPayout(String provider);

    /** 建商家收款账户；同一商家重发返回同一账户。 */
    SellerAccountView createSellerAccount(SellerAccountCommand cmd);

    /** 渠道开户页的一次性链接，几分钟内有效，不保存、不进日志。 */
    String sellerOnboardingLink(String provider, String channelAccountId, String returnUrl, String refreshUrl);

    SellerAccountView querySellerAccount(String provider, String channelAccountId);

    /** 从平台余额转给商家；余额不足等业务结果在返回值里，结果未知抛 CHANNEL_PAYMENT_UNAVAILABLE。 */
    SellerTransferResult transferToSeller(SellerTransferCommand cmd);

    /** 撤回已转给商家的款（可部分）。 */
    SellerTransferResult reverseSellerTransfer(SellerReversalCommand cmd);

    // ---- 合单支付与分账（支付契约 1.5，多商家中国站 iteration-5 #1071） ----

    /** 该渠道是不是“货款直接进商家账户、平台再分账”的合单支付；是的话建单必须带子单。渠道没配好时为 false。 */
    boolean supportsSplitPayment(String provider);

    /** 子单里还冻结着、可以分的钱（已扣渠道手续费和已退款）。 */
    Money splitFrozen(SplitKey split);

    /** 平台补差给商家，须在分账之前，一笔子单最多一次；同一单号可重复调用。 */
    SellerTransferResult subsidizeSplit(SplitKey split, String subsidyNo, Money amount);

    /** 平台分走 platformShare（可为 0），再把剩余的钱解冻给商家；返回 PROCESSING 时用同样的参数再调。 */
    SellerTransferResult settleSplit(SplitKey split, String settleNo, Money platformShare);

    /** 分账后买家退款：先把平台分走的钱退回商家账户。 */
    SellerTransferResult giveBackSplit(SplitKey split, String settleNo, String returnNo, Money amount);

    // ---- 商家进件（支付契约 1.5，多商家中国站 iteration-5 #1072） ----

    /** 该渠道要不要平台代商家提交开户资料。渠道没配好时为 false。 */
    boolean supportsSellerApplyment(String provider);

    /** 上传一张证件图片，返回渠道的图片标识；平台不留存。 */
    String uploadApplymentImage(String provider, String fileName, byte[] content);

    /** 提交进件申请；同一申请号被驳回后可以改了再交。资料不合规抛 CHANNEL_PAYMENT_STATE。 */
    ApplymentView submitApplyment(ApplymentCommand cmd);

    /** 渠道没有这个申请时抛 CHANNEL_PAYMENT_TOKEN_INVALID。 */
    ApplymentView queryApplyment(String provider, String applymentNo);

    /**
     * 进件资料；字段含义见契约 ApplymentRequest。全是证件与银行账户信息，只经过、不落库，toString 不输出。
     *
     * @param company true 企业，false 个体工商户
     * @param corporateAccount true 对公账户，false 经营者个人账户
     */
    record ApplymentCommand(
            String provider,
            String applymentNo,
            boolean company,
            String shortName,
            String licenseImage,
            String licenseNumber,
            String licenseName,
            String licenseAddress,
            String licenseFrom,
            String licenseTo,
            String personName,
            String idNumber,
            String idFrontImage,
            String idBackImage,
            String idFrom,
            String idTo,
            boolean corporateAccount,
            String bank,
            String branch,
            String accountName,
            String accountNumber,
            String contactPhone,
            String storeName,
            String storeUrl) {

        @Override
        public String toString() {
            return "ApplymentCommand[provider=" + provider + ", applymentNo=" + applymentNo + "]";
        }
    }

    /**
     * @param status REVIEWING / NEED_VERIFY / NEED_SIGN / REJECTED / ACTIVE / DISABLED
     * @param channelAccountId 开通后才有
     * @param actionUrl 要商家扫码打开的页面，没有时为空
     */
    record ApplymentView(String status, String channelAccountId, String actionUrl, List<String> notes) {}

    /** 合单里的一笔子单；字段含义见契约 SplitRef。 */
    record SplitKey(String provider, String channelPaymentId, String splitNo, String channelAccountId) {}

    /** 建单时的子单；字段含义见契约 PaymentSplit。 */
    record SplitItem(String splitNo, String channelAccountId, Money amount, Money subsidy) {}

    /** @param email 商家邮箱（个人信息，toString 不输出） */
    record SellerAccountCommand(String provider, String sellerRef, String email, String displayName, String country) {

        @Override
        public String toString() {
            return "SellerAccountCommand[provider=" + provider + ", sellerRef=" + sellerRef + "]";
        }
    }

    /**
     * @param status ONBOARDING 资料没交齐 / REVIEWING 渠道审核中 / ACTIVE 可收款 / DISABLED 停用
     * @param requirements 渠道还要补的资料名称
     */
    record SellerAccountView(String channelAccountId, String status, List<String> requirements) {}

    /**
     * @param attempt 从 1 起，渠道明确拒绝后加一；结果未知时用原值重发
     * @param resend 之前发过
     */
    record SellerTransferCommand(
            String provider, String transferNo, int attempt, boolean resend, String channelAccountId, Money amount) {}

    /** @param channelTransferId 原转账的渠道单号；其余同 {@link SellerTransferCommand} */
    record SellerReversalCommand(
            String provider, String reversalNo, int attempt, boolean resend, String channelTransferId, Money amount) {}

    /** @param outcome DONE / PROCESSING（只有分账）/ INSUFFICIENT_BALANCE / REJECTED；@param code 渠道错误码 */
    record SellerTransferResult(String outcome, String channelId, String code) {}
}
