package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.trade.api.PriceCalcApi;
import com.yuanyuan.web.buyer.page.PageSupport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 详情页购买区的预估（phase1-closeout A9 / A10，iteration-4 #332、#334；游客可用）：
 * <ul>
 *   <li>{@code GET /offers/{offerId}/price-estimate}：预估到手价（交易 PriceCalcApi.display，与结算同一计价引擎的 DISPLAY 模式；
 *       游客结果在交易侧缓存 60 秒）。前端展示“到手价 $X”（已领券或只有满减）/“领券后约 $X”（可领未领券），并标注“以结算页为准”
 *   <li>{@code GET /offers/{offerId}/delivery-estimate?zip=&quantity=}：按邮编预计送达（选仓预演 + 履约时效，不锁库存），不可配送时给出原因
 *   <li>{@code GET /offers/{offerId}/subtotal-estimate?quantity=}：购买区小计（交易 PriceCalcApi.cart，CART 模式，与购物车同一口径：
 *       商品金额与扣除满减、券预估后的小计，不含运费与税；变更 iteration-5 #691）。前端只展示，不做金额运算
 *   <li>{@code GET /offers/shipping-estimate?regionCode=&items=offerId:quantity}：中国站按收货省份试算运费与预计送达（详情页传一件、
 *       购物车传勾选的多件，与结算页同一口径、合并计运费；变更 cn-#99）。美国站不用
 * </ul>
 * 都是 no-store：价格与库存按请求时刻计算；邮编不写日志。
 */
@Tag(name = "buyer-product")
@RestController
@RequestMapping("/api/buyer/v1/offers")
@PublicEndpoint
class OfferEstimateController {

    static final Pattern REGION = Pattern.compile("^[1-9]\\d{5}$");
    /** 一次试算最多几种商品（防止公开接口被用来做大批量选仓预演）。 */
    static final int MAX_ESTIMATE_ITEMS = 50;

    static final Pattern ZIP = Pattern.compile("^\\d{5}(-\\d{4})?$");

    private final PriceCalcApi priceCalc;
    private final ShopMessages messages;

    OfferEstimateController(PriceCalcApi priceCalc, ShopMessages messages) {
        this.priceCalc = priceCalc;
        this.messages = messages;
    }

    /**
     * @param estimatedFinalPrice 单件预估到手价（扣除满减与券）；无优惠时等于 effectivePrice
     * @param couponClaimRequired true：用到的是可领未领的券，展示“领券后约 $X”与领券入口（couponTemplateId）
     */
    record PriceEstimateResponse(
            String offerId,
            Map<String, Object> regularPrice,
            Map<String, Object> effectivePrice,
            Map<String, Object> estimatedFinalPrice,
            boolean hasDiscount,
            boolean couponClaimRequired,
            String couponTemplateId,
            List<String> promotionTags) {}

    /**
     * @param shippable false：非实物，无需配送
     * @param reason 不可配送原因（按请求 Locale）
     */
    record DeliveryEstimateResponse(
            String offerId,
            boolean shippable,
            boolean deliverable,
            LocalDate earliest,
            LocalDate latest,
            boolean beforeCutoff,
            String reasonCode,
            String reason) {}

