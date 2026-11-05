package com.yuanyuan.product.domain.offer.ext;

import com.yuanyuan.common.ext.ExecutionPolicy;
import com.yuanyuan.common.ext.ExtensionPoint;
import com.yuanyuan.common.ext.ExtensionPointSpec;
import com.yuanyuan.common.ext.FailureMode;

/** 详情页组装（专题 §9.3）：按能力与标签依次加工展示开关；失败跳过（保留上一步结果）。 */
@ExtensionPointSpec(policy = ExecutionPolicy.REDUCE, onFailure = FailureMode.SKIP)
public interface ProductDisplayExt extends ExtensionPoint {

    /** 买家端展示开关：判定在商品模块，接口层不读位图。 */
    record OfferDisplay(boolean priceHidden, boolean addToCartDenied) {
        public static final OfferDisplay NORMAL = new OfferDisplay(false, false);
    }

    OfferDisplay decorate(OfferDisplay current);
}
