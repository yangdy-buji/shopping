package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.OfferServiceView;
import com.yuanyuan.product.api.PriceQueryApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商品详情“服务选项”卡片（专题“增值服务”交互；迭代 6 切片 6A）：可选服务、价格、含与不含的内容；带邮编时按邮编校验覆盖，不在服务区的置灰。公开接口，无个人信息。
 */
@PublicEndpoint
@Tag(name = "buyer-offer-services")
@RestController
@RequestMapping("/api/buyer/v1/offers")
class OfferServicesController {

    private final OfferInternalApi offers;
    private final PriceQueryApi prices;
    private final ServiceAppointmentApi appointments;
    private final Clock clock;

    OfferServicesController(
            OfferInternalApi offers, PriceQueryApi prices, ServiceAppointmentApi appointments, Clock clock) {
        this.offers = offers;
        this.prices = prices;
        this.appointments = appointments;
        this.clock = clock;
    }

    /**
     * @param mode INCLUDED / OPTIONAL
     * @param covered 该邮编可提供；没传邮编为空
     * @param requiresSlot 结算时须选上门时段（送装一体、送货升级）
     * @param completedServiceRefund 退货时已完工服务费的规则（购买前公示）
     */
    record OfferServiceOption(
            String serviceOfferId,
            String kind,
            String title,
            String mode,
            OrderResponses.TradeMoney unitPrice,
            String exclusiveGroup,
            boolean requiresOnSite,
            boolean requiresSlot,
            Boolean covered,
            List<String> includes,
            List<String> excludes,
            String completedServiceRefund) {}

    @Operation(operationId = "buyerOfferServices", summary = "商品可选服务（带 zip 校验覆盖）")
    @GetMapping("/{offerId}/services")
    ResponseEntity<List<OfferServiceOption>> services(
            @PathVariable long offerId, @RequestParam(required = false) String zip) {
        List<OfferSnapshotView> snaps = offers.batchGetOfferSnapshot(List.of(offerId));
        List<OfferServiceView> bound = snaps.isEmpty() || snaps.getFirst().services() == null
                ? List.of()
                : snaps.getFirst().services();
        Map<Long, Money> priceOf = new HashMap<>();
        if (!bound.isEmpty()) {
            prices.getEffectivePrices(new PriceQueryApi.EffectivePriceQuery(
                            bound.stream()
                                    .map(s -> new PriceQueryApi.OfferQty(s.serviceOfferId(), Quantity.ONE))
                                    .toList(),
                            clock.instant(),
                            null,
                            "WEB",
                            false))
                    .forEach(v -> priceOf.put(v.offerId(), v.unitPrice()));
        }
        boolean withZip = zip != null && zip.matches("\\d{5}");
        ServiceAppointmentApi.CoverageView cov = withZip && !bound.isEmpty()
                ? appointments.checkCoverage(new ServiceAppointmentApi.CoverageQuery(
                        zip,
                        null,
                        bound.stream()
                                .map(s -> new ServiceAppointmentApi.ServiceNeed(
                                        s.kind().name(), s.requiredLicenses()))
                                .toList()))
                : null;
        List<OfferServiceOption> out = bound.stream()
                .map(s -> {
                    boolean included = "INCLUDED".equals(s.mode());
                    Money p = included ? Money.zero(SiteContext.currency()) : priceOf.get(s.serviceOfferId());
                    return new OfferServiceOption(
                            String.valueOf(s.serviceOfferId()),
                            s.kind().name(),
                            s.title(),
                            s.mode(),
                            p == null ? null : OrderResponses.TradeMoney.of(p),
                            s.exclusiveGroup(),
                            s.requiresOnSite(),
                            s.kind().deliveredByProvider(),
                            cov == null ? null : cov.covers(s.kind().name()),
                            s.includes(),
                            s.excludes(),
                            s.completedServiceRefund());
                })
                .toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noCache()).body(out);
    }
}
