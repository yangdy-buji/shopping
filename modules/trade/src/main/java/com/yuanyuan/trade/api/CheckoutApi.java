package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.common.paytoken.RiskTicket;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.product.api.ExtAttrOption;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 结算：结算会话 + 操作列表 + 提交（交易“服务接口”CheckoutApi；专题“结算页与购物车组件化协议”§3–§5、§8）。调用方 web-buyer，
 * 由其 CheckoutPageAssembler 把 CheckoutResult 组装为页面组件树；交易不感知页面结构。
 * 会话存 Redis trade:checkout:session:{sid}（30 分钟，活动续期），只存买家选择；每次计算按 CONFIRM 模式重算并生成新的 submitToken（10 分钟）与计价快照。
 *
 * <p>“下单即支付”由交易 CheckoutApplicationService 编排：submit 在同一本地事务内（限购计数、营销 lock、库存 sourceAndLock）落单，
 * 事务提交后依次调支付 startPayment(payableToken) → preparePaymentMethod → 本接口 checkPaymentRisk 签发 riskTicket → 支付 confirmPayment。
 */
public interface CheckoutApi {

    /** FROM_CART / BUY_NOW / REORDER（REORDER 一期可选），创建会话并首算。地址为空取默认地址。 */
    CheckoutResult createSession(CreateSessionCommand cmd);

    /** 刷新页面：按会话输入与最新价格、库存重算，version 不变（生成新的 submitToken，旧的作废）。过期 CHECKOUT_SESSION_EXPIRED（details 带 source）。 */
    CheckoutResult getSession(long userId, String sid);

    /**
     * 一组 {@link CheckoutAction}，同批原子：任一失败执行已完成操作的撤销动作、会话保持原样；成功 version + 1。
     * 版本不一致 CHECKOUT_VERSION_CONFLICT（details 带最新结果）；未知类型 CHECKOUT_ACTION_UNSUPPORTED；校验失败 CHECKOUT_ACTION_INVALID（带序号与原因）。
     */
    CheckoutResult applyActions(ApplyActionsCommand cmd);

    /**
     * 提交并支付；幂等键 submitToken（已落单则返回第一次的结果）。SUBMIT 模式重算并与快照、expectedPayAmount 比对：
     * 不一致或快照过期返回 TRADE_PRICE_CHANGED（details 带最新 CheckoutResult 与新 submitToken，会话保留）；阻断警告 TRADE_SUBMIT_BLOCKED；
     * 主商品缺货 TRADE_STOCK_NOT_ENOUGH。提交成功删除会话与结果缓存，按 lines.cartItemId 删除来源购物车行。
     */
    SubmitOrderView submit(SubmitOrderCommand cmd);

    /**
     * 付款确认前的风控（CheckoutApplicationService 编排调用）：按支付方式身份限购（CountDimension.CARD）、用户风控 assess(CONFIRM_PAYMENT)、
     * 营销 checkIdentityOnPay；回填 purchase_record.payment_identity 并签发 riskTicket（ALLOW / CHALLENGE / BLOCK 都签发）。
     */
    RiskTicketView checkPaymentRisk(CheckPaymentRiskCommand cmd);

    /** 提交超时后由前端经 web-buyer 轮询：PROCESSING 处理中 / CREATED 已成单（带父单号与支付结果）/ ABORTED 废单（带原因）。 */
    SubmitResultView getSubmitResult(long userId, String submitToken);

    /**
     * 买家点 PayPal 按钮（迭代 5 切片 5E；支付“PayPal 渠道”支付时序第 1 步）：按本 submitToken 的 CONFIRM 快照应付金额经支付建 PayPal 订单
     * （intent = CAPTURE，绑定买家），返回订单号给 PayPal JS SDK / 模拟批准页。买家批准后前端用同一 submitToken 提交，
     * paymentMethod = (PAYPAL, PayPal 订单号)；提交时价格变化照常 TRADE_PRICE_CHANGED（不会先扣款）。幂等：同一会话同一 token 返回同一订单。
     * token 不是会话当前 token 或快照已过期 CHECKOUT_SUBMIT_TOKEN_INVALID；PayPal 未配置 PAY_CAPABILITY_UNSUPPORTED。
     */
    WalletOrderView createPayPalOrder(long userId, String sid, String submitToken);

    /** 会话里有没有平台入驻商家的商品；有的话只能用能把货款给到商家的支付方式（iteration-5 #1071）。 */
    boolean marketplace(long userId, String sid);

