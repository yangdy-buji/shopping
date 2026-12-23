package com.yuanyuan.web.buyer.site;

import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.web.buyer.auth.PaymentClient;
import com.yuanyuan.web.buyer.auth.WechatPayer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 站点支持的支付方式（变更 cn-#99，游客可用）：购物车在下单前告诉买家能用什么付款。与收银台（/payment-methods/options）同一判定，
 * 只列本发起端真能付的方式，不下发渠道与公开参数。结果随发起端（含微信内置浏览器）变化，不可缓存。
 */
@Tag(name = "buyer-site")
@RestController
@RequestMapping("/api/buyer/v1/site")
@PublicEndpoint
class SitePaymentMethodController {

    /** 渠道路由的付款人；没有登录用户时为 0，只影响按用户路由的规则，不影响有哪些方式。 */
    private static final long ANONYMOUS = 0L;

    private final PaymentApi payment;
    private final WechatPayer wechatPayer;

    SitePaymentMethodController(PaymentApi payment, WechatPayer wechatPayer) {
        this.payment = payment;
        this.wechatPayer = wechatPayer;
    }

    @Operation(operationId = "sitePaymentMethods", summary = "本发起端可用的支付方式（公开；CARD / PAYPAL / WECHAT_PAY / ALIPAY 等）")
    @GetMapping("/payment-methods")
    ResponseEntity<List<String>> methods(HttpServletRequest http) {
        String clientType = PaymentClient.of(http);
        boolean wechatPayable = !PaymentClient.WECHAT_H5.equals(clientType) || wechatPayer.officialAccountConfigured();
        List<String> methods = payment.paymentOptions(ANONYMOUS, null).stream()
                .filter(o -> o.method().availableOn(clientType, o.clientConfig()))
                .filter(o -> o.method() != PaymentMethodType.WECHAT_PAY || wechatPayable)
                .map(o -> o.method().name())
                .toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(methods);
    }
}
