package com.yuanyuan.web.buyer.aftersale;

import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 快递公司字典（中国站设计 §5.7 第 4 条，变更 cn-#35）：买家自寄退货时选承运商。公开、缓存 1 小时，不下发 XSRF Cookie
 * （common CsrfFilter.PUBLIC_CARRIERS_PATH）。只列适用本站的承运商：美国站 USPS / UPS / FedEx 等，中国站顺丰、中通等。
 */
@Tag(name = "buyer-carriers")
@RestController
@PublicEndpoint
class CarrierController {

    private static final CacheControl PUBLIC_1H =
            CacheControl.maxAge(Duration.ofHours(1)).cachePublic().sMaxAge(Duration.ofHours(1));

    private final BuyerFulfillmentApi fulfillment;

    CarrierController(BuyerFulfillmentApi fulfillment) {
        this.fulfillment = fulfillment;
    }

    /** @param trackingRegex 运单号格式（大写后匹配），为空不校验 */
    record Carrier(String code, String name, String trackingRegex) {}

    @Operation(summary = "买家自寄退货可选的快递公司")
    @GetMapping("/api/buyer/v1/carriers")
    ResponseEntity<List<Carrier>> carriers() {
        List<Carrier> body = fulfillment.listCarriers().stream()
                .map(c -> new Carrier(c.carrierCode(), c.name(), c.trackingRegex()))
                .toList();
        return ResponseEntity.ok().cacheControl(PUBLIC_1H).body(body);
    }
}