    /** 会话现在选的配送方式：PICKUP 自提、INSTANT 同城即时配送、DELIVERY 快递；会话不存在（过期或已提交）或没有要配送的商品时为空。只读，不重算。 */
    Optional<String> fulfillMode(long userId, String sid);

    /**
     * PayPal 订单（落单前建好、待买家批准）。
     *
     * @param orderId PayPal 订单号（JS SDK createOrder 的返回值）
     * @param approveUrl 批准页地址（mock 环境用；真实环境前端用 JS SDK）
     */
    record WalletOrderView(String provider, String orderId, String approveUrl, Money amount) {}

    /**
     * @param cartItemIds FROM_CART 时勾选的购物车行
     * @param buyNowLines BUY_NOW 时的行
     * @param reorderNo REORDER 时的原订单号
     * @param addressId 为空取默认地址
     */
    record CreateSessionCommand(
            long userId,
            CheckoutSource source,
            List<Long> cartItemIds,
            List<BuyNowLine> buyNowLines,
            String reorderNo,
            Long addressId,
            String deviceId,
            String clientIp) {}

    /** @param requestSeq 前端递增序号，响应原样回显，前端只采用最新序号 */
    record ApplyActionsCommand(
            long userId,
            String sid,
            long expectVersion,
            List<CheckoutAction> actions,
            long requestSeq,
            String deviceId,
            String clientIp) {}

    /** @param planId 订阅方案（二期），一期为空 */
    record BuyNowLine(
            long offerId,
            Long planId,
            List<Long> optionalServiceOfferIds,
            Quantity quantity,
            Map<String, String> extAttrs) {}

