package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.product.api.ExtAttrOption;
import java.util.List;
import java.util.Map;

/**
 * 购物车（交易“服务接口”CartApi；专题“结算页与购物车组件化协议”§6）：登录与游客共用，调用方 web-buyer。
 * 购物车页的全部修改走 applyActions（类型化操作列表），改完数据后按 CART 模式计价（不算运费与税），返回完整 CartResult（一次往返）。
 * 版本语义：expectVersion 为客户端看到的版本，不一致时不报错，按最新数据执行并返回最新购物车，前端丢弃版本更旧的响应。
 * 游客购物车存 Redis cart:guest:{token}（30 天、最多 50 行，同样维护 version），结算前须登录。
 */
public interface CartApi {

    /** 按店铺分组，含失效行、降价提示与已勾选合计。 */
    CartResult list(CartOwner owner);

    /**
     * 商品页加购：同 offer + 方案 + 服务组合 + 扩展属性合并数量；gift_only、预售、能力位“不可加购”的 offer 拒绝（TRADE_CART_NOT_ALLOWED）；
     * 行数超限 TRADE_CART_FULL。登录购物车同用户同 offer 5 分钟内只发一次 CartItemAdded。
     */
    CartResult add(CartOwner owner, AddCartItemCommand cmd);

    /** 购物车页的全部修改：一组 {@link CartAction}，在一个本地事务内按顺序执行，全部成功才生效。 */
    CartResult applyActions(CartOwner owner, CartActionsCommand cmd);

    /** 同族其他规格的价格、库存、可选状态，供换规格弹层（只读）。 */
    SpecOptionsView specOptions(CartOwner owner, String lineKey);

    /**
     * 商详页规格选择器：每个产品（变体）是否至少有一个可加购的 offer。判定与 {@link #add} 完全相同（快照状态、gift_only、预售、能力位、
     * 有效价、可售量），只返回布尔，不暴露库存数量（变更 iteration-5 #738，UAT E26）。只读，不需要购物车主人。
     */
    Map<Long, Boolean> sellableProducts(List<Long> productIds, Long userId);

    /** 顶部购物车角标：件数（各行数量合计，含失效行），不是行数。 */
    int count(CartOwner owner);

    /** 登录后合并游客购物车，规则同 add；超限行记入 adjustments；合并后删除游客购物车。 */
    CartResult mergeGuest(long userId, String guestCartToken);

    /** 购物车主人：userId 与 guestCartToken 二选一。 */
    record CartOwner(Long userId, String guestCartToken) {}

    /** @param requestSeq 前端递增序号，响应原样回显 */
    record CartActionsCommand(long expectVersion, List<CartAction> actions, long requestSeq) {}

    /**
     * @param planId 方案（订阅二期）；一期为空
     * @param optionalServiceOfferIds 可选服务（迭代 6），一期为空
     * @param extAttrs 买家选择的扩展属性
     */
    record AddCartItemCommand(
            long offerId,
            Long planId,
            List<Long> optionalServiceOfferIds,
            Quantity quantity,
            Map<String, String> extAttrs) {}

    /**
     * @param adjustments 本次被调整的行与原因
     * @param cartAttrs 购物车级参数，仅 buyer_visible
     * @param allowedActions 各行与各店铺当前可执行的操作
     */
    record CartResult(
            long version,
            long requestSeq,
            List<CartShopGroup> groups,
            List<CartLineView> invalidLines,
            CartSummary summary,
            List<CartAdjustment> adjustments,
            Map<String, String> cartAttrs,
            Map<Long, Map<String, String>> sellerAttrs,
            List<ActionPermission> allowedActions) {}

    /** @param code QTY_CAPPED_STOCK / QTY_CAPPED_LIMIT / MERGED / SERVICE_DROPPED / LINE_INVALID / LINES_OVER_LIMIT / ATTR_DROPPED / ATTR_REQUIRED */
    record CartAdjustment(String lineKey, String code, String message, String messageKey, List<String> args) {
        public CartAdjustment {
            args = args == null ? List.of() : List.copyOf(args);
        }

        public CartAdjustment(String lineKey, String code, String message) {
            this(lineKey, code, message, null, List.of());
        }

        /**
         * 按资源 key 构造（{@code cart.adjustment.CODE[.variant]}，提示文案 I18N 第二阶段 · 交易，iteration-4 #291）：
         * message 为英文兜底，接口层按 Locale 解析 key。
         */
        public static CartAdjustment keyed(String lineKey, String code, MessageText text) {
            return new CartAdjustment(lineKey, code, DefaultMessages.find(text).orElse(null), text.key(), text.args());
        }

        /** 换行键（游客购物车行落库后改键），保留文案 key。 */
        public CartAdjustment withLineKey(String newLineKey) {
            return new CartAdjustment(newLineKey, code, message, messageKey, args);
        }
    }

    /**
     * @param promotionHints 凑单提示的英文兜底文案（与 {@code hints} 一一对应；旧调用方只读这个）
     * @param hints 结构化凑单提示（营销 Nudge：差额、可得优惠、文案 key + 参数；web-buyer 按 Locale 解析，iteration-4 #331）
     */
    record CartShopGroup(
            long sellerId,
            String shopName,
            List<CartLineView> lines,
            List<String> promotionHints,
            List<PromoHint> hints) {
        public CartShopGroup {
            promotionHints = promotionHints == null ? List.of() : List.copyOf(promotionHints);
            hints = hints == null ? List.of() : List.copyOf(hints);
        }

        /** 旧签名：无结构化提示。 */
        public CartShopGroup(long sellerId, String shopName, List<CartLineView> lines, List<String> promotionHints) {
            this(sellerId, shopName, lines, promotionHints, List.of());
        }
    }