    @Operation(summary = "详情页预估到手价（DISPLAY 计价；游客 60 秒缓存；以结算页为准）；无有效价时 204")
    @GetMapping("/{offerId}/price-estimate")
    ResponseEntity<PriceEstimateResponse> price(@PathVariable String offerId, HttpServletRequest http) {
        long id = TradeRequests.id(offerId, "offerId");
        List<PriceCalcApi.DisplayPriceView> views =
                priceCalc.display(new PriceCalcApi.DisplayPriceQuery(List.of(id), TradeWeb.buyerId(http), null));
        if (views.isEmpty()) {
            return ResponseEntity.noContent()
                    .cacheControl(CacheControl.noStore())
                    .build();
        }
        PriceCalcApi.DisplayPriceView v = views.getFirst();
        PriceCalcApi.CouponHint c = v.bestCoupon();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new PriceEstimateResponse(
                        String.valueOf(v.offerId()),
                        PageSupport.money(v.regularPrice()),
                        PageSupport.money(v.effectivePrice()),
                        PageSupport.money(v.estimatedFinalPrice()),
                        v.estimatedFinalPrice().lessThan(v.effectivePrice()),
                        v.estimated(),
                        c == null || c.templateId() == null ? null : String.valueOf(c.templateId()),
                        v.promotionTags() == null ? List.of() : v.promotionTags()));
    }

    @Operation(summary = "详情页按邮编预计送达（选仓预演 + 履约时效，不锁库存）；不可配送时 deliverable = false 并给原因")
    @GetMapping("/{offerId}/delivery-estimate")
    ResponseEntity<DeliveryEstimateResponse> delivery(
            @PathVariable String offerId, @RequestParam String zip, @RequestParam(required = false) String quantity) {
        long id = TradeRequests.id(offerId, "offerId");
        String z = zip == null ? "" : zip.trim();
        if (!ZIP.matcher(z).matches()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.zipInvalid"));
        }
        Quantity qty = quantity(quantity);
        PriceCalcApi.DeliveryPreviewView v = priceCalc.deliveryPreview(id, z.substring(0, 5), qty);
        String reason = v.reasonKey() == null
                ? v.reason()
                : messages.text(v.reasonKey(), v.reasonArgs(), v.reason(), ShopMessages.currentLocale());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new DeliveryEstimateResponse(
                        String.valueOf(v.offerId()),
                        v.shippable(),
                        v.deliverable(),
                        v.earliest(),
                        v.latest(),
                        v.beforeCutoff(),
                        v.reasonCode(),
                        reason));
    }

    /**
     * @param freight 标准配送的基础运费（未扣包邮活动）；不可配送或无需配送时为空
     * @param reason 不可配送原因（按请求 Locale）
     * @param carrierCode 预计送达来自承运商时为它的编码（SF = 顺丰速运）；为空时按平台时效估算，不要显示承运商名称
     */
    record ShippingEstimateResponse(
            boolean shippable,
            boolean deliverable,
            Map<String, Object> freight,
            LocalDate earliest,
            LocalDate latest,
            boolean beforeCutoff,
            String reasonCode,
            String reason,
            String carrierCode) {}

    @Operation(
            operationId = "offerShippingEstimate",
            summary = "中国站按收货省或市试算运费与预计送达（regionCode 省级或市级；items 为 offerId:数量，可重复，最多 50 项；不锁库存，以结算页为准）")
    @GetMapping("/shipping-estimate")
    ResponseEntity<ShippingEstimateResponse> shipping(
            @RequestParam String regionCode, @RequestParam List<String> items) {
        if (!SiteContext.chinaSite() || !REGION.matcher(regionCode).matches()) {
            throw invalid("regionCode");
        }
        if (items.isEmpty()) {
            throw invalid("items");
        }
        if (items.size() > MAX_ESTIMATE_ITEMS) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.tooManyItems"));
        }
        PriceCalcApi.ShippingPreviewView v = priceCalc.shippingPreview(
                items.stream().map(OfferEstimateController::previewLine).toList(), regionCode);
        String reason = v.reasonKey() == null
                ? v.reason()
                : messages.text(v.reasonKey(), v.reasonArgs(), v.reason(), ShopMessages.currentLocale());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ShippingEstimateResponse(
                        v.shippable(),
                        v.deliverable(),
                        v.freight() == null ? null : PageSupport.money(v.freight()),
                        v.earliest(),
                        v.latest(),
                        v.beforeCutoff(),
                        v.reasonCode(),
                        reason,
                        v.carrierCode()));
    }

    private static PriceCalcApi.ShippingPreviewLine previewLine(String item) {
        int colon = item.indexOf(':');
        if (colon < 0) {
            throw invalid("items");
        }
        return new PriceCalcApi.ShippingPreviewLine(
                TradeRequests.id(item.substring(0, colon), "items"), quantity(item.substring(colon + 1)));
    }

    private static BizException invalid(String field) {
        return new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.fieldInvalid", field));
    }

    /**
     * @param itemAmount 商品金额（单价 × 数量）
     * @param estimatedSubtotal 扣除满减与券预估后的小计；无优惠时等于 itemAmount
     */
    record SubtotalEstimateResponse(
            String offerId, int quantity, Map<String, Object> itemAmount, Map<String, Object> estimatedSubtotal) {}

    @Operation(summary = "购买区小计（CART 计价：商品金额与优惠后小计，不含运费与税；以结算页为准）")
    @GetMapping("/{offerId}/subtotal-estimate")
    ResponseEntity<SubtotalEstimateResponse> subtotal(
            @PathVariable String offerId, @RequestParam(required = false) String quantity, HttpServletRequest http) {
        long id = TradeRequests.id(offerId, "offerId");
        Quantity qty = quantity(quantity);
        PriceCalcApi.CartPriceView v = priceCalc.cart(
                TradeWeb.buyerId(http),
                List.of(new PriceCalcApi.CartLineInput("subtotal", id, null, List.of(), qty, true)));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new SubtotalEstimateResponse(
                        String.valueOf(id),
                        (int) qty.longValueExact(),
                        PageSupport.money(v.itemAmount()),
                        PageSupport.money(v.estimatedSubtotal())));
    }

    static Quantity quantity(String q) {
        if (q == null || q.isBlank()) {
            return Quantity.ONE;
        }
        try {
            int n = Integer.parseInt(q.trim());
            if (n >= 1 && n <= 999) {
                return Quantity.of(n);
            }
        } catch (NumberFormatException ignored) {
            // 落到下面统一报错
        }
        throw new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.fieldInvalid", "quantity"));
    }
}