    /**
     * 结算会话的一次计算结果（领域结果，不含展示结构）。设计的 autoRenewDisclosures（订阅披露）随二期订阅加入；
     * 设计未给出收货地址与已用优惠码，结算页地址组件与优惠码组件需要，补充 addressId / shipTo / promoCodes（变更 #25）。
     *
     * @param submitToken 本次计算的提交令牌（10 分钟；同一会话只保留最新的）
     * @param groups 预拆单分组，一个分组提交后成为一张子单
     * @param warnings 计价警告（blocking 的在提交时拒绝）
     * @param riskChallenge 风控要求人机验证时返回，否则为空
     * @param changes 与上次计算相比的变化
     * @param allowedActions 各行、分组、券当前可执行的操作，由 web-buyer 挂到组件上
     */
    record CheckoutResult(
            String sid,
            CheckoutSource source,
            long version,
            Instant expireAt,
            String submitToken,
            Long addressId,
            ReceiverSnapshot shipTo,
            List<SplitGroupView> groups,
            PriceBreakdownView price,
            List<CouponOptionView> couponOptions,
            List<PromoCodeView> promoCodes,
            List<PriceWarning> warnings,
            RiskChallenge riskChallenge,
            long requestSeq,
            List<PriceChange> changes,
            List<ActionPermission> allowedActions,
            List<CheckoutServiceOption> serviceOptions,
            List<SlotPickerView> slotPickers,
            PickupView pickup,
            InstantView instant) {

        /** 即时配送之前的构造。 */
        public CheckoutResult(
                String sid,
                CheckoutSource source,
                long version,
                Instant expireAt,
                String submitToken,
                Long addressId,
                ReceiverSnapshot shipTo,
                List<SplitGroupView> groups,
                PriceBreakdownView price,
                List<CouponOptionView> couponOptions,
                List<PromoCodeView> promoCodes,
                List<PriceWarning> warnings,
                RiskChallenge riskChallenge,
                long requestSeq,
                List<PriceChange> changes,
                List<ActionPermission> allowedActions,
                List<CheckoutServiceOption> serviceOptions,
                List<SlotPickerView> slotPickers,
                PickupView pickup) {
            this(
                    sid,
                    source,
                    version,
                    expireAt,
                    submitToken,
                    addressId,
                    shipTo,
                    groups,
                    price,
                    couponOptions,
                    promoCodes,
                    warnings,
                    riskChallenge,
                    requestSeq,
                    changes,
                    allowedActions,
                    serviceOptions,
                    slotPickers,
                    pickup,
                    null);
        }

        /** 门店自提之前的构造。 */
        public CheckoutResult(
                String sid,
                CheckoutSource source,
                long version,
                Instant expireAt,
                String submitToken,
                Long addressId,
                ReceiverSnapshot shipTo,
                List<SplitGroupView> groups,
                PriceBreakdownView price,
                List<CouponOptionView> couponOptions,
                List<PromoCodeView> promoCodes,
                List<PriceWarning> warnings,
                RiskChallenge riskChallenge,
                long requestSeq,
                List<PriceChange> changes,
                List<ActionPermission> allowedActions,
                List<CheckoutServiceOption> serviceOptions,
                List<SlotPickerView> slotPickers) {
            this(
                    sid,
                    source,
                    version,
                    expireAt,
                    submitToken,
                    addressId,
                    shipTo,
                    groups,
                    price,
                    couponOptions,
                    promoCodes,
                    warnings,
                    riskChallenge,
                    requestSeq,
                    changes,
                    allowedActions,
                    serviceOptions,
                    slotPickers,
                    null);
        }

        /** 买家当前选了到店自提。 */
        public boolean pickupSelected() {
            return pickup != null && pickup.selected();
        }

        /** 买家当前选的配送方式 DELIVERY / PICKUP / INSTANT。 */
        public String selectedMode() {
            if (pickupSelected()) {
                return CheckoutAction.SetFulfillMode.PICKUP;
            }
            return instant != null && instant.selected()
                    ? CheckoutAction.SetFulfillMode.INSTANT
                    : CheckoutAction.SetFulfillMode.DELIVERY;
        }

        public CheckoutResult withFulfillModes(PickupView nextPickup, InstantView nextInstant) {
            return new CheckoutResult(
                    sid,
                    source,
                    version,
                    expireAt,
                    submitToken,
                    addressId,
                    shipTo,
                    groups,
                    price,
                    couponOptions,
                    promoCodes,
                    warnings,
                    riskChallenge,
                    requestSeq,
                    changes,
                    allowedActions,
                    serviceOptions,
                    slotPickers,
                    nextPickup,
                    nextInstant);
        }

        /** 无服务的构造（迭代 6 之前；Redis 旧结果反序列化后两个列表为空）。 */
        public CheckoutResult(
                String sid,
                CheckoutSource source,
                long version,
                Instant expireAt,
                String submitToken,
                Long addressId,
                ReceiverSnapshot shipTo,
                List<SplitGroupView> groups,
                PriceBreakdownView price,
                List<CouponOptionView> couponOptions,
                List<PromoCodeView> promoCodes,
                List<PriceWarning> warnings,
                RiskChallenge riskChallenge,
                long requestSeq,
                List<PriceChange> changes,
                List<ActionPermission> allowedActions) {
            this(
                    sid,
                    source,
                    version,
                    expireAt,
                    submitToken,
                    addressId,
                    shipTo,
                    groups,
                    price,
                    couponOptions,
                    promoCodes,
                    warnings,
                    riskChallenge,
                    requestSeq,
                    changes,
                    allowedActions,
                    List.of(),
                    List.of());
        }

        public CheckoutResult withServices(List<CheckoutServiceOption> options, List<SlotPickerView> pickers) {
            return new CheckoutResult(
                    sid,
                    source,
                    version,
                    expireAt,
                    submitToken,
                    addressId,
                    shipTo,
                    groups,
                    price,
                    couponOptions,
                    promoCodes,
                    warnings,
                    riskChallenge,
                    requestSeq,
                    changes,
                    allowedActions,
                    options,
                    pickers,
                    pickup,
                    instant);
        }
    }

    /** 到店自提须同意的条款版本：逾期未取不退款；提交时放进 acceptedTermsVersions，随子单保存。文字有实质变化时换版本号。 */
    String PICKUP_TERMS = "PICKUP_NO_REFUND_V2";

    /**
     * 到店自提（cn-#144）；这一单没有可自提的门店时 CheckoutResult.pickup 为空，页面不出现自提。
     *
     * @param store 门店；选过的门店已不可用时为空
     * @param reason 不可自提的原因码：STORE_UNAVAILABLE / MULTIPLE_SELLERS / SERVICE_ITEMS / ITEM_EXCLUDED / STOCK_SHORT，可自提为空
     * @param shortLineKeys 造成不可自提的商品行（门店不够或不支持自提）
     * @param pickupOnly 有商品只能到店自提（生鲜，cn-#147），不能选快递
     * @param selfService 这一单可以自助扫码取件（门店开启且实付不超过上限）
     */
    record PickupView(
            com.yuanyuan.fulfillment.api.PickupApi.PickupStore store,
            boolean selected,
            String reason,
            List<String> shortLineKeys,
            boolean selfService,
            String contactName,
            String contactPhone,
            boolean pickupOnly) {
        @Override
        public String toString() {
            return "PickupView[selected=" + selected + ", reason=" + reason + "]";
        }
    }