    /**
     * 凑单提示（购物车店铺分组、PriceCalcApi.cart 共用）。
     *
     * @param kind ORDER_PROMO（满减差额）/ SHIPPING_PROMO（满额包邮差额；CART 模式不算运费优惠，购物车里不会出现）
     * @param shortfall 还差多少达到下一档
     * @param reward 达到后的优惠（满减为档位优惠额，包邮为运费）
     * @param message 英文兜底
     */
    record PromoHint(
            String kind,
            Long promotionId,
            Money shortfall,
            Money reward,
            String message,
            String messageKey,
            List<String> args) {
        public PromoHint {
            args = args == null ? List.of() : List.copyOf(args);
        }
    }

    /**
     * @param lineKey 登录购物车为 cart_item_id；游客为 offerId-planId-serviceKey-attrKey
     * @param cartItemId 游客为 0
     * @param condition 成色（一期 NEW）
     * @param addPrice 加购时的单价，priceDropped 据此判断降价提示
     * @param invalidReason 失效原因（OFFER_UNAVAILABLE / OUT_OF_STOCK / ...），有效行为空
     * @param attrOptions 该 offer 当前可选的买家属性（行内编辑器用）
     * @param unresolvedAttrs 还需买家处理的属性 code（必选没选，或已选的值不再可选）：运营改了必选后，已在购物车的行也能补选，不会到提交才被拦
     */
    record CartLineView(
            String lineKey,
            long cartItemId,
            long offerId,
            long productId,
            long sellerId,
            String sellerSku,
            String condition,
            String title,
            String image,
            List<SaleAttr> saleAttrs,
            Quantity quantity,
            Money currentPrice,
            Money addPrice,
            boolean priceDropped,
            boolean selected,
            String invalidReason,
            Quantity maxPurchasable,
            Map<String, String> extAttrs,
            List<ServiceLineView> services,
            List<GiftHint> giftHints,
            List<ExtAttrOption> attrOptions,
            List<String> unresolvedAttrs,
            Long familyId) {
        public CartLineView {
            attrOptions = attrOptions == null ? List.of() : List.copyOf(attrOptions);
            unresolvedAttrs = unresolvedAttrs == null ? List.of() : List.copyOf(unresolvedAttrs);
        }

        /** 旧签名：没有商品族 id（小程序审计 S2，cn-#58 追加；商品已下线取不到时为 null）。 */
        public CartLineView(
                String lineKey,
                long cartItemId,
                long offerId,
                long productId,
                long sellerId,
                String sellerSku,
                String condition,
                String title,
                String image,
                List<SaleAttr> saleAttrs,
                Quantity quantity,
                Money currentPrice,
                Money addPrice,
                boolean priceDropped,
                boolean selected,
                String invalidReason,
                Quantity maxPurchasable,
                Map<String, String> extAttrs,
                List<ServiceLineView> services,
                List<GiftHint> giftHints,
                List<ExtAttrOption> attrOptions,
                List<String> unresolvedAttrs) {
            this(
                    lineKey,
                    cartItemId,
                    offerId,
                    productId,
                    sellerId,
                    sellerSku,
                    condition,
                    title,
                    image,
                    saleAttrs,
                    quantity,
                    currentPrice,
                    addPrice,
                    priceDropped,
                    selected,
                    invalidReason,
                    maxPurchasable,
                    extAttrs,
                    services,
                    giftHints,
                    attrOptions,
                    unresolvedAttrs,
                    null);
        }

        /** 旧签名：没有可选属性。 */
        public CartLineView(
                String lineKey,
                long cartItemId,
                long offerId,
                long productId,
                long sellerId,
                String sellerSku,
                String condition,
                String title,
                String image,
                List<SaleAttr> saleAttrs,
                Quantity quantity,
                Money currentPrice,
                Money addPrice,
                boolean priceDropped,
                boolean selected,
                String invalidReason,
                Quantity maxPurchasable,
                Map<String, String> extAttrs,
                List<ServiceLineView> services,
                List<GiftHint> giftHints) {
            this(
                    lineKey,
                    cartItemId,
                    offerId,
                    productId,
                    sellerId,
                    sellerSku,
                    condition,
                    title,
                    image,
                    saleAttrs,
                    quantity,
                    currentPrice,
                    addPrice,
                    priceDropped,
                    selected,
                    invalidReason,
                    maxPurchasable,
                    extAttrs,
                    services,
                    giftHints,
                    List.of(),
                    List.of(),
                    null);
        }
    }

    /** @param mode INCLUDED / OPTIONAL；requiresSlot 送装一体 */
    record ServiceLineView(
            long serviceOfferId, String name, String mode, Money unitPrice, boolean selected, boolean requiresSlot) {}

    /** 买赠提示与 N 选 M 候选（迭代 3）。 */
    record GiftHint(long promotionId, String text, List<GiftOptionView> options, int choose) {}

    record GiftOptionView(long offerId, String title, String image, Money regularPrice, boolean inStock) {}

    /** 只算已勾选行，不含运费与税；selectedCount 为已勾选件数（数量合计）。 */
    record CartSummary(
            int selectedCount,
            Money itemAmount,
            Money orderPromo,
            Money estimatedCoupon,
            Money estimatedSubtotal,
            Money saved) {}

    record SpecOptionsView(String lineKey, long productFamilyId, List<SpecOptionView> options) {}

    record SpecOptionView(
            long offerId,
            List<SaleAttr> saleAttrs,
            Money effectivePrice,
            boolean inStock,
            Quantity maxPurchasable,
            boolean selectable,
            String unselectableReason) {}
}
