package com.yuanyuan.promotion.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.FulfillmentType;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 优惠计算与占用（营销“服务接口（Java）”PromotionCalcApi）：调用方为交易计价流水线（ORDER_PROMOTION 步骤）与提交订单；lock 在交易提交的本地事务内同步调用。
 * 核销（OrderPaid）与释放（OrderClosed）由事件监听驱动，markUsed / release 供补偿与人工修复。本模块不调用库存：赠品是否有货由交易传入 unavailableGiftOfferIds。
 *
 * <p>迭代 2：由空实现提供（quote 不命中任何活动、券候选为空；优惠码只做 SPI 桩：返回 valid = false 与提示；lock 只登记占用以支持幂等与释放）。
 * 满减、优惠券、包邮、优惠码真实规则随迭代 3（切片 2）；迭代 3 契约追加售后用的 checkGiftReturn 与退款补偿入口 onRefund（default 方法）；
 * 买家券、运营与搜索查询在 BuyerCouponApi / PromotionAdminApi / PromotionQueryApi。
 *
 * <p>行级优惠分摊（LineAllocation，含出资方与券用途）由交易写入 order_amount_detail；部分退款时售后按交易 getRefundable 的组件余额用
 * shop-pricing-core RefundCalculator.split 拆回各项优惠，营销不另提供分摊查询（变更 iteration-3 #28）。
 */
public interface PromotionCalcApi {

    /** 无副作用试算；DISPLAY / CART / CONFIRM / SUBMIT 同一份逻辑，按 request.mode 裁剪范围；行级分摊用 shop-pricing-core Allocator。 */
    QuoteResult quote(QuoteRequest request);

    /**
     * 提交订单时重算并锁定（券、预算、赠品份数、每人限领、新客名额，均为条件更新）；幂等键 parentOrderNo。在交易限购计数之后、库存 sourceAndLock 之前调用；
     * 金额与 expectedDiscount 不一致抛 PROMO_QUOTE_CHANGED；赠品变少不算变化，以返回的 giftLines 为准；父单已释放（tombstone）抛 PROMO_ORDER_ABORTED。
     */
    QuoteResult lock(LockCommand command);

    /** 库存只缺赠品（onlyGiftShort）时由交易调用：去掉该赠品行并释放份数。幂等键 parentOrderNo + giftLineKey。 */
    void dropGift(String parentOrderNo, String giftLineKey);

    /**
     * 付款确认前由交易 checkPaymentRisk 调用：按支付方式身份哈希复核本父单用到的新人券、限领券与买赠限领；超限返回 allowed = false。
     * 幂等键 parentOrderNo + identityHash。
     */
    IdentityCheckResult checkIdentityOnPay(String parentOrderNo, String identityHash);

    /** 补偿入口（正常由 OrderPaid 驱动）；幂等键 parentOrderNo。 */
    void markUsed(String parentOrderNo);

    /** 补偿入口（正常由 OrderClosed 驱动）；未锁定也返回成功并写 tombstone，之后同父单号的 lock 拒绝。 */
    void release(String parentOrderNo);

    /** 按父单号查询占用：NONE / LOCKED / USED / RELEASED，供交易补偿任务判定疑似废单。 */
    UsageStatusView getUsage(String parentOrderNo);

    /**
     * @param buyerId DISPLAY 可空
     * @param freights CONFIRM / SUBMIT 为各拆单分组的基础运费；DISPLAY / CART 为空
     * @param selection null 表示自动选最优
     * @param promoCode 结算页输入的优惠码，可空
     * @param shipTo 判断赠品能否送达；购物车阶段可为默认地址
     * @param unavailableGiftOfferIds 交易按库存可售结果传入的缺货赠品 offer；首次试算为空
     */
    record QuoteRequest(
            QuoteMode mode,
            Long buyerId,
            String currency,
            Instant at,
            List<QuoteLine> lines,
            List<FreightGroup> freights,
            Selection selection,
            String promoCode,
            ShipTo shipTo,
            ClientContext client,
            Set<Long> unavailableGiftOfferIds) {}

    /**
     * @param lineKey 交易侧行标识，分摊结果按它回写
     * @param lineType GOODS / SERVICE；SERVICE 默认不参与
     * @param amount 基础价 × 数量
     * @param tagCodes 行级标签（一期标签未启用，为空）
     */
    record QuoteLine(
            String lineKey,
            Long sellerId,
            Long productId,
            Long offerId,
            Long categoryId,
            Long brandId,
            LineType lineType,
            String parentLineKey,
            FulfillmentType fulfillmentType,
            boolean subscriptionRenewal,
            boolean salePrice,
            Quantity quantity,
            Money amount,
            Set<String> tagCodes) {}