    /**
     * 同城即时配送（cn-#170）；这一单没有开通即时配送的门店时 CheckoutResult.instant 为空，页面不出现。
     *
     * @param reason 不能送的原因码：NO_ADDRESS / NO_LOCATION / OUT_OF_RANGE / STORE_CLOSED / BELOW_MINIMUM / TOO_HEAVY / MULTIPLE_SELLERS /
     *     SERVICE_ITEMS / ITEM_EXCLUDED / STOCK_SHORT / STORE_UNAVAILABLE，能送为空
     * @param lineKeys 造成不能送的商品行
     * @param distanceMeters 门店到收货位置的直线距离；不知道为空
     * @param fee 配送费；不能送时可能为空
     * @param minAmount 起送价，不限为空
     * @param readyAt 现在付款的话预计何时从门店送出；门店不在营业时为空
     */
    record InstantView(
            boolean selected,
            String reason,
            List<String> lineKeys,
            String storeName,
            Integer distanceMeters,
            Money fee,
            Money minAmount,
            Instant readyAt) {}

    /**
     * 结算页的服务选项（专题 09 service 组件，迭代 6 切片 6A）。
     *
     * @param lineKey 主商品行
     * @param kind 服务类型
     * @param mode INCLUDED / OPTIONAL
     * @param unitPrice 单价（INCLUDED 为 0；未定价为空）
     * @param covered 当前收货地可提供
     * @param requiresSlot 送装一体：须选时段
     * @param completedServiceRefund 主商品退货时已完工服务费的规则（下单前公示）
     */
    record CheckoutServiceOption(
            String lineKey,
            long serviceOfferId,
            String kind,
            String title,
            String mode,
            Money unitPrice,
            boolean selected,
            boolean covered,
            boolean requiresSlot,
            String exclusiveGroup,
            List<String> includes,
            List<String> excludes,
            String completedServiceRefund) {}

    /** 送装一体服务行的可约时段（专题 09 slotPicker），选中即发 HOLD_SLOT。 */
    record SlotPickerView(
            String serviceLineKey,
            String serviceName,
            List<com.yuanyuan.fulfillment.api.ServiceAppointmentApi.SlotView> slots,
            Long selectedSlotId,
            String holdNo) {}

    /**
     * 结算页分组 = 预拆单结果。
     *
     * @param fulfillmentType PHYSICAL / VOUCHER / CREDENTIAL / SUBSCRIPTION
     * @param warehouseDisplayName 如 "Ships from NJ"（英文兜底），虚拟分组为空；买家页面按请求语言用 warehouseState 重新取文案
     * @param shippingMethodOptions 可选配送方式（STANDARD / EXPEDITED）
     * @param warehouseState 发货仓的州 / 省（美国两位代码，中国省份名），虚拟分组为空；接口层据此本地化“发货地”（中国站 C5-2，cn-#55）
     */
    record SplitGroupView(
            String groupKey,
            long sellerId,
            String shopName,
            FulfillmentType fulfillmentType,
            DeliveryBy deliveryBy,
            String warehouseDisplayName,
            boolean needsShipping,
            List<String> shippingMethodOptions,
            String shippingMethod,
            Money freight,
            DeliveryEstimateView deliveryEstimate,
            List<CheckoutLineView> lines,
            List<CartApi.PromoHint> hints,
            String warehouseState) {
        public SplitGroupView(
                String groupKey,
                long sellerId,
                String shopName,
                FulfillmentType fulfillmentType,
                DeliveryBy deliveryBy,
                String warehouseDisplayName,
                boolean needsShipping,
                List<String> shippingMethodOptions,
                String shippingMethod,
                Money freight,
                DeliveryEstimateView deliveryEstimate,
                List<CheckoutLineView> lines,
                List<CartApi.PromoHint> hints) {
            this(
                    groupKey,
                    sellerId,
                    shopName,
                    fulfillmentType,
                    deliveryBy,
                    warehouseDisplayName,
                    needsShipping,
                    shippingMethodOptions,
                    shippingMethod,
                    freight,
                    deliveryEstimate,
                    lines,
                    hints,
                    null);
        }

        public SplitGroupView(
                String groupKey,
                long sellerId,
                String shopName,
                FulfillmentType fulfillmentType,
                DeliveryBy deliveryBy,
                String warehouseDisplayName,
                boolean needsShipping,
                List<String> shippingMethodOptions,
                String shippingMethod,
                Money freight,
                DeliveryEstimateView deliveryEstimate,
                List<CheckoutLineView> lines) {
            this(
                    groupKey,
                    sellerId,
                    shopName,
                    fulfillmentType,
                    deliveryBy,
                    warehouseDisplayName,
                    needsShipping,
                    shippingMethodOptions,
                    shippingMethod,
                    freight,
                    deliveryEstimate,
                    lines,
                    List.of());
        }
    }

