package com.yuanyuan.trade.application.cart;

import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.domain.PriceWarnings;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 加购判定：加购、换规格与规格选择器可售标记共用（变更 iteration-5 #738）。 */
@Component
class CartAddPolicy {

    private final com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions;

    CartAddPolicy(com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions) {
        this.extensions = extensions;
    }

    /**
     * 加购判定：不存在、下架、不可售、gift_only、预售、能力位不可加购、无有效价、缺货 → 不可加购（返回面向买家的原因的 key，
     * TRADE_CART_NOT_ALLOWED 的变体，提示文案 I18N 第二阶段 · 交易 iteration-4 #290）。
     */
    MessageText addVerdict(OfferSnapshotView o, CartCatalog.Facts facts, long offerId) {
        if (o == null) {
            return MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "unavailable");
        }
        // CartAddCheckExt：能力位等扩展校验先于状态判定（专题“模型扩展与打标”§9.3）
        List<MessageText> rejected = extensions.all(
                com.yuanyuan.trade.domain.ext.CartAddCheckExt.class,
                com.yuanyuan.trade.domain.LineAttrs.context(o, Map.of()),
                c -> c.check(o));
        if (!rejected.isEmpty()) {
            return rejected.getFirst();
        }
        String reason = facts.invalidReason(offerId);
        if (reason == null) {
            return null;
        }
        return switch (reason) {
            case PriceWarnings.GIFT_ONLY -> MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "giftOnly");
            case PriceWarnings.SALE_MODE_UNSUPPORTED ->
                MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "preOrder");
            case PriceWarnings.OUT_OF_STOCK -> MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "outOfStock");
            default -> MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "unavailable");
        };
    }
}