    /** groupKey = 交易拆单分组键；freight 为分摊到该分组的基础运费。 */
    record FreightGroup(String groupKey, Long sellerId, String shippingMethod, Money freight) {}

    /** giftPicks：promotionId → 买家选中的赠品 offerId；缺省选第一个有货的。 */
    record Selection(Long couponId, Long shippingCouponId, boolean noCoupon, Map<Long, List<Long>> giftPicks) {}

    record ShipTo(String country, String state, String zip) {}

    record ClientContext(String deviceId, String ip) {}

    /**
     * @param lineAllocations 含赠品行的 GIFT_PROMO
     * @param totalDiscount 不含 GIFT_PROMO
     * @param quoteId 本次试算 ID，交易存入计价快照
     * @param promotionVersionDigest 命中活动与券模板 version 的摘要
     */
    record QuoteResult(
            List<AppliedPromo> applied,
            List<LineAllocation> lineAllocations,
            List<FreightAllocation> freightAllocations,
            List<CouponOption> couponOptions,
            List<CouponOption> shippingCouponOptions,
            List<GiftGroup> giftGroups,
            List<GiftLine> giftLines,
            Selection chosen,
            List<Nudge> nudges,
            PromoCodeOutcome promoCode,
            Money totalDiscount,
            String quoteId,
            String promotionVersionDigest) {}

    record AppliedPromo(PromoKind kind, String refType, Long refId, String name, Money amount, Bearer bearer) {}

    /** amount 为正数的优惠额；purpose 仅 COUPON。 */
    record LineAllocation(
            String lineKey,
            PromoKind kind,
            String refType,
            Long refId,
            Money amount,
            Bearer bearer,
            CouponPurpose purpose) {}

    record FreightAllocation(String groupKey, String refType, Long refId, Money amount, Bearer bearer) {}

    record CouponOption(
            Long couponId,
            Long templateId,
            String name,
            CouponType type,
            boolean usable,
            Money expectedDiscount,
            UnusableReason reason,
            Money shortfall,
            Instant validTo) {}

    record GiftGroup(
            Long promotionId,
            String name,
            int sets,
            int chooseCount,
            boolean exclusive,
            List<String> triggerLineKeys,
            List<GiftOptionView> options,
            String returnPolicyText) {}

    record GiftOptionView(
            Long offerId,
            String title,
            String imageUrl,
            Money unitValue,
            Quantity qtyPerSet,
            boolean available,
            GiftUnavailableReason reason,
            boolean selected) {}

    /** 赠品行：原价入账，lineAllocations 中有等额 GIFT_PROMO 抵扣到 0。 */
    record GiftLine(
            String giftLineKey,
            Long promotionId,
            Long offerId,
            Quantity quantity,
            Money unitValue,
            List<String> triggerLineKeys,
            Bearer bearer) {}

    /** 凑单提示，如“再买 $6.03 减 $5”。 */
    /**
     * 凑单提示（满减差额、满额包邮差额）。
     *
     * <p>phase1-closeout 切片 T（iteration-4 #331）追加 {@code sellerId} 与文案 key + 参数：交易按卖家填购物车店铺分组提示，web-buyer 按 Locale 解析；
     * {@code text} 是从基础资源文件取的英文兜底（旧调用方与旧数据只有 text）。
     *
     * @param sellerId 活动所属卖家；旧构造器为 null
     * @param messageKey {@code promo.nudge.ORDER_PROMO_QUALIFYING}（参数：差额、优惠额；旧数据为 {@code promo.nudge.ORDER_PROMO}）/ {@code promo.nudge.SHIPPING_PROMO}（参数：差额）
     * @param args 金额为不带货币符号的纯数字字符串（文案里自带 $）
     */
    record Nudge(
            PromoKind kind,
            Long promotionId,
            Money shortfall,
            Money reward,
            String text,
            Long sellerId,
            String messageKey,
            List<String> args) {
        public Nudge {
            args = args == null ? List.of() : List.copyOf(args);
        }

        /** 旧签名：无卖家与文案 key。 */
        public Nudge(PromoKind kind, Long promotionId, Money shortfall, Money reward, String text) {
            this(kind, promotionId, shortfall, reward, text, null, null, List.of());
        }

        /** 按文案 key 构造，英文兜底取基础资源文件。 */
        public static Nudge keyed(
                PromoKind kind, Long promotionId, long sellerId, Money shortfall, Money reward, MessageText text) {
            return new Nudge(
                    kind,
                    promotionId,
                    shortfall,
                    reward,
                    DefaultMessages.find(text).orElse(null),
                    sellerId,
                    text.key(),
                    text.args());
        }

        /** 文案 key 与参数；没有 key（旧数据）时为 null。 */
        public MessageText message() {
            return messageKey == null ? null : new MessageText(messageKey, args);
        }
    }