    /**
     * 结算行（设计 SplitGroupView.lines 复用订单 LineView，但结算阶段没有 itemId，只有 lineKey，单独定义，变更 #25）。
     *
     * @param lineKey 购物车行键或立即购买键（bn-…）；服务行 = 主行键 + ":" + serviceOfferId；赠品行 = "gift:" + promotionId + ":" + offerId
     * @param discount 正数的优惠合计
     * @param maxPurchasable 可售量与限购剩余取小
     * @param attrOptions 该 offer 当前可选的买家属性（行内编辑器用）
     * @param unresolvedAttrs 还需买家处理的属性 code（必选没选，或已选的值不再可选），同时给阻断警告 ATTR_REQUIRED
     * @param returnable 商品退货政策是否支持无理由退货（中国站结算页标“不支持七天无理由”，C4-2c，cn-#45）；商品快照没有政策时为 null
     * @param qualityHours 生鲜：签收或自提后多少小时内可按质量问题申请仅退款（cn-#145）；不是生鲜为 null
     */
    record CheckoutLineView(
            String lineKey,
            ItemType itemType,
            String parentLineKey,
            long offerId,
            long productId,
            String title,
            String image,
            List<SaleAttr> saleAttrs,
            Money unitPrice,
            Money regularPrice,
            Quantity quantity,
            Money itemAmount,
            Money discount,
            Money tax,
            Money payAmount,
            Quantity maxPurchasable,
            Map<String, String> extAttrs,
            List<ExtAttrOption> attrOptions,
            List<String> unresolvedAttrs,
            Boolean returnable,
            Long familyId,
            Integer qualityHours) {
        public CheckoutLineView {
            attrOptions = attrOptions == null ? List.of() : List.copyOf(attrOptions);
            unresolvedAttrs = unresolvedAttrs == null ? List.of() : List.copyOf(unresolvedAttrs);
        }

        /** 旧签名：没有生鲜质量问题时限（cn-#145）。 */
        public CheckoutLineView(
                String lineKey,
                ItemType itemType,
                String parentLineKey,
                long offerId,
                long productId,
                String title,
                String image,
                List<SaleAttr> saleAttrs,
                Money unitPrice,
                Money regularPrice,
                Quantity quantity,
                Money itemAmount,
                Money discount,
                Money tax,
                Money payAmount,
                Quantity maxPurchasable,
                Map<String, String> extAttrs,
                List<ExtAttrOption> attrOptions,
                List<String> unresolvedAttrs,
                Boolean returnable,
                Long familyId) {
            this(
                    lineKey,
                    itemType,
                    parentLineKey,
                    offerId,
                    productId,
                    title,
                    image,
                    saleAttrs,
                    unitPrice,
                    regularPrice,
                    quantity,
                    itemAmount,
                    discount,
                    tax,
                    payAmount,
                    maxPurchasable,
                    extAttrs,
                    attrOptions,
                    unresolvedAttrs,
                    returnable,
                    familyId,
                    null);
        }

        /** 旧签名：没有商品族 id（小程序审计 S2，cn-#58 追加；商品已下线取不到时为 null）。 */
        public CheckoutLineView(
                String lineKey,
                ItemType itemType,
                String parentLineKey,
                long offerId,
                long productId,
                String title,
                String image,
                List<SaleAttr> saleAttrs,
                Money unitPrice,
                Money regularPrice,
                Quantity quantity,
                Money itemAmount,
                Money discount,
                Money tax,
                Money payAmount,
                Quantity maxPurchasable,
                Map<String, String> extAttrs,
                List<ExtAttrOption> attrOptions,
                List<String> unresolvedAttrs,
                Boolean returnable) {
            this(
                    lineKey,
                    itemType,
                    parentLineKey,
                    offerId,
                    productId,
                    title,
                    image,
                    saleAttrs,
                    unitPrice,
                    regularPrice,
                    quantity,
                    itemAmount,
                    discount,
                    tax,
                    payAmount,
                    maxPurchasable,
                    extAttrs,
                    attrOptions,
                    unresolvedAttrs,
                    returnable,
                    null);
        }

        /** 旧签名：没有退货政策标记。 */
        public CheckoutLineView(
                String lineKey,
                ItemType itemType,
                String parentLineKey,
                long offerId,
                long productId,
                String title,
                String image,
                List<SaleAttr> saleAttrs,
                Money unitPrice,
                Money regularPrice,
                Quantity quantity,
                Money itemAmount,
                Money discount,
                Money tax,
                Money payAmount,
                Quantity maxPurchasable,
                Map<String, String> extAttrs,
                List<ExtAttrOption> attrOptions,
                List<String> unresolvedAttrs) {
            this(
                    lineKey,
                    itemType,
                    parentLineKey,
                    offerId,
                    productId,
                    title,
                    image,
                    saleAttrs,
                    unitPrice,
                    regularPrice,
                    quantity,
                    itemAmount,
                    discount,
                    tax,
                    payAmount,
                    maxPurchasable,
                    extAttrs,
                    attrOptions,
                    unresolvedAttrs,
                    null);
        }

        /** 旧签名：没有可选属性。 */
        public CheckoutLineView(
                String lineKey,
                ItemType itemType,
                String parentLineKey,
                long offerId,
                long productId,
                String title,
                String image,
                List<SaleAttr> saleAttrs,
                Money unitPrice,
                Money regularPrice,
                Quantity quantity,
                Money itemAmount,
                Money discount,
                Money tax,
                Money payAmount,
                Quantity maxPurchasable,
                Map<String, String> extAttrs) {
            this(
                    lineKey,
                    itemType,
                    parentLineKey,
                    offerId,
                    productId,
                    title,
                    image,
                    saleAttrs,
                    unitPrice,
                    regularPrice,
                    quantity,
                    itemAmount,
                    discount,
                    tax,
                    payAmount,
                    maxPurchasable,
                    extAttrs,
                    List.of(),
                    List.of());
        }
    }

