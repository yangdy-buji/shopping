package com.yuanyuan.web.buyer.account;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentApi.SavedMethodView;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.api.SavedMethodApi;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.web.buyer.auth.PaymentClient;
import com.yuanyuan.web.buyer.auth.WechatPayer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 已保存的支付方式（买家端“账号 / 支付方式”与结算页；支付“交互校验补充：一次性购买的已保存支付方式（G5）”，切片 P A28，变更 iteration-4 #366）。
 * 只返回品牌、尾号与有效期（不含卡号）；保存在结算页勾选“保存此卡”时随付款完成。
 */
@Tag(name = "buyer-payment-method")
@RestController
@RequestMapping("/api/buyer/v1/payment-methods")
@BuyerOnly
class PaymentMethodController {

    private final SavedMethodApi savedMethods;
    private final PaymentApi payment;
    private final WechatPayer wechatPayer;
    private final CheckoutApi checkouts;
    private final BuyerOrderApi orders;

    PaymentMethodController(
            SavedMethodApi savedMethods,
            PaymentApi payment,
            WechatPayer wechatPayer,
            CheckoutApi checkouts,
            BuyerOrderApi orders) {
        this.checkouts = checkouts;
        this.orders = orders;
        this.savedMethods = savedMethods;
        this.payment = payment;
        this.wechatPayer = wechatPayer;
    }

    /**
     * 收银台可用的支付方式（迭代 5 切片 5E：来自渠道路由，只含已配置凭证的渠道）。
     *
     * @param method CARD / APPLE_PAY / GOOGLE_PAY / PAYPAL
     * @param provider stripe / paypal
     * @param clientConfig 前端组件的公开参数（不含密钥）：PayPal 为 clientId、environment（live / sandbox / mock）；手机微信内置浏览器里
     *     还没有公众号 openid 时，微信支付带 {@code payerAuthUrl}（付款前先整页跳去静默授权，回来再付，cn-#68）
     */
    record PaymentOption(String method, String provider, Map<String, String> clientConfig) {}

    @Operation(
            operationId = "paymentOptionList",
            summary =
                    "收银台可用的支付方式（按应付金额与渠道路由；结算页传 checkout 会话、待付款订单传 parentOrderNo，用来排除入驻商家收不了款的方式；PayPal 带 JS SDK 的 clientId 与环境）")
    @GetMapping("/options")
    List<PaymentOption> options(
            @RequestParam(required = false) String amount,
            @RequestParam(required = false) String checkout,
            @RequestParam(required = false) String parentOrderNo,
            HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        Money m = null;
        if (amount != null && !amount.isBlank()) {
            try {
                m = Money.of(new BigDecimal(amount.trim()), SiteContext.currency());
            } catch (RuntimeException e) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.amountIsInvalid"));
            }
        }
        // 只列出本发起端能用的方式，判定与发起付款共用 PaymentMethodType.availableOn（发起端含微信内置浏览器，PaymentClient；
        // 手机浏览器的微信支付另看渠道有没有开通 H5 支付，cn-#87）
        String clientType = PaymentClient.of(http);
        // 手机微信内置浏览器的微信支付走公众号 JSAPI：没配公众号就不列；还没有付款人 openid 的带授权地址（cn-#68）
        WechatPayer.OfficialAccountPayer payer = PaymentClient.WECHAT_H5.equals(clientType)
                ? wechatPayer.officialAccountPayer(userId, http)
                : WechatPayer.OfficialAccountPayer.READY;
        // 入驻商家的订单只能用能把货款给到商家的方式；两个参数都不传时按平台自营列
        boolean marketplace = checkout != null
                ? checkouts.marketplace(userId, checkout)
                : parentOrderNo != null && orders.marketplace(userId, parentOrderNo);
        return payment.paymentOptions(userId, m, marketplace).stream()
                .filter(o -> o.method().availableOn(clientType, o.clientConfig()))
                .filter(o -> o.method() != PaymentMethodType.WECHAT_PAY
                        || payer != WechatPayer.OfficialAccountPayer.UNAVAILABLE)
                .map(o -> new PaymentOption(o.method().name(), o.provider(), clientConfig(o, payer)))
                .toList();
    }

    private static Map<String, String> clientConfig(
            PaymentApi.PaymentOptionView o, WechatPayer.OfficialAccountPayer payer) {
        if (o.method() != PaymentMethodType.WECHAT_PAY || payer != WechatPayer.OfficialAccountPayer.NEEDS_AUTH) {
            return o.clientConfig();
        }
        Map<String, String> c = o.clientConfig() == null ? new HashMap<>() : new HashMap<>(o.clientConfig());
        c.put("payerAuthUrl", WechatPayer.PAYER_AUTH_PATH);
        return c;
    }

    /**
     * @param id 字符串（API 规范 §2）
     * @param method CARD / APPLE_PAY / GOOGLE_PAY
     */
    record SavedPaymentMethod(
            String id,
            String method,
            String brand,
            String last4,
            Integer expMonth,
            Integer expYear,
            boolean isDefault,
            boolean usedBySubscription) {
        static SavedPaymentMethod of(SavedMethodView v) {
            return new SavedPaymentMethod(
                    String.valueOf(v.id()),
                    v.method().name(),
                    v.brand(),
                    v.last4(),
                    v.expMonth(),
                    v.expYear(),
                    v.isDefault(),
                    v.usedBySubscription());
        }
    }

    @Operation(operationId = "savedPaymentMethodList", summary = "已保存的支付方式（默认在前，过期的不列）")
    @GetMapping
    List<SavedPaymentMethod> list(HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        return savedMethods.listSavedMethods(userId).stream()
                .map(SavedPaymentMethod::of)
                .toList();
    }

    @Operation(operationId = "savedPaymentMethodSetDefault", summary = "设为默认")
    @PostMapping("/{id}/default")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void setDefault(@PathVariable String id, HttpServletRequest http) {
        savedMethods.setDefault(Auth.buyer(http).accountId(), parse(id));
    }

    @Operation(operationId = "savedPaymentMethodDelete", summary = "删除（先在支付渠道解除关联；被订阅使用时 PAY_METHOD_IN_USE）")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable String id, HttpServletRequest http) {
        savedMethods.deleteSavedMethod(Auth.buyer(http).accountId(), parse(id));
    }

    static long parse(String id) {
        try {
            return Long.parseLong(id.trim());
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.invalidSavedMethodId"));
        }
    }
}