    /**
     * quote 只校验，不兑换、不占用；lock 时兑换并生成绑定券。
     *
     * <p>提示文案 I18N 第二阶段 · 交易（iteration-4 #292）：营销给出原因码 {@code reason} 与文案 key + 参数，交易结算页与“兑换优惠码”接口按 Locale
     * 解析；{@code message} 是构造时从基础资源文件取的英文兜底（结算结果缓存在 Redis，旧数据只有 message）。
     *
     * @param reason 原因码：APPLIED、INVALID、CHALLENGE_REQUIRED、FULLY_REDEEMED、EXPIRED、NEW_CUSTOMERS_ONLY、ALREADY_USED
     * @param messageKey 文案 key（APPLIED 为 promo.code.APPLIED，其余为 PROMO_CODE_INVALID[.变体] / PROMO_CODE_CHALLENGE_REQUIRED）
     * @param args 文案参数（APPLIED 为券模板名称，运营录入，不含个人信息）
     */
    record PromoCodeOutcome(
            String code, boolean valid, String message, String reason, String messageKey, List<String> args) {
        public PromoCodeOutcome {
            args = args == null ? List.of() : List.copyOf(args);
        }

        /** 固定文案、无原因码与 key（旧签名）。 */
        public PromoCodeOutcome(String code, boolean valid, String message) {
            this(code, valid, message, null, null, List.of());
        }

        /** 按原因码与文案 key 构造，英文兜底取基础资源文件。 */
        public static PromoCodeOutcome of(String code, boolean valid, String reason, MessageText text) {
            return new PromoCodeOutcome(
                    code, valid, DefaultMessages.find(text).orElse(null), reason, text.key(), text.args());
        }

        /** 文案 key 与参数；没有 key（旧数据）时为 null。 */
        public MessageText text() {
            return messageKey == null ? null : new MessageText(messageKey, args);
        }
    }

    record LockCommand(String parentOrderNo, QuoteRequest request, Money expectedDiscount) {}

    /** @param aborted 已有 tombstone */
    record UsageStatusView(String parentOrderNo, String status, boolean aborted) {}

    /** @param reasonCode 如 PROMO_CLAIM_LIMIT_BY_PAYMENT */
    record IdentityCheckResult(boolean allowed, String reasonCode, List<Long> refIds) {}

    // ---------------- 迭代 3 追加 ----------------

    /**
     * 售后试算退赠（无副作用）：退掉这些行后哪些赠品须退回、不退回扣多少；按锁定时留存的赠品行（gift_lines）与剩余参与金额 / 件数重算应得份数，
     * 不受活动后来改规则影响。returning 含本父单此前已退与本次要退的行；返回空列表表示无需退赠品。
     */
    default GiftReturnRequirement checkGiftReturn(GiftReturnQuery query) {
        throw new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /**
     * 退款补偿入口（正常由 AftersaleRefunded 事件驱动）：wholeOrderFullyRefunded 且券在有效期内、模板允许返还时券回到可用（发 CouponReturned）；
     * 部分退款不返还、不扣回满减与包邮；预算不返还（统计用“已用 − 已退分摊”）。幂等键 aftersaleNo。
     */
    default void onRefund(RefundNotice notice) {
        throw new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /** @param lineKey 下单时的计价行键（= 订单行 lineRef） */
    record ReturningLine(String lineKey, Quantity quantity) {}

    record GiftReturnQuery(String parentOrderNo, List<ReturningLine> returning) {}

    /** @param deductIfNotReturned = 下单时留存的原价 × 数量 */
    record GiftReturnItem(
            String giftLineKey, Long promotionId, Long offerId, Quantity qtyToReturn, Money deductIfNotReturned) {}

    /** items 为空 = 无需退赠品。 */
    record GiftReturnRequirement(List<GiftReturnItem> items) {}

    /**
     * @param wholeOrderFullyRefunded 本父单所有 GOODS 行都已退完（以交易退款账本为准，运费是否退不影响）
     * @param refundedAllocations 本次退款拆分中的 ORDER_PROMO / COUPON / GIFT_PROMO 部分（正数）
     * @param bizCode 触发本次退款的售后单所属子单的业务身份（AftersaleRefunded.bizCode），写入 CouponReturned；缺失为空串
     *     （平台 SPI A9，platform-spi #71）
     */
    record RefundNotice(
            String parentOrderNo,
            String aftersaleNo,
            boolean wholeOrderFullyRefunded,
            List<LineAllocation> refundedAllocations,
            String bizCode) {
        public RefundNotice {
            bizCode = bizCode == null ? "" : bizCode;
        }
    }
}