    /**
     * 来自履约 estimateDelivery。
     *
     * @param carrierCode 日期来自承运商时为它的标准码（SF，cn-#126）；按平台时效表估算时为空
     */
    record DeliveryEstimateView(LocalDate earliest, LocalDate latest, boolean beforeCutoff, String carrierCode) {
        public DeliveryEstimateView(LocalDate earliest, LocalDate latest, boolean beforeCutoff) {
            this(earliest, latest, beforeCutoff, null);
        }
    }

    record CouponOptionView(
            long couponId, String name, Money discount, boolean selected, boolean usable, String unusableReason) {}

    /**
     * 优惠码校验结果（提示文案 I18N 第二阶段 · 交易，iteration-4 #292）：message 为英文兜底；messageKey + args 由接口层按 Locale 解析
     * （营销给出的原因码对应的 key，见 PromotionCalcApi.PromoCodeOutcome）。旧数据只有 message。
     */
    record PromoCodeView(String code, boolean valid, String message, String messageKey, List<String> args) {
        public PromoCodeView {
            args = args == null ? List.of() : List.copyOf(args);
        }

        public PromoCodeView(String code, boolean valid, String message) {
            this(code, valid, message, null, List.of());
        }

        /** 按资源 key 构造，英文兜底取基础资源文件。 */
        public static PromoCodeView keyed(String code, boolean valid, MessageText text) {
            return new PromoCodeView(code, valid, DefaultMessages.find(text).orElse(null), text.key(), text.args());
        }
    }

    /** 风控要求人机验证时返回。 */
    record RiskChallenge(String type, String siteKey) {}

