package com.yuanyuan.b2b.api;

import java.util.List;

/**
 * 发布判定结果（展示与执行共用）。
 *
 * @param reasonKeys 不能发布的原因，i18n 资源 key {@code b2b.listing.reason.*}；ok 时为空
 */
public record ListingPublishCheck(boolean ok, List<String> reasonKeys) {

    public ListingPublishCheck {
        reasonKeys = reasonKeys == null ? List.of() : List.copyOf(reasonKeys);
    }
}
