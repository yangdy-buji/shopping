package com.yuanyuan.web.buyer.account;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.payment.api.PaymentApi.SavedMethodView;
import com.yuanyuan.payment.api.SavedMethodApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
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

    PaymentMethodController(SavedMethodApi savedMethods) {
        this.savedMethods = savedMethods;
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