    /**
     * @param code FREIGHT_CHANGED / TAX_CHANGED / COUPON_DROPPED / QTY_CAPPED / GIFT_UNAVAILABLE / PRICE_CHANGED / PROMO_CHANGED /
     *     EXT_ATTR_DROPPED / GROUP_CHANGED / MERGED
     * @param amountDelta 金额变化，可空
     */
    record PriceChange(
            String code, String lineKey, String message, Money amountDelta, String messageKey, List<String> args) {
        public PriceChange {
            args = args == null ? List.of() : List.copyOf(args);
        }

        /** 固定文案、无 key（旧签名，Redis 里旧的结算结果按此读出）。 */
        public PriceChange(String code, String lineKey, String message, Money amountDelta) {
            this(code, lineKey, message, amountDelta, null, List.of());
        }

        /**
         * 按资源 key 构造（{@code price.change.CODE[.variant]}，提示文案 I18N 第二阶段 · 交易，iteration-4 #291）：
         * message 是构造时从基础资源文件取的英文兜底（结算结果缓存在 Redis，滚动发布期间旧代码只认 message），接口层按 Locale 解析 key。
         */
        public static PriceChange keyed(String code, String lineKey, MessageText text, Money amountDelta) {
            return new PriceChange(
                    code, lineKey, DefaultMessages.find(text).orElse(null), amountDelta, text.key(), text.args());
        }
    }

    /**
     * 两份设计的提交命令字段不同（交易页：expectedPayAmount、acceptedTermsVersions、marketingSmsOptIn；组件化协议页：expectedPayable、termsVersion、
     * deviceId、clientIp），取并集（变更 #25）。
     *
     * @param expectedPayAmount 前端看到的应付金额
     * @param acceptedTermsVersions 本次勾选同意的条款版本
     * @param captchaToken 风控 CHALLENGE 时的人机验证令牌
     * @param marketingSmsOptIn 结算页勾选的营销短信同意（consent_source = CHECKOUT_SMS_OPTIN）
     * @param anonId 匿名访客 id（买家站第一方 Cookie yy_aid，可空）：落单时写入各子单 ext_attrs 的 plat.anon_id，供订单归因（平台 SPI K1，评审页 B10）
     */
    record SubmitOrderCommand(
            long userId,
            String sid,
            long expectVersion,
            String submitToken,
            Money expectedPayAmount,
            List<String> acceptedTermsVersions,
            String captchaToken,
            boolean marketingSmsOptIn,
            PaymentMethodConfirmation paymentMethod,
            String deviceId,
            String clientIp,
            String sessionId,
            String anonId) {

        /** 平台 SPI K1 之前的签名（无匿名访客 id）。 */
        public SubmitOrderCommand(
                long userId,
                String sid,
                long expectVersion,
                String submitToken,
                Money expectedPayAmount,
                List<String> acceptedTermsVersions,
                String captchaToken,
                boolean marketingSmsOptIn,
                PaymentMethodConfirmation paymentMethod,
                String deviceId,
                String clientIp,
                String sessionId) {
            this(
                    userId,
                    sid,
                    expectVersion,
                    submitToken,
                    expectedPayAmount,
                    acceptedTermsVersions,
                    captchaToken,
                    marketingSmsOptIn,
                    paymentMethod,
                    deviceId,
                    clientIp,
                    sessionId,
                    null);
        }
    }

    /**
     * 支付方式确认凭证。
     *
     * @param methodType CARD / APPLE_PAY / GOOGLE_PAY / PAYPAL / WECHAT_PAY（中国站 C3-1c）/ ALIPAY（C3-2）
     * @param confirmationRef Stripe ConfirmationToken 或 PayPal 授权结果；使用已保存的卡、微信支付时为空
     * @param savedMethodId 使用已保存的卡（支付 SavedMethodApi 的 id；切片 P A28，变更 iteration-4 #366）
     * @param savePaymentMethod 保存本次的卡（买家勾选“保存此卡”，支付以 setup_future_usage = on_session 创建）
     * @param payerOpenId 微信支付付款人 openid：接口层按登录用户与发起端经用户模块查得（cn-#31），不取买家请求体
     * @param clientType 发起端 web / miniprogram / app（请求头 X-Client-Type）
     */
    record PaymentMethodConfirmation(
            String methodType,
            String confirmationRef,
            Long savedMethodId,
            boolean savePaymentMethod,
            String payerOpenId,
            String clientType) {

        /** 迭代 2 的构造器（新卡、不保存），保持源码兼容。 */
        public PaymentMethodConfirmation(String methodType, String confirmationRef) {
            this(methodType, confirmationRef, null, false);
        }

        /** 中国站 C3-1c 之前的形状：没有付款人 openid 与发起端。 */
        public PaymentMethodConfirmation(
                String methodType, String confirmationRef, Long savedMethodId, boolean savePaymentMethod) {
            this(methodType, confirmationRef, savedMethodId, savePaymentMethod, null, null);
        }

        /** 有可用的支付方式：确认令牌或已保存的卡；微信支付、支付宝不需要前端令牌（start 即下发调起参数、二维码或跳转地址）。 */
        public boolean present() {
            return paidInChannel() || savedMethodId != null || confirmationRef != null && !confirmationRef.isBlank();
        }

        public boolean wechatPay() {
            return "WECHAT_PAY".equalsIgnoreCase(methodType);
        }

        public boolean alipay() {
            return "ALIPAY".equalsIgnoreCase(methodType);
        }

        /** 买家在渠道侧付款、没有服务端确认的方式（微信支付、支付宝，cn-#31、#32）。 */
        public boolean paidInChannel() {
            return wechatPay() || alipay();
        }

        /** 确认令牌与 openid 不进日志。 */
        @Override
        public String toString() {
            return "PaymentMethodConfirmation[methodType=" + methodType + ", confirmationRef="
                    + (confirmationRef == null ? null : "***") + ", savedMethodId=" + savedMethodId
                    + ", savePaymentMethod="
                    + savePaymentMethod + ", payerOpenId=" + (payerOpenId == null ? null : "***") + ", clientType="
                    + clientType + "]";
        }
    }

