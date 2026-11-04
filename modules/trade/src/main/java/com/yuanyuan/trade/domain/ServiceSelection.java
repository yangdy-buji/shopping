package com.yuanyuan.trade.domain;

import com.yuanyuan.product.api.OfferServiceView;
import java.util.ArrayList;
import java.util.List;

/**
 * 可选服务的勾选规则（购物车 CHANGE_SERVICES 与结算 TOGGLE_SERVICE 共用；专题“增值服务”建模）：互斥组内只留一个；依赖上门类服务的（旧机回收）须有上门类服务。
 */
public final class ServiceSelection {

    private ServiceSelection() {}

    /** @return 勾选后的列表；依赖不满足返回 null。取消上门类服务时，依赖它的服务一并去掉。 */
    public static List<Long> toggle(List<OfferServiceView> bound, List<Long> current, long serviceOfferId, boolean on) {
        List<Long> next = new ArrayList<>(current);
        next.remove(Long.valueOf(serviceOfferId));
        if (on) {
            OfferServiceView t = find(bound, serviceOfferId);
            if (t != null && t.exclusiveGroup() != null) {
                next.removeIf(id -> {
                    OfferServiceView s = find(bound, id);
                    return s != null && t.exclusiveGroup().equals(s.exclusiveGroup());
                });
            }
            next.add(serviceOfferId);
        }
        return settle(bound, next, on ? serviceOfferId : null);
    }

    /**
     * 整体规范化：去掉不属于该 offer 的、同组只留最后一个、依赖不满足的去掉。
     *
     * @param explicit 本次显式勾选的服务：它的依赖不满足时返回 null（报错），其余依赖不满足的静默去掉
     */
    private static List<Long> settle(List<OfferServiceView> bound, List<Long> ids, Long explicit) {
        boolean onSite = bound.stream()
                .anyMatch(s -> s.kind().onSite() && ("INCLUDED".equals(s.mode()) || ids.contains(s.serviceOfferId())));
        List<Long> out = new ArrayList<>();
        for (Long id : ids) {
            OfferServiceView s = find(bound, id);
            if (s == null) {
                continue;
            }
            if (s.requiresOnSite() && !onSite) {
                if (id.equals(explicit)) {
                    return null;
                }
                continue;
            }
            out.add(id);
        }
        return out;
    }

    /** 购物车整体替换：同组后者生效，依赖不满足或不属于该 offer 的去掉（调用方比较后提示 SERVICE_DROPPED）。 */
    public static List<Long> normalize(List<OfferServiceView> bound, List<Long> wanted) {
        List<Long> next = new ArrayList<>();
        for (Long id : wanted) {
            OfferServiceView s = find(bound, id);
            if (s == null || "INCLUDED".equals(s.mode()) || next.contains(id)) {
                continue;
            }
            if (s.exclusiveGroup() != null) {
                next.removeIf(x -> {
                    OfferServiceView o = find(bound, x);
                    return o != null && s.exclusiveGroup().equals(o.exclusiveGroup());
                });
            }
            next.add(id);
        }
        return settle(bound, next, null);
    }

    private static OfferServiceView find(List<OfferServiceView> bound, long id) {
        return bound.stream().filter(s -> s.serviceOfferId() == id).findFirst().orElse(null);
    }
}
