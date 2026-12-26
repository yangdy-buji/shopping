package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.config.api.ExtAudience;
import com.yuanyuan.config.api.ExtDefinitionQueryApi;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.user.api.UserTagApi;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 限定受众的商品能不能买（变更 iteration-5 #1056）：加购、购物车展示、结算各模式计价与提交、结算页换规格都问这里，判定本身在 {@link ExtAudience}。
 * 会员标每次读库；只有这批商品里确实有限定受众的才去读，普通下单不多一次查询。
 */
@Component
public class OfferAudience {

    private final ExtDefinitionQueryApi definitions;
    private final UserTagApi userTags;

    OfferAudience(ExtDefinitionQueryApi definitions, UserTagApi userTags) {
        this.definitions = definitions;
        this.userTags = userTags;
    }

    /** 该用户（未登录为空）不能买的 offer id。 */
    public Set<Long> denied(Long userId, Collection<OfferSnapshotView> offers) {
        Map<String, ExtDefinitionView> defs = definitions.all();
        Collection<OfferSnapshotView> restricted = offers.stream()
                .filter(o -> o.tags() != null
                        && !ExtAudience.required(defs, o.tags().keySet()).isEmpty())
                .toList();
        if (restricted.isEmpty()) {
            return Set.of();
        }
        Set<String> viewer = userTags.activeCodes(userId);
        return restricted.stream()
                .filter(o -> !ExtAudience.allowed(defs, o.tags().keySet(), viewer))
                .map(OfferSnapshotView::offerId)
                .collect(Collectors.toUnmodifiableSet());
    }
}