    /**
     * 提交结果（两份设计取并集，变更 #25）。
     *
     * @param payableToken 去支付校验与重新支付用
     * @param paymentStatus SUCCEEDED / REQUIRES_ACTION / FAILED / PROCESSING
     * @param nextActionClientSecret REQUIRES_ACTION（3DS）时前端 handleNextAction 用；也是下一步动作的值
     * @param failReason 支付失败原因（面向买家的通用提示码）
     * @param nextActionType 下一步动作类型：CLIENT_SECRET（3DS）、WECHAT_JSAPI（wx.requestPayment 参数包）、QR_CODE（微信扫码
     *     code_url）；为空即 CLIENT_SECRET（中国站 C3-1c，cn-#31）
     */
    record SubmitOrderView(
            String parentOrderNo,
            List<String> orderNos,
            Money payAmount,
            Instant payDeadline,
            PayableToken payableToken,
            String payNo,
            String paymentStatus,
            String nextActionClientSecret,
            String failReason,
            String nextActionType) {

        /** 中国站 C3-1c 之前的形状：下一步动作只有 3DS 的 client_secret。 */
        public SubmitOrderView(
                String parentOrderNo,
                List<String> orderNos,
                Money payAmount,
                Instant payDeadline,
                PayableToken payableToken,
                String payNo,
                String paymentStatus,
                String nextActionClientSecret,
                String failReason) {
            this(
                    parentOrderNo,
                    orderNos,
                    payAmount,
                    payDeadline,
                    payableToken,
                    payNo,
                    paymentStatus,
                    nextActionClientSecret,
                    failReason,
                    null);
        }
    }

    /** @param status PROCESSING / CREATED / ABORTED */
    record SubmitResultView(String status, String parentOrderNo, SubmitOrderView order, String abortReason) {}

    /**
     * @param paymentIdentity 支付方式身份哈希（来自支付 preparePaymentMethod）
     * @param txnNo 支付尝试流水号（riskTicket 绑定）
     * @param paymentIdentityType 支付方式身份类型 CARD / PAYPAL（迭代 5 切片 5E；风控黑名单与计频按“类型:哈希”区分，见 RiskApi.ATTR_PAYMENT_TYPE）
     */
    record CheckPaymentRiskCommand(
            long userId,
            String parentOrderNo,
            String txnNo,
            String paymentIdentity,
            String clientIp,
            String sessionId,
            String deviceId,
            String paymentIdentityType) {

        /** 迭代 2 的构造器（支付方式身份类型按 CARD），保持源码兼容。 */
        public CheckPaymentRiskCommand(
                long userId,
                String parentOrderNo,
                String txnNo,
                String paymentIdentity,
                String clientIp,
                String sessionId,
                String deviceId) {
            this(userId, parentOrderNo, txnNo, paymentIdentity, clientIp, sessionId, deviceId, "CARD");
        }
    }

    /**
     * @param decision ALLOW / CHALLENGE / BLOCK
     * @param riskTicket 签发的票据（设计为签名字符串，这里直接用 common.paytoken.RiskTicket record，交易传给支付 confirmPayment 验签）
     */
    record RiskTicketView(String decision, String reasonCode, RiskTicket riskTicket, String message) {}
}
