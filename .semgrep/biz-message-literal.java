// 规则 biz-message-literal 的反例 / 正例 fixture（semgrep --test .semgrep/）。不参与编译，CI 主扫描排除本目录。
package fixture.semgrep;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.CartApi;
import com.yuanyuan.trade.api.CartApi.CartAdjustment;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.CheckoutApi.PriceChange;
import com.yuanyuan.trade.domain.PriceWarnings;
import java.util.Map;

class BizMessageLiteralFixture {

    void literal() {
        // ruleid: biz-message-literal
        throw new BizException(CommonError.COMMON_CONFLICT, "Something changed.");
    }

    void literalWithDetails(Map<String, Object> details) {
        // ruleid: biz-message-literal
        throw new BizException(CommonError.COMMON_CONFLICT, "Something changed.", details);
    }

    void concatenated(int n) {
        // ruleid: biz-message-literal
        throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "limit must be <= " + n);
    }

    void legacySignature() {
        // ruleid: biz-message-literal
        throw new BizException("TRADE_PRICE_CHANGED", "Prices have changed.");
    }

    PriceWarning warning(String lineKey) {
        // ruleid: biz-message-literal
        return new PriceWarning("TAX_ESTIMATED", lineKey, "Tax is estimated.", false);
    }

    PriceWarning literalWarning(String lineKey) {
        // ruleid: biz-message-literal
        return PriceWarnings.literal(PriceWarnings.UNDELIVERABLE, lineKey, "Can't ship.");
    }

    PriceWarning variantLiteral(String lineKey) {
        // ruleid: biz-message-literal
        return PriceWarnings.variant(PriceWarnings.OUT_OF_STOCK, lineKey, "Only a few left.");
    }

    void formatted(String orderNo) {
        // ruleid: biz-message-literal
        throw new BizException(CommonError.COMMON_CONFLICT, "refund exceeds: order=%s".formatted(orderNo));
    }

    void stringFormat(String orderNo) {
        // ruleid: biz-message-literal
        throw new BizException(CommonError.COMMON_CONFLICT, String.format("order=%s", orderNo));
    }

    void ternary(boolean a) {
        // ruleid: biz-message-literal
        throw new BizException(CommonError.COMMON_CONFLICT, a ? "One." : "Two.");
    }

    CheckoutApi.PriceChange change() {
        // ruleid: biz-message-literal
        return new CheckoutApi.PriceChange("TAX_CHANGED", null, "Sales tax updated.", null);
    }

    CartApi.CartAdjustment adjustment(String lineKey) {
        // ruleid: biz-message-literal
        return new CartApi.CartAdjustment(lineKey, "MERGED", "Quantity updated in your cart.");
    }

    ActionView action(String code) {
        // ruleid: biz-message-literal
        return new ActionView(code, false, "Tracking isn't available yet.", null);
    }

    void ternaryElse(boolean a, String message) {
        // ruleid: biz-message-literal
        throw new BizException(CommonError.COMMON_CONFLICT, a ? message : "Two.");
    }

    PriceChange importedChange() {
        // ruleid: biz-message-literal
        return new PriceChange("TAX_CHANGED", null, "Sales tax updated.", null);
    }

    CartAdjustment importedAdjustment(String lineKey) {
        // ruleid: biz-message-literal
        return new CartAdjustment(lineKey, "MERGED", "Quantity updated in your cart.");
    }

    CheckoutApi.PriceChange keyedChange() {
        // ok: biz-message-literal
        return CheckoutApi.PriceChange.keyed("TAX_CHANGED", null, MessageText.of("price.change.TAX_CHANGED"), null);
    }

    ActionView enabledAction(ActionView a) {
        // ok: biz-message-literal
        return new ActionView(a.code(), true, a.reason(), null);
    }

    void byCode() {
        // ok: biz-message-literal
        throw new BizException(CommonError.COMMON_CONFLICT);
    }

    void keyed() {
        // ok: biz-message-literal
        throw new BizException(
                CommonError.COMMON_INVALID_ARGUMENT, MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "pageRange"));
    }

    PriceWarning keyedWarning(String lineKey, int left) {
        // ok: biz-message-literal
        return PriceWarnings.variant(PriceWarnings.OUT_OF_STOCK, lineKey, PriceWarnings.V_LIMITED, left);
    }

    PriceWarning relayed(String lineKey, String reasonFromFulfillment) {
        // ok: biz-message-literal
        return PriceWarnings.literal(PriceWarnings.UNDELIVERABLE, lineKey, reasonFromFulfillment);
    }

    void customVariable(String message) {
        // ok: biz-message-literal
        throw new BizException(CommonError.COMMON_CONFLICT, message);
    }
}
