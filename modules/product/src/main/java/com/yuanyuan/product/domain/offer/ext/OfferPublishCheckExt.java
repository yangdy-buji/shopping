package com.yuanyuan.product.domain.offer.ext;

import com.yuanyuan.common.ext.ExecutionPolicy;
import com.yuanyuan.common.ext.ExtensionPoint;
import com.yuanyuan.common.ext.ExtensionPointSpec;
import com.yuanyuan.common.ext.FailureMode;
import com.yuanyuan.product.api.ShelfBlocker;

/**
 * 上架前校验（专题“模型扩展与打标”§9.3）：接在 OfferShelfPolicy 内部（展示原因、手动上架、自动上架共用一套判定）。返回阻断原因；通过返回空。
 */
@ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.REJECT)
public interface OfferPublishCheckExt extends ExtensionPoint {

    ShelfBlocker check();
}
